package com.office.app.ui.pdf

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.office.app.R

/**
 * The fields of a form as a list, opened at the field [at]. Closing it by a tap beside it or with Back keeps what was
 * filled in, as the changes can be undone; only Cancel drops them.
 */
@Composable
internal fun FormDialog(fields: List<FormField>, at: String?, onDismiss: () -> Unit, onApply: (Map<String, String>, Boolean) -> Unit) {
    val values = rememberSaveable(
        fields,
        saver = mapSaver(save = { it.toMap() }, restore = { m -> mutableStateMapOf<String, String>().apply { m.forEach { (k, v) -> put(k, v as String) } } }),
    ) { mutableStateMapOf<String, String>().apply { fields.forEach { put(it.name, it.value) } } }
    var flatten by rememberSaveable { mutableStateOf(false) }
    fun done() {
        val changed = values.filter { (k, v) -> fields.firstOrNull { it.name == k }?.value != v }
        if (changed.isEmpty() && !flatten) onDismiss() else onApply(changed, flatten)
    }
    val list = rememberLazyListState(fields.indexOfFirst { it.name == at }.coerceAtLeast(0))
    AlertDialog(
        onDismissRequest = ::done,
        title = { Text(stringResource(R.string.pdf_fill_form)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), state = list, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(fields, key = { it.name }) { f ->
                    val focus = remember { FocusRequester() }
                    if (f.name == at && !f.readOnly && (f.type == FieldType.TEXT || f.free)) LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                    FormFieldRow(f, values[f.name].orEmpty(), focus) { values[f.name] = it }
                }
                item {
                    Row(Modifier.toggleable(flatten, role = Role.Checkbox) { flatten = it }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = flatten, onCheckedChange = null, modifier = Modifier.padding(12.dp))
                        Column {
                            Text(stringResource(R.string.pdf_form_flatten))
                            Text(stringResource(R.string.pdf_form_flatten_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = ::done) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Longer lists of choices open as a menu. */
private const val CHOICES_IN_A_ROW = 6

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FormFieldRow(f: FormField, value: String, focus: FocusRequester, onValue: (String) -> Unit) {
    val chosen = if (f.several) value.split('\n').filter { it.isNotEmpty() } else listOf(value)
    /** One more tap takes a choice back. */
    fun choose(o: FieldChoice) = onValue(
        when {
            f.several -> f.options.map { it.value }.filter { it in chosen != (it == o.value) }.joinToString("\n")
            o.value == value -> ""
            else -> o.value
        },
    )
    when {
        f.type == FieldType.TEXT || f.free && f.options.isEmpty() -> OutlinedTextField(
            value = value,
            onValueChange = { v -> onValue((if (f.multiline) v else v.replace('\n', ' ')).let { t -> f.maxLength?.let(t::take) ?: t }) },
            label = { Text(f.label) },
            enabled = !f.readOnly,
            singleLine = !f.multiline,
            minLines = if (f.multiline) 3 else 1,
            maxLines = if (f.multiline) 8 else 1,
            visualTransformation = if (f.password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (f.password) KeyboardType.Password else KeyboardType.Text,
                imeAction = if (f.multiline) ImeAction.Default else ImeAction.Next,
            ),
            supportingText = f.maxLength?.takeIf { !f.readOnly }?.let { most -> { Text("${value.length}/$most") } },
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
        )
        f.type == FieldType.CHECKBOX -> Row(
            Modifier.fillMaxWidth().toggleable(value == "true", enabled = !f.readOnly, role = Role.Checkbox) { onValue(it.toString()) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = value == "true", onCheckedChange = null, enabled = !f.readOnly, modifier = Modifier.padding(12.dp))
            Text(f.label)
        }
        f.free || f.options.size > CHOICES_IN_A_ROW && !f.several -> {
            var open by remember { mutableStateOf(false) }
            Box {
                OutlinedTextField(
                    value = f.options.firstOrNull { it.value == value }?.label ?: value,
                    onValueChange = { v -> onValue(f.options.firstOrNull { it.label == v }?.value ?: v) },
                    label = { Text(f.label) },
                    enabled = !f.readOnly,
                    readOnly = !f.free,
                    singleLine = true,
                    trailingIcon = {
                        IconButton(onClick = { open = true }, enabled = !f.readOnly) {
                            Icon(Icons.Default.ArrowDropDown, stringResource(R.string.pdf_form_choices))
                        }
                    },
                    interactionSource = remember { MutableInteractionSource() }.also { source ->
                        if (!f.free) LaunchedEffect(source) { source.interactions.collect { if (it is PressInteraction.Release) open = true } }
                    },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
                DropdownMenu(open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 320.dp)) {
                    f.options.forEach { o ->
                        DropdownMenuItem(
                            text = { Text(o.label) },
                            onClick = { open = false; choose(o) },
                            trailingIcon = if (o.value == value) ({ Icon(Icons.Default.Check, null) }) else null,
                        )
                    }
                }
            }
        }
        else -> Column {
            Text(f.label, style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                f.options.forEach { o ->
                    FilterChip(selected = o.value in chosen, onClick = { choose(o) }, label = { Text(o.label) }, enabled = !f.readOnly)
                }
            }
        }
    }
}
