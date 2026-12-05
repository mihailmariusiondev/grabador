package app.grabador.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.grabador.LANGUAGE_CHOICES
import app.grabador.MAX_LANGUAGES
import app.grabador.R
import app.grabador.classifyKey
import app.grabador.languageName

// Dialogs shared by Settings and the setup guide.

/** "Añadir clave": one field, the provider is recognised from what is pasted (Gemini `AIza…`, Cloudflare `<account>:<key>`); the hint says where to get one. */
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
