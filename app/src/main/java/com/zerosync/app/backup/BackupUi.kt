package com.zerosync.app.backup

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.zerosync.app.ui.theme.ZsColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Backup" and "Restore" buttons. Backup: password (twice) → Android's "Save to…" picker (you
 * choose the folder and name; an existing name asks to overwrite, or rename it) → saved.
 * Restore: Android's "Open…" picker → password → added to the phone.
 */
@Composable
fun BackupButtons(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var askFor by remember { mutableStateOf<String?>(null) } // "save" / "restore"
    var password by remember { mutableStateOf("") }
    var restoreUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun toast(t: String) = android.widget.Toast.makeText(context, t, android.widget.Toast.LENGTH_LONG).show()

    val saveTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val pw = password
        password = ""
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { Backup.save(context, uri, pw) }.isSuccess }
            busy = false
            toast(if (ok) "Backup saved" else "Couldn't save the backup")
        }
    }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { restoreUri = uri; askFor = "restore" }
    }

    askFor?.let { mode ->
        PasswordDialog(
            saving = mode == "save",
            onCancel = { askFor = null; restoreUri = null },
            onOk = { pw ->
                askFor = null
                if (mode == "save") { password = pw; saveTo.launch(Backup.suggestedName()) }
                else {
                    val uri = restoreUri ?: return@PasswordDialog
                    restoreUri = null
                    busy = true
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { runCatching { Backup.restore(context, uri, pw) } }
                        busy = false
                        r.onSuccess { toast("Restored: ${it.contacts} contacts, ${it.alarms} alarms, ${it.events} events, ${it.spam} spam numbers added") }
                        r.onFailure { toast(if (it is Backup.WrongPassword) "Wrong password, or not a ZeroSync backup" else "Couldn't read the backup") }
                    }
                }
            },
        )
    }

    Column(modifier) {
        Text("Backup", color = Color.White, style = MaterialTheme.typography.titleMedium)
        Text(
            "Contacts (no photos), alarms, calendar, spam list, favorites and settings, in one password-protected file. Restore only adds; nothing on the phone is removed.",
            color = ZsColors.Secondary, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill(if (busy) "Working…" else "Backup", filled = true, enabled = !busy, modifier = Modifier.weight(1f)) { askFor = "save" }
            Pill("Restore", filled = false, enabled = !busy, modifier = Modifier.weight(1f)) { openFile.launch(arrayOf("*/*")) }
        }
    }
}

@Composable
private fun Pill(text: String, filled: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(50)).background(if (filled) Color.White else Color.Black)
            .border(1.dp, ZsColors.Secondary, RoundedCornerShape(50)).clickable(enabled = enabled, onClick = onClick).padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (filled) Color.Black else Color.White) }
}

@Composable
private fun PasswordDialog(saving: Boolean, onCancel: () -> Unit, onOk: (String) -> Unit) {
    var pw by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    val ok = pw.length >= 4 && (!saving || pw == again)
    val colors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = Color.White, unfocusedTextColor = Color.White,
        focusedBorderColor = Color.White, unfocusedBorderColor = ZsColors.Secondary, cursorColor = Color.White,
        focusedLabelColor = Color.White, unfocusedLabelColor = ZsColors.Secondary,
    )
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = ZsColors.Surface,
        title = { Text(if (saving) "Backup password" else "Password of this backup", color = Color.White) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    pw, { pw = it }, label = { Text("Password") }, singleLine = true, colors = colors,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(),
                )
                if (saving) {
                    OutlinedTextField(
                        again, { again = it }, label = { Text("Same password again") }, singleLine = true, colors = colors,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(),
                    )
                    Text("At least 4 characters. Without it the backup can't be opened, not even by ZeroSync.", color = ZsColors.Secondary, style = MaterialTheme.typography.labelSmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onOk(pw) }, enabled = ok) { Text(if (saving) "Choose where to save" else "Restore", color = if (ok) Color.White else ZsColors.Secondary) } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel", color = ZsColors.Secondary) } },
    )
}
