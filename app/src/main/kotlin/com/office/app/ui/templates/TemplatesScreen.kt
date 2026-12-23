package com.office.app.ui.templates

import android.content.res.Resources
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.DraftStore
import com.office.app.ui.common.toast
import com.office.app.ui.design.CardRadius
import com.office.app.ui.design.PageScaffold
import com.office.app.ui.design.cardBorder
import com.office.app.ui.design.cardColor
import com.office.core.FileKind
import com.office.core.pptx.SlideTheme
import com.office.core.templates.TemplateKind
import com.office.core.templates.TemplateWords
import com.office.core.templates.Templates
import com.office.core.templates.Word
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** The gallery of templates. Documents and sheets open as new unsaved files; slides ask where to save first. */
@Composable
fun TemplatesScreen(container: AppContainer, onBack: () -> Unit, onOpenDraft: (String) -> Unit, onOpen: (Uri) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var pendingSlides by rememberSaveable { mutableStateOf<String?>(null) }

    val createSlides = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(FileKind.PRESENTATION.primaryMime)) { target ->
        val kind = pendingSlides?.let { runCatching { TemplateKind.valueOf(it) }.getOrNull() }
        pendingSlides = null
        if (target == null || kind == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            runCatching {
                container.files.filling(target) {
                    val bytes = withContext(Dispatchers.Default) { Templates.build(kind, AppTemplateWords(context.resources)) }
                    container.files.writeBytes(target, bytes)
                }
            }
                .onSuccess { withContext(Dispatchers.Main.immediate) { onOpen(target) } }
                .onFailure { toast(context, context.getString(R.string.error_save_failed)) }
            busy = false
        }
    }

    fun use(kind: TemplateKind) {
        if (busy) return
        val name = context.getString(kind.title)
        if (kind.file == FileKind.PRESENTATION) {
            pendingSlides = kind.name
            createSlides.launch("$name.pptx")
            return
        }
        busy = true
        scope.launch {
            runCatching {
                val bytes = withContext(Dispatchers.Default) { Templates.build(kind, AppTemplateWords(context.resources)) }
                val key = DraftStore.newKey()
                container.drafts.save(key, null, "$name.${kind.file.primaryExtension}", kind.file) { it.writeBytes(bytes) }
                key
            }
                // Navigation must happen on the main thread, whichever thread the save finished on.
                .onSuccess { withContext(Dispatchers.Main.immediate) { onOpenDraft(it) } }
                .onFailure { toast(context, context.getString(R.string.error_save_failed)) }
            busy = false
        }
    }

    PageScaffold(title = stringResource(R.string.templates_title), onBack = onBack) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(150.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize().testTag("templates_grid"),
            ) {
                for ((file, header) in listOf(
                    FileKind.DOCUMENT to R.string.filter_documents,
                    FileKind.SPREADSHEET to R.string.filter_sheets,
                    FileKind.PRESENTATION to R.string.filter_slides,
                )) {
                    item(key = "h_$file", span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            stringResource(header),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(start = 4.dp, top = 12.dp),
                        )
                    }
                    items(TemplateKind.entries.filter { it.file == file }, key = { it.name }) { kind ->
                        TemplateCard(kind, onClick = { use(kind) })
                    }
                }
            }
            if (busy) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
    }
}

@Composable
private fun TemplateCard(kind: TemplateKind, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(CardRadius),
        color = cardColor(),
        border = cardBorder(),
        modifier = Modifier.fillMaxWidth().semantics { role = Role.Button }.testTag("template_${kind.name}"),
    ) {
        Column(Modifier.padding(10.dp)) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(if (kind.file == FileKind.PRESENTATION) 16f / 9f else 0.78f)
                    .clip(RoundedCornerShape(8.dp)),
            ) {
                Canvas(Modifier.fillMaxSize()) { drawThumb(kind) }
            }
            Text(
                stringResource(kind.title),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 8.dp, start = 2.dp, end = 2.dp),
            )
        }
    }
}

private val Ink = Color(0xFF1B1C1E)
private val Line = Color(0xFFD5D8DE)
private val Blue = Color(0xFF2F56B8)
private val Paper = Color(0xFFFFFFFF)

private fun hex(s: String) = Color(0xFF000000 or s.toLong(16))

