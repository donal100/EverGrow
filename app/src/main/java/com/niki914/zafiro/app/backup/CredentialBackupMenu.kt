package com.niki914.zafiro.app.backup

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MIN_EXPORT_PASSPHRASE_LENGTH = 8

private data class BackupTarget(val uri: Uri, val importing: Boolean)

/** Optional Home menu action; it never gates the chat or asks for API keys. */
@Composable
internal fun credentialBackupMenu(onRestored: () -> Unit): () -> Unit {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val restored by rememberUpdatedState(onRestored)
    var showMenu by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<BackupTarget?>(null) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        target = uri?.let { BackupTarget(it, true) }
    }
    val exportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri -> target = uri?.let { BackupTarget(it, false) } }
    if (showMenu) {
        AlertDialog(
            onDismissRequest = { showMenu = false },
            title = { Text("Credential backup") },
            text = { Text("Save an encrypted backup outside Evergrow before uninstalling, or choose one to restore. Existing credentials are kept.") },
            confirmButton = {
                TextButton(onClick = {
                    showMenu = false
                    importPicker.launch(arrayOf("*/*"))
                }) { Text("Restore backup") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showMenu = false
                    exportPicker.launch("evergrow-credentials.evgr")
                }) { Text("Export backup") }
            },
        )
    }
    target?.let { selected ->
        var passwordVisible by remember(selected) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!busy) { password = ""; target = null } },
            title = { Text(if (selected.importing) "Unlock backup" else "Set backup passphrase") },
            text = {
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Backup passphrase") },
                    singleLine = true,
                    enabled = !busy,
                    visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        TextButton(onClick = { passwordVisible = !passwordVisible }, enabled = !busy) {
                            Text(if (passwordVisible) "Hide" else "Show")
                        }
                    },
                    supportingText = if (selected.importing) null else {
                        { Text("At least $MIN_EXPORT_PASSPHRASE_LENGTH characters. A longer passphrase is safer.") }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && (if (selected.importing) password.isNotEmpty() else password.length >= MIN_EXPORT_PASSPHRASE_LENGTH),
                    onClick = {
                        val secret = password.toCharArray()
                        password = ""
                        passwordVisible = false
                        busy = true
                        scope.launch {
                            try {
                                val count = withContext(Dispatchers.IO) {
                                    if (selected.importing) CredentialBackup.restore(context, selected.uri, secret)
                                    else CredentialBackup.export(context, selected.uri, secret)
                                }
                                target = null
                                if (selected.importing) restored()
                                val message = if (selected.importing) {
                                    if (count == 0) "Nothing restored; existing credentials were kept."
                                    else "Restored $count credential files."
                                } else "Exported $count credential files."
                                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                Toast.makeText(context, "Backup failed. Check the file or passphrase and try again.", Toast.LENGTH_LONG).show()
                            } finally {
                                secret.fill('\u0000')
                                busy = false
                            }
                        }
                    },
                ) { Text(if (busy) "Working…" else if (selected.importing) "Restore" else "Save") }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { password = ""; target = null }) { Text("Cancel") }
            },
        )
    }
    return { if (!busy) showMenu = true }
}
