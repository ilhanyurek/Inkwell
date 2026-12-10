package com.office.app.ui.pdf

import android.content.Context
import android.graphics.ColorMatrix
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** One sentence of a page: the words it covers on the page, and the text to say. */
data class Sentence(val page: Int, val words: List<PdfWord>, val text: String)

object Sentences {
    private val END = Regex("[.!?…。！？]+[\"'”’»)\\]]*$")

    /** Splits a page's words into sentences; very long runs without a full stop are cut at a line end. */
    fun of(page: Int, words: List<PdfWord>): List<Sentence> {
        val out = ArrayList<Sentence>()
        var run = ArrayList<PdfWord>()
        fun close() {
            val text = say(run)
            if (text.isNotBlank()) out += Sentence(page, run, text)
            run = ArrayList()
        }
        for ((i, w) in words.withIndex()) {
            run += w
            val next = words.getOrNull(i + 1)
            val lineEnds = next == null || next.line != w.line
            if (END.containsMatchIn(w.text) || run.size >= 60 && lineEnds) close()
        }
        close()
        return out
    }

    /** The words as one line of speech; a word broken with a hyphen at a line end is joined again. */
    fun say(words: List<PdfWord>): String = buildString {
        var line = Int.MIN_VALUE
        for (w in words) {
            val joined = isNotEmpty() && w.line != line && endsWith("-") && length > 1 && this[length - 2].isLetter()
            if (joined) setLength(length - 1) else if (isNotEmpty()) append(' ')
            append(w.text)
            line = w.line
        }
    }
}

/** How pages are coloured for reading. */
enum class PageColor {
    NORMAL, NIGHT, SEPIA;

    /** The colour change applied to pages and their marks; null for none. */
    fun matrix(): ColorMatrix? = when (this) {
        NORMAL -> null
        // Light text on a dark page, a little dimmed so white does not glare.
        NIGHT -> ColorMatrix(
            floatArrayOf(
                -0.85f, 0f, 0f, 0f, 225f,
                0f, -0.85f, 0f, 0f, 225f,
                0f, 0f, -0.85f, 0f, 225f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        // Warm paper: white becomes cream, black stays dark brown.
        SEPIA -> ColorMatrix(
            floatArrayOf(
                0.393f * 0.9f, 0.769f * 0.9f, 0.189f * 0.9f, 0f, 20f,
                0.349f * 0.9f, 0.686f * 0.9f, 0.168f * 0.9f, 0f, 14f,
                0.272f * 0.9f, 0.534f * 0.9f, 0.131f * 0.9f, 0f, 8f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
    }
}

/**
 * Reads pages aloud with the phone's text-to-speech engine, one sentence after another, from page to page.
 * [current] is the sentence being said, so the screen can follow along.
 */
class ReadAloud(
    context: Context,
    private val scope: CoroutineScope,
    /** The sentences of a page; empty when it has no text. */
    private val sentencesOf: suspend (Int) -> List<Sentence>,
    private val pageCount: () -> Int,
    private val onProblem: (Problem) -> Unit,
) {
    enum class Problem { NO_ENGINE, NO_TEXT, FINISHED }

    var active by mutableStateOf(false)
        private set
    var speaking by mutableStateOf(false)
        private set
    var current by mutableStateOf<Sentence?>(null)
        private set
    var rate by mutableFloatStateOf(1f)
        private set

    private val main = Handler(Looper.getMainLooper())
    private val app = context.applicationContext
    private var tts: TextToSpeech? = null
    private var ready = false
    private var page = 0
    private var sentences: List<Sentence> = emptyList()
    private var index = 0
    /** Callbacks of utterances queued before the last stop are ignored. */
    private var generation = 0
    private var pendingStart: (() -> Unit)? = null

    fun start(fromPage: Int) {
        active = true
        withEngine { load(fromPage, 0) }
    }

    fun pause() {
        generation++
        tts?.stop()
        speaking = false
    }

    fun resume() {
        if (!active) return
        if (sentences.isEmpty()) load(page, 0) else speakFrom(index)
    }

    fun next() = move(1)

    fun previous() = move(-1)

    fun changeRate(value: Float) {
        rate = value
        tts?.setSpeechRate(value)
        if (speaking) speakFrom(index)
    }

    fun stop() {
        generation++
        tts?.stop()
        active = false
        speaking = false
        current = null
        sentences = emptyList()
    }

    fun shutdown() {
        stop()
        tts?.shutdown()
        tts = null
        ready = false
    }

    private fun move(by: Int) {
        if (!active) return
        val to = index + by
        when {
            to < 0 -> if (page > 0) load(page - 1, Int.MAX_VALUE) else speakFrom(0)
            to >= sentences.size -> load(page + 1, 0)
            else -> speakFrom(to)
        }
    }

    private fun withEngine(action: () -> Unit) {
        if (ready) return action()
        pendingStart = action
        if (tts != null) return
        tts = TextToSpeech(app) { status ->
            main.post {
                if (status != TextToSpeech.SUCCESS) {
                    tts = null
                    active = false
                    pendingStart = null
                    onProblem(Problem.NO_ENGINE)
                    return@post
                }
                ready = true
                tts?.setSpeechRate(rate)
                tts?.setOnUtteranceProgressListener(listener)
                pendingStart?.invoke()
                pendingStart = null
            }
        }
    }

    /** Goes to [target] page and reads from sentence [at] (past the end means its last sentence). */
    private fun load(target: Int, at: Int) {
        if (target >= pageCount()) {
            stop()
            onProblem(Problem.FINISHED)
            return
        }
        val gen = ++generation
        tts?.stop()
        scope.launch {
            // Pages without text (scans) are skipped, but only a few, so a scanned file does not spin.
            var p = target
            var list = sentencesOf(p)
            var skipped = 0
            while (list.isEmpty() && p + 1 < pageCount() && skipped < 3) {
                p++
                skipped++
                list = sentencesOf(p)
            }
            if (gen != generation) return@launch
            if (list.isEmpty()) {
                stop()
                onProblem(Problem.NO_TEXT)
                return@launch
            }
            page = p
            sentences = list
            speakFrom(at.coerceIn(0, list.lastIndex))
        }
    }

    private fun speakFrom(at: Int) {
        val engine = tts ?: return
        val gen = ++generation
        engine.stop()
        index = at
        current = sentences.getOrNull(at)
        speaking = true
        for (i in at until sentences.size) {
            engine.speak(sentences[i].text, if (i == at) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "$gen:$page:$i")
        }
    }

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String) {
            main.post {
                val (gen, p, i) = parse(utteranceId) ?: return@post
                if (gen != generation || p != page) return@post
                index = i
                current = sentences.getOrNull(i)
            }
        }

        override fun onDone(utteranceId: String) {
            main.post {
                val (gen, p, i) = parse(utteranceId) ?: return@post
                if (gen != generation || p != page) return@post
                if (i == sentences.lastIndex) load(page + 1, 0)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String) {
            main.post {
                val (gen, _, _) = parse(utteranceId) ?: return@post
                if (gen == generation) speaking = false
            }
        }

        private fun parse(id: String): Triple<Int, Int, Int>? {
            val parts = id.split(':')
            if (parts.size != 3) return null
            return Triple(parts[0].toIntOrNull() ?: return null, parts[1].toIntOrNull() ?: return null, parts[2].toIntOrNull() ?: return null)
        }
    }
}
