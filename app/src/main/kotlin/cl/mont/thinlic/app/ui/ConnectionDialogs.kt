package cl.mont.thinlic.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import cl.mont.thinlic.app.session.ConnectionState
import cl.mont.thinlic.app.session.SessionManager
import cl.mont.thinlic.transport.ServerProfile
import cl.mont.thinlic.transport.VsmSession

/** Asks for the password when none is saved. */
@Composable
fun PasswordDialog(profile: ServerProfile, onConnect: (String, Boolean) -> Unit, onDismiss: () -> Unit) {
    var password by rememberSaveable { mutableStateOf("") }
    var save by rememberSaveable { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(profile.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(profile.subtitle, style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    password, { password = it }, label = { Text("Password") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { if (password.isNotEmpty()) onConnect(password, save) }),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(save, { save = it })
                    Text("Save on this phone")
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConnect(password, save) }, enabled = password.isNotEmpty()) { Text("Connect") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Everything between pressing Connect and seeing the desktop. */
@Composable
fun ConnectionDialogs(state: ConnectionState, sessions: SessionManager) {
    when (state) {
        is ConnectionState.Working -> AlertDialog(
            onDismissRequest = {},
            title = { Text(state.profile.title) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    CircularProgressIndicator(Modifier.size(28.dp))
                    // The step, by name: a spinner alone hides where it is stuck.
                    Text(state.step.label)
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = sessions::disconnect) { Text("Cancel") } },
        )

        is ConnectionState.ConfirmHostKey -> AlertDialog(
            onDismissRequest = sessions::dismiss,
            title = { Text("Trust this server?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This is your first connection to ${state.profile.host}. Compare this fingerprint with the one your server administrator gives you:")
                    SelectionContainer {
                        Text(
                            state.presented.fingerprint,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Text(state.presented.keyType, style = MaterialTheme.typography.bodySmall)
                    Text(
                        "On the server: ssh-keygen -lf /etc/ssh/ssh_host_${state.presented.keyType.removePrefix("ssh-")}_key.pub",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            },
            confirmButton = { TextButton(onClick = sessions::trustPresentedKey) { Text("Trust and connect") } },
            dismissButton = { TextButton(onClick = sessions::dismiss) { Text("Cancel") } },
        )

        is ConnectionState.HostKeyChanged -> AlertDialog(
            onDismissRequest = sessions::dismiss,
            title = { Text("The server's key changed") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "The server presented a different key from the saved one. It may have been reinstalled, " +
                            "or someone may be intercepting the connection. Not connected.",
                    )
                    Text("Saved: ${state.storedFingerprint}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    state.presented?.let {
                        Text("Presented: ${it.fingerprint}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                    Text(
                        "If the administrator confirms the change, clear the key in the server's details and connect again.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = { TextButton(onClick = sessions::dismiss) { Text("OK") } },
        )

        is ConnectionState.ChooseSession -> SessionPicker(state.sessions, sessions::choose, sessions::dismiss)

        is ConnectionState.Failed -> AlertDialog(
            onDismissRequest = sessions::dismiss,
            title = { Text("Could not connect") },
            text = { Text(state.message) },
            confirmButton = { TextButton(onClick = sessions::dismiss) { Text("OK") } },
        )

        ConnectionState.Idle, is ConnectionState.Connected -> Unit
    }
}

/**
 * Picks a session. Taking one that is connected elsewhere throws the other
 * device off — ThinLinc allows one viewer — so that needs a second yes.
 */
@Composable
private fun SessionPicker(list: List<VsmSession>, onChoose: (VsmSession) -> Unit, onDismiss: () -> Unit) {
    var confirming by rememberSaveable { mutableStateOf<Int?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose a session") },
        text = {
            Column {
                list.forEachIndexed { index, s ->
                    ListItem(
                        headlineContent = { Text("Display :${s.display}" + (s.width?.let { " · ${it}x${s.height}" } ?: "")) },
                        supportingContent = {
                            Text(if (s.isConnectedElsewhere) "In use on another device" else "Waiting to be resumed")
                        },
                        modifier = Modifier.padding(0.dp),
                        trailingContent = {
                            TextButton(onClick = { if (s.isConnectedElsewhere) confirming = index else onChoose(s) }) {
                                Text("Open")
                            }
                        },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    confirming?.let { index ->
        AlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text("Take over the session?") },
            text = { Text("Only one device can show a ThinLinc session. Opening it here disconnects the other one.") },
            confirmButton = { TextButton(onClick = { confirming = null; onChoose(list[index]) }) { Text("Take over") } },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text("Cancel") } },
        )
    }
}