/** A small picture of the template's layout. Pages stay light in every app theme, like real paper. */
private fun DrawScope.drawThumb(kind: TemplateKind) {
    val w = size.width
    val h = size.height
    fun bar(x: Float, y: Float, width: Float, height: Float = h * 0.022f, color: Color = Line) =
        drawRoundRect(color, Offset(w * x, h * y), Size(w * width, height), CornerRadius(height / 2))
    fun lines(from: Float, count: Int, step: Float = 0.045f, x: Float = 0.12f, width: Float = 0.76f) {
        for (i in 0 until count) bar(x, from + i * step, if (i == count - 1) width * 0.6f else width)
    }
    when (kind.file) {
        FileKind.PRESENTATION -> {
            val theme = when (kind) {
                TemplateKind.SLIDES_PAPER -> SlideTheme.PAPER
                TemplateKind.SLIDES_BOLD -> SlideTheme.BOLD
                else -> SlideTheme.MIDNIGHT
            }
            drawRect(hex(theme.background))
            drawRect(hex(theme.accent), size = Size(w / 40f, h))
            bar(0.1f, 0.36f, 0.6f, h * 0.09f, hex(theme.text))
            bar(0.1f, 0.52f, 0.16f, h * 0.02f, hex(theme.accent))
            bar(0.1f, 0.6f, 0.4f, h * 0.05f, hex(theme.muted))
            if (theme == SlideTheme.BOLD) drawRect(Line, style = Stroke(1f))
        }
        FileKind.SPREADSHEET -> {
            drawRect(Paper)
            bar(0.08f, 0.07f, 0.42f, h * 0.045f, Blue)
            val top = 0.22f
            val rows = 9
            val rowH = h * 0.06f
            drawRect(Blue, Offset(w * 0.08f, h * top), Size(w * 0.84f, rowH))
            for (r in 1..rows) drawLine(Line, Offset(w * 0.08f, h * top + r * rowH), Offset(w * 0.92f, h * top + r * rowH), 1f)
            for (c in listOf(0.08f, 0.46f, 0.6f, 0.76f, 0.92f)) drawLine(Line, Offset(w * c, h * top), Offset(w * c, h * top + rows * rowH), 1f)
            bar(0.6f, top + (rows + 1.2f) * 0.06f, 0.32f, h * 0.035f, Ink)
        }
        else -> {
            drawRect(Paper)
            when (kind) {
                TemplateKind.RESUME -> {
                    bar(0.12f, 0.08f, 0.5f, h * 0.05f, Blue)
                    bar(0.12f, 0.16f, 0.7f)
                    for ((i, y) in listOf(0.26f, 0.5f, 0.74f).withIndex()) {
                        bar(0.12f, y, 0.28f, h * 0.03f, Blue)
                        lines(y + 0.06f, if (i == 0) 2 else 3)
                    }
                }
                TemplateKind.MEETING_NOTES -> {
                    bar(0.12f, 0.08f, 0.56f, h * 0.05f, Ink)
                    lines(0.18f, 2)
                    bar(0.12f, 0.32f, 0.24f, h * 0.03f, Blue)
                    lines(0.38f, 3)
                    bar(0.12f, 0.58f, 0.3f, h * 0.03f, Blue)
                    val top = h * 0.65f
                    for (r in 0..4) drawLine(Line, Offset(w * 0.12f, top + r * h * 0.055f), Offset(w * 0.88f, top + r * h * 0.055f), 1f)
                    for (c in listOf(0.12f, 0.56f, 0.74f, 0.88f)) drawLine(Line, Offset(w * c, top), Offset(w * c, top + 4 * h * 0.055f), 1f)
                }
                TemplateKind.TODO -> {
                    bar(0.12f, 0.08f, 0.46f, h * 0.05f, Ink)
                    for ((s, y) in listOf(0.2f, 0.46f, 0.72f).withIndex()) {
                        bar(0.12f, y, 0.22f + s * 0.04f, h * 0.03f, Blue)
                        for (i in 0 until 3) {
                            val yy = h * (y + 0.06f + i * 0.055f)
                            drawRoundRect(Ink.copy(alpha = 0.5f), Offset(w * 0.12f, yy - h * 0.01f), Size(h * 0.035f, h * 0.035f), CornerRadius(2f), style = Stroke(1.2f))
                            bar(0.22f, yy / h, 0.5f - i * 0.08f)
                        }
                    }
                }
                else -> {
                    // Letters: sender, date, recipient, then the body.
                    bar(0.12f, 0.08f, 0.38f, h * 0.04f, Blue)
                    bar(0.12f, 0.14f, 0.6f)
                    bar(0.12f, 0.22f, 0.22f)
                    lines(0.3f, 3, x = 0.12f, width = 0.36f)
                    lines(0.5f, 7)
                    bar(0.12f, 0.88f, 0.26f, h * 0.025f, Ink)
                }
            }
        }
    }
}

val TemplateKind.title: Int
    get() = when (this) {
        TemplateKind.RESUME -> R.string.tpl_resume
        TemplateKind.COVER_LETTER -> R.string.tpl_cover_letter
        TemplateKind.LETTER -> R.string.tpl_letter
        TemplateKind.MEETING_NOTES -> R.string.tpl_meeting_title
        TemplateKind.TODO -> R.string.tpl_todo_title
        TemplateKind.INVOICE -> R.string.tpl_invoice
        TemplateKind.BUDGET -> R.string.tpl_budget_title
        TemplateKind.SLIDES_MIDNIGHT -> R.string.tpl_slides_midnight
        TemplateKind.SLIDES_PAPER -> R.string.tpl_slides_paper
        TemplateKind.SLIDES_BOLD -> R.string.tpl_slides_bold
    }

/** The template words in the app's language, and today's date in the reader's format. */
class AppTemplateWords(private val res: Resources) : TemplateWords {
    override fun get(key: Word): String = res.getString(key.res)
    override val today: String = DateFormat.getDateInstance(DateFormat.MEDIUM, res.configuration.locales[0]).format(Date())
}

