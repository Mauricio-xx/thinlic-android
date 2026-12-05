package cl.mont.thinlic.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import cl.mont.thinlic.transport.ServerProfile

/**
 * One server's details. The password is never part of the profile: it goes
 * to the Keystore-backed store, and is only shown as "saved" or not.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerEditor(
    key: String,
    initial: ServerProfile,
    isNew: Boolean,
    savedPassword: Boolean,
    onSave: (ServerProfile, password: String?) -> Unit,
    onDelete: (ServerProfile) -> Unit,
    onConnect: (ServerProfile) -> Unit,
    onBack: (() -> Unit)?,
    modifier: Modifier,
) = key(key) {
    var name by rememberSaveable { mutableStateOf(initial.name) }
    var host by rememberSaveable { mutableStateOf(initial.host) }
    var port by rememberSaveable { mutableStateOf(initial.port.toString()) }
    var username by rememberSaveable { mutableStateOf(initial.username) }
    var hostKey by rememberSaveable { mutableStateOf(initial.hostKey) }
    var password by rememberSaveable { mutableStateOf("") }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    val draft = initial.copy(
        name = name.trim(), host = host.trim(), port = port.toIntOrNull() ?: -1,
        username = username.trim(), hostKey = hostKey.trim(),
    )
    val problems = draft.problems()
    val dirty = draft != initial || password.isNotEmpty()

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(if (isNew) "Nuevo servidor" else initial.title) },
                navigationIcon = { BackButton(onBack) },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp)
                // Comfortable line length on the wide inner screen.
                .widthIn(max = 560.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(name, { name = it }, label = { Text("Nombre (opcional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    host, { host = it }, label = { Text("Servidor") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    port, { port = it.filter(Char::isDigit).take(5) }, label = { Text("Puerto") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.widthIn(max = 110.dp),
                )
            }
            OutlinedTextField(username, { username = it }, label = { Text("Usuario") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                password, { password = it },
                label = { Text(if (savedPassword) "Contraseña (guardada; escribe para cambiarla)" else "Contraseña") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Se guarda cifrada con una clave del Keystore de Android y nunca sale de este teléfono.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(
                hostKey, { hostKey = it },
                label = { Text("Clave de host SSH (opcional)") },
                supportingText = {
                    Text(
                        draft.hostKeyFingerprint?.let { "Huella: $it" }
                            ?: "Si la dejas vacía, al conectar verás la huella del servidor para confirmarla.",
                    )
                },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                minLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
            problems.forEach {
                Text(it.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onSave(draft, password.takeIf { it.isNotEmpty() }); password = "" },
                    enabled = problems.isEmpty() && dirty,
                ) { Text("Guardar") }
                if (!isNew) {
                    OutlinedButton(onClick = { onConnect(initial) }, enabled = !dirty) { Text("Conectar") }
                    TextButton(onClick = { confirmDelete = true }) {
                        Text("Eliminar", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("¿Eliminar ${initial.title}?") },
            text = { Text("También se borra la contraseña guardada.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete(initial) }) { Text("Eliminar") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancelar") } },
        )
    }
}
