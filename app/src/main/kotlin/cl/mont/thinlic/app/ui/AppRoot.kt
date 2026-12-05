package cl.mont.thinlic.app.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import cl.mont.thinlic.app.ThinlicApplication
import cl.mont.thinlic.app.session.ConnectionState
import cl.mont.thinlic.app.ui.desktop.DesktopScreen

/**
 * Servers or desktop, decided by the live connection alone. Because that
 * lives in the Application, an Activity recreated by a fold, a theme change or
 * the system lands straight back on the desktop.
 */
@Composable
fun AppRoot(app: ThinlicApplication) {
    val state by app.sessions.state.collectAsState()
    val profiles by app.profiles.profiles.collectAsState()
    var askingPasswordFor by rememberSaveable { mutableStateOf<String?>(null) }

    val connected = state as? ConnectionState.Connected
    if (connected != null) {
        DesktopScreen(connected.desktop, onDisconnect = app.sessions::disconnect)
        return
    }

    // The theme's surface behind every pane: the window itself is dark.
    Surface(Modifier.fillMaxSize()) {
        ServersScreen(
            store = app.profiles,
            profiles = profiles,
            onConnect = { profile ->
                val saved = app.profiles.password(profile)
                if (saved != null) app.sessions.connect(profile, saved, savePassword = false)
                else askingPasswordFor = profile.id
            },
        )
    }

    askingPasswordFor?.let { id ->
        val profile = profiles.firstOrNull { it.id == id }
        if (profile == null) {
            askingPasswordFor = null
        } else {
            PasswordDialog(
                profile = profile,
                onConnect = { password, save ->
                    askingPasswordFor = null
                    app.sessions.connect(profile, password, save)
                },
                onDismiss = { askingPasswordFor = null },
            )
        }
    }
    ConnectionDialogs(state, app.sessions)
}