private val Word.res: Int
    get() = when (this) {
        Word.YOUR_NAME -> R.string.tpl_your_name
        Word.JOB_TITLE -> R.string.tpl_job_title
        Word.CITY -> R.string.tpl_city
        Word.RESUME_PROFILE -> R.string.tpl_resume_profile
        Word.RESUME_PROFILE_TEXT -> R.string.tpl_resume_profile_text
        Word.RESUME_EXPERIENCE -> R.string.tpl_resume_experience
        Word.RESUME_ROLE -> R.string.tpl_resume_role
        Word.RESUME_ACHIEVEMENT -> R.string.tpl_resume_achievement
        Word.RESUME_EDUCATION -> R.string.tpl_resume_education
        Word.RESUME_DEGREE -> R.string.tpl_resume_degree
        Word.RESUME_SKILLS -> R.string.tpl_resume_skills
        Word.RESUME_SKILLS_TEXT -> R.string.tpl_resume_skills_text
        Word.RESUME_LANGUAGES -> R.string.tpl_resume_languages
        Word.RESUME_LANGUAGES_TEXT -> R.string.tpl_resume_languages_text
        Word.RECIPIENT -> R.string.tpl_recipient
        Word.COVER_GREETING -> R.string.tpl_cover_greeting
        Word.COVER_P1 -> R.string.tpl_cover_p1
        Word.COVER_P2 -> R.string.tpl_cover_p2
        Word.COVER_P3 -> R.string.tpl_cover_p3
        Word.CLOSING -> R.string.tpl_closing
        Word.LETTER_SUBJECT -> R.string.tpl_letter_subject
        Word.LETTER_GREETING -> R.string.tpl_letter_greeting
        Word.LETTER_BODY -> R.string.tpl_letter_body
        Word.MEETING_TITLE -> R.string.tpl_meeting_title
        Word.DATE -> R.string.tpl_date
        Word.ATTENDEES -> R.string.tpl_attendees
        Word.AGENDA -> R.string.tpl_agenda
        Word.TOPIC -> R.string.tpl_topic
        Word.NOTES -> R.string.tpl_notes
        Word.DECISIONS -> R.string.tpl_decisions
        Word.ACTION_ITEMS -> R.string.tpl_action_items
        Word.TASK -> R.string.tpl_task
        Word.OWNER -> R.string.tpl_owner
        Word.DUE -> R.string.tpl_due
        Word.TODO_TITLE -> R.string.tpl_todo_title
        Word.TODO_TODAY -> R.string.tpl_todo_today
        Word.TODO_WEEK -> R.string.tpl_todo_week
        Word.TODO_LATER -> R.string.tpl_todo_later
        Word.INVOICE -> R.string.tpl_invoice
        Word.INVOICE_NUMBER -> R.string.tpl_invoice_number
        Word.DUE_DATE -> R.string.tpl_due_date
        Word.BILL_TO -> R.string.tpl_bill_to
        Word.CUSTOMER -> R.string.tpl_customer
        Word.DESCRIPTION -> R.string.tpl_description
        Word.QUANTITY -> R.string.tpl_quantity
        Word.UNIT_PRICE -> R.string.tpl_unit_price
        Word.AMOUNT -> R.string.tpl_amount
        Word.SUBTOTAL -> R.string.tpl_subtotal
        Word.TAX_RATE -> R.string.tpl_tax_rate
        Word.TAX -> R.string.tpl_tax
        Word.TOTAL -> R.string.tpl_total
        Word.INVOICE_ITEM_1 -> R.string.tpl_invoice_item_1
        Word.INVOICE_ITEM_2 -> R.string.tpl_invoice_item_2
        Word.INVOICE_THANKS -> R.string.tpl_invoice_thanks
        Word.BUDGET_TITLE -> R.string.tpl_budget_title
        Word.INCOME -> R.string.tpl_income
        Word.SALARY -> R.string.tpl_salary
        Word.OTHER_INCOME -> R.string.tpl_other_income
        Word.EXPENSES -> R.string.tpl_expenses
        Word.PLANNED -> R.string.tpl_planned
        Word.ACTUAL -> R.string.tpl_actual
        Word.DIFFERENCE -> R.string.tpl_difference
        Word.RENT -> R.string.tpl_rent
        Word.UTILITIES -> R.string.tpl_utilities
        Word.GROCERIES -> R.string.tpl_groceries
        Word.TRANSPORT -> R.string.tpl_transport
        Word.SAVINGS -> R.string.tpl_savings
        Word.OTHER -> R.string.tpl_other
        Word.BALANCE -> R.string.tpl_balance
        Word.SLIDES_TITLE -> R.string.tpl_slides_title
        Word.SLIDES_KEY_POINTS -> R.string.tpl_slides_key_points
        Word.SLIDES_NEXT_STEPS -> R.string.tpl_slides_next_steps
        Word.SLIDES_POINT -> R.string.tpl_slides_point
        Word.SLIDES_THANKS -> R.string.tpl_slides_thanks
    }
