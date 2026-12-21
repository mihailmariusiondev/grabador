package app.grabador.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.grabador.*
import app.grabador.R

// Dialogs shared by Settings, the setup guide and the detail.

/** A question with its consequence and the one button that does it ([danger] = in the error colour), or Cancelar. */
@Composable
fun ConfirmDialog(title: Int, body: Int, confirm: Int, close: () -> Unit, danger: Boolean = false, go: () -> Unit) = AlertDialog(
    onDismissRequest = close,
    title = { Text(stringResource(title)) }, text = { Text(stringResource(body)) },
    confirmButton = { TextButton({ go(); close() }) { Text(stringResource(confirm), color = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified) } },
    dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
)

/** "Añadir clave": one field, a Gemini key (`AIza…` or `AQ.…`); the hint says where to get one. */
@Composable
fun KeyDialog(close: () -> Unit, save: (String) -> Unit) {
    var value by remember { mutableStateOf("") }
    val text = value.trim()
    val ok = classifyKey(text) != null
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.key_add_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                OutlinedTextField(value, { value = it }, Modifier.fillMaxWidth(), singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = SECRET_KEYBOARD, label = { Text(stringResource(R.string.key_label)) })
                Text(stringResource(R.string.key_hint), style = MaterialTheme.typography.bodySmall, color = if (text.isNotEmpty() && !ok) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton({ save(text); close() }, enabled = ok) { Text(stringResource(R.string.key_save)) } },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
    )
}

/** «Tu nombre»: one field, empty to stop telling Gemini. */
@Composable
fun NameDialog(current: String, close: () -> Unit, save: (String) -> Unit) {
    var value by rememberSaveable { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.own_name_row)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                OutlinedTextField(value, { value = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.own_name_field)) })
                Text(stringResource(R.string.own_name_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton({ save(value); close() }) { Text(stringResource(R.string.key_save)) } },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
    )
}

/** The languages of the person's calls: tick one to five; the names come from the phone. */
@Composable
fun LanguagesDialog(selected: List<String>, close: () -> Unit, save: (List<String>) -> Unit) {
    var picked by remember { mutableStateOf(selected) }
    val all = remember(selected) { (LANGUAGE_CHOICES + selected).distinct().sortedWith(compareBy({ it !in selected }, { languageName(it) })) } // the ones already chosen first, then by name; the order does not move while ticking
    val full = picked.size >= MAX_LANGUAGES
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.lang_title)) },
        text = {
            Column {
                Text(
                    stringResource(R.string.lang_help, MAX_LANGUAGES), Modifier.padding(bottom = Spacing.sm),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(all, key = { it }) { code ->
                        val on = code in picked
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(on, enabled = on || !full, role = Role.Checkbox) { picked = if (it) picked + code else picked - code },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(on, null, enabled = on || !full)
                            Text(languageName(code), Modifier.padding(start = Spacing.md), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton({ save(picked); close() }, enabled = picked.isNotEmpty()) { Text(stringResource(R.string.key_save)) } },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
    )
}
