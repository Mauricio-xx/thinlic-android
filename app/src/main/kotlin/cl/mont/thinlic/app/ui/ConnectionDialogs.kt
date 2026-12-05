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
                    password, { password = it }, label = { Text("Contraseña") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { if (password.isNotEmpty()) onConnect(password, save) }),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(save, { save = it })
                    Text("Guardar en este teléfono")
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConnect(password, save) }, enabled = password.isNotEmpty()) { Text("Conectar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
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
            dismissButton = { TextButton(onClick = sessions::disconnect) { Text("Cancelar") } },
        )

        is ConnectionState.ConfirmHostKey -> AlertDialog(
            onDismissRequest = sessions::dismiss,
            title = { Text("¿Confías en este servidor?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Es la primera vez que te conectas a ${state.profile.host}. Compara esta huella con la que te dé el administrador del servidor:")
                    SelectionContainer {
                        Text(
                            state.presented.fingerprint,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Text(state.presented.keyType, style = MaterialTheme.typography.bodySmall)
                    Text(
                        "En el servidor: ssh-keygen -lf /etc/ssh/ssh_host_${state.presented.keyType.removePrefix("ssh-")}_key.pub",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            },
            confirmButton = { TextButton(onClick = sessions::trustPresentedKey) { Text("Confiar y conectar") } },
            dismissButton = { TextButton(onClick = sessions::dismiss) { Text("Cancelar") } },
        )

        is ConnectionState.HostKeyChanged -> AlertDialog(
            onDismissRequest = sessions::dismiss,
            title = { Text("La clave del servidor cambió") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "El servidor presentó una clave distinta de la guardada. Puede que lo hayan reinstalado, " +
                            "o que alguien esté interceptando la conexión. No se conectó.",
                    )
                    Text("Guardada: ${state.storedFingerprint}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    state.presented?.let {
                        Text("Presentada: ${it.fingerprint}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                    Text(
                        "Si el administrador confirma el cambio, borra la clave en los datos del servidor y vuelve a conectar.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = { TextButton(onClick = sessions::dismiss) { Text("Entendido") } },
        )

        is ConnectionState.ChooseSession -> SessionPicker(state.sessions, sessions::choose, sessions::dismiss)

        is ConnectionState.Failed -> AlertDialog(
            onDismissRequest = sessions::dismiss,
            title = { Text("No se pudo conectar") },
            text = { Text(state.message) },
            confirmButton = { TextButton(onClick = sessions::dismiss) { Text("Aceptar") } },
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
        title = { Text("Elige una sesión") },
        text = {
            Column {
                list.forEachIndexed { index, s ->
                    ListItem(
                        headlineContent = { Text("Pantalla :${s.display}" + (s.width?.let { " · ${it}x${s.height}" } ?: "")) },
                        supportingContent = {
                            Text(if (s.isConnectedElsewhere) "En uso en otro dispositivo" else "Esperando que la retomes")
                        },
                        modifier = Modifier.padding(0.dp),
                        trailingContent = {
                            TextButton(onClick = { if (s.isConnectedElsewhere) confirming = index else onChoose(s) }) {
                                Text("Abrir")
                            }
                        },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
    confirming?.let { index ->
        AlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text("¿Tomar la sesión?") },
            text = { Text("Solo un dispositivo puede mostrar una sesión ThinLinc. Abrirla aquí desconecta el otro.") },
            confirmButton = { TextButton(onClick = { confirming = null; onChoose(list[index]) }) { Text("Tomar la sesión") } },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text("Cancelar") } },
        )
    }
}
