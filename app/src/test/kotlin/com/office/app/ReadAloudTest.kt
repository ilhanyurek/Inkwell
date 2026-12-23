package com.office.app

import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.ui.pdf.PdfWord
import com.office.app.ui.pdf.ReadAloud
import com.office.app.ui.pdf.Sentences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTextToSpeech
import java.util.Locale

/** Reading a PDF aloud: the voice for each language, and making way for calls and other sounds. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReadAloudTest {

    private val app = ApplicationProvider.getApplicationContext<OfficeApp>()
    private val audio = app.getSystemService(AudioManager::class.java)
    private val main = shadowOf(Looper.getMainLooper())
    private val problems = ArrayList<ReadAloud.Problem>()

    private val turkish = listOf("Bu sözleşme aşağıda adı geçen müşteri ile hizmet sağlayıcı arasında yapılmıştır.", "İş mart ayında başlar ve iki tarafın kabul etmesi ile biter.")
    private val english = listOf("This agreement is made between the client and the provider that are named below.", "The work starts in March and it ends when both of them agree.")
    private val pages = listOf(turkish, english)

    private fun words(lines: List<String>): List<PdfWord> = lines.flatMapIndexed { line, text -> text.split(' ').map { PdfWord(it, 0f, 0f, 0f, 0f, line) } }

    private val reader = ReadAloud(app, CoroutineScope(Dispatchers.Main), { Sentences.of(it, words(pages[it])) }, { pages.size }, { problems += it })

    @After
    fun tearDown() = reader.shutdown()

    private val engine get() = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())

    /** Starts reading and lets the engine come up; nothing is said until the queue goes on. */
    private fun start(page: Int = 0) {
        reader.start(page)
        engine.onInitListener.onInit(TextToSpeech.SUCCESS)
        while (!reader.speaking && !main.isIdle) main.runOneTask()
    }

    private fun focus(change: Int) {
        shadowOf(audio).lastAudioFocusRequest.listener.onAudioFocusChange(change)
        while (!main.isIdle && reader.current == null) main.runOneTask()
    }

    @Test
    fun eachPageIsReadInItsLanguage() {
        ShadowTextToSpeech.addLanguageAvailability(Locale("tr"))
        ShadowTextToSpeech.addLanguageAvailability(Locale.US)
        ShadowTextToSpeech.addLanguageAvailability(Locale("en"))
        start()
        assertEquals("tr", engine.currentLanguage?.language)
        main.runToEndOfTasks()
        assertEquals("en", engine.currentLanguage?.language)
        assertEquals(turkish + english, engine.spokenTextList)
        assertEquals(listOf(ReadAloud.Problem.FINISHED), problems)
        assertFalse(reader.active)
    }

    @Test
    fun aLanguageThePhoneCannotSpeakIsLeftToTheUsualVoice() {
        ShadowTextToSpeech.addLanguageAvailability(Locale("en"))
        start()
        assertNull(engine.currentLanguage)
        assertTrue(reader.speaking)
    }

    @Test
    fun readingWaitsWhileThereIsACall() {
        start()
        val sentence = reader.current
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(reader.speaking)
        assertTrue(reader.active)
        focus(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue("goes on by itself", reader.speaking)
        assertEquals(sentence, reader.current)
        // Another app plays from now on.
        focus(AudioManager.AUDIOFOCUS_LOSS)
        assertFalse(reader.speaking)
        focus(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(reader.speaking)
        reader.resume()
        assertTrue(reader.speaking)
    }

    @Test
    fun readingPausesWhenTheHeadphonesArePulledOut() {
        start()
        app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        while (reader.speaking && !main.isIdle) main.runOneTask()
        assertFalse(reader.speaking)
        assertEquals("nothing more was said", 2, engine.spokenTextList.size)
    }

    @Test
    fun nothingIsSaidDuringACall() {
        shadowOf(audio).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        reader.start(0)
        engine.onInitListener.onInit(TextToSpeech.SUCCESS)
        main.runToEndOfTasks()
        assertFalse(reader.speaking)
        assertTrue(reader.active)
        assertTrue(engine.spokenTextList.isEmpty())
    }
}
