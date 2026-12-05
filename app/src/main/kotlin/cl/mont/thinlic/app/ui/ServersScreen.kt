package cl.mont.thinlic.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cl.mont.thinlic.app.data.ProfileStore
import cl.mont.thinlic.transport.ServerProfile

/** Width from which list and detail sit side by side: the Fold's inner screen. */
val TwoPaneWidth = 600.dp

/**
 * The saved servers. On the inner screen the list and the selected server's
 * editor share the screen; on the cover screen they are two steps.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServersScreen(
    store: ProfileStore,
    profiles: List<ServerProfile>,
    onConnect: (ServerProfile) -> Unit,
) {
    // Survives folding and unfolding: the selection stays put.
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    val selected = profiles.firstOrNull { it.id == selectedId }
    val editing: ServerProfile? = when {
        creating -> null
        else -> selected
    }
    val showEditor = creating || selected != null

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val twoPane = maxWidth >= TwoPaneWidth
        val list = @Composable { modifier: Modifier ->
            ServerList(
                profiles = profiles,
                selectedId = selectedId.takeIf { twoPane },
                onSelect = { selectedId = it.id; creating = false },
                onConnect = onConnect,
                onAdd = { creating = true; selectedId = null },
                modifier = modifier,
            )
        }
        val editor = @Composable { modifier: Modifier ->
            ServerEditor(
                // A new key per profile, so the form resets when the selection changes.
                key = editing?.id ?: "new",
                initial = editing ?: ServerProfile(),
                isNew = editing == null,
                savedPassword = editing?.let { store.password(it) } != null,
                onSave = { profile, password ->
                    store.save(profile)
                    if (password != null) store.setPassword(profile, password)
                    selectedId = profile.id; creating = false
                },
                onDelete = { store.delete(it); selectedId = null },
                onConnect = onConnect,
                onBack = if (twoPane) null else ({ selectedId = null; creating = false }),
                modifier = modifier,
            )
        }

        if (twoPane) {
            Row(Modifier.fillMaxSize()) {
                list(Modifier.width((this@BoxWithConstraints.maxWidth * 0.38f).coerceIn(300.dp, 420.dp)).fillMaxHeight())
                VerticalDivider()
                if (showEditor) {
                    editor(Modifier.weight(1f).fillMaxHeight())
                } else {
                    EmptyDetail(Modifier.weight(1f).fillMaxHeight())
                }
            }
        } else if (showEditor) {
            editor(Modifier.fillMaxSize())
        } else {
            list(Modifier.fillMaxSize())
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServerList(
    profiles: List<ServerProfile>,
    selectedId: String?,
    onSelect: (ServerProfile) -> Unit,
    onConnect: (ServerProfile) -> Unit,
    onAdd: () -> Unit,
    modifier: Modifier,
) {
    Scaffold(
        modifier = modifier,
        topBar = { TopAppBar(title = { Text("Servidores") }) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onAdd,
                icon = { Icon(Icons.Default.Add, null) },
                text = { Text("Añadir") },
            )
        },
    ) { padding ->
        if (profiles.isEmpty()) {
            Box(Modifier.padding(padding).fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    "Añade tu servidor ThinLinc para empezar.",
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            return@Scaffold
        }
        LazyColumn(Modifier.padding(padding)) {
            items(profiles, key = { it.id }) { profile ->
                ListItem(
                    headlineContent = { Text(profile.title) },
                    supportingContent = { Text(profile.subtitle) },
                    leadingContent = { Icon(Icons.Default.Computer, null) },
                    trailingContent = {
                        androidx.compose.material3.FilledTonalButton(onClick = { onConnect(profile) }) {
                            Text("Conectar")
                        }
                    },
                    colors = if (profile.id == selectedId) {
                        ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                    } else {
                        ListItemDefaults.colors()
                    },
                    modifier = Modifier.clickable { onSelect(profile) },
                )
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun EmptyDetail(modifier: Modifier) {
    Column(modifier.padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Default.Computer, null, Modifier.padding(bottom = 16.dp))
        Text("Elige un servidor para ver o editar sus datos.", style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
internal fun BackButton(onBack: (() -> Unit)?) {
    if (onBack != null) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver") }
    }
}
