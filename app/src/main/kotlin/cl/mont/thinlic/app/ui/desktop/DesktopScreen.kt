package cl.mont.thinlic.app.ui.desktop

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import cl.mont.thinlic.app.session.DesktopController
import cl.mont.thinlic.protocol.input.Keysym
import cl.mont.thinlic.protocol.input.ModifierLatch

/**
 * The remote desktop, full screen, with a key bar along the bottom on both
 * screens. The bar is one row of grouped keys; F-keys and navigation keys
 * live in a second row behind "Fn", and quality, resolution and disconnect in
 * the ⋮ sheet, so the desktop keeps nearly all of the screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DesktopScreen(desktop: DesktopController, onDisconnect: () -> Unit) {
    var scrollMode by rememberSaveable { mutableStateOf(false) }
    var terminal by rememberSaveable { mutableStateOf(false) }
    var moreKeys by rememberSaveable { mutableStateOf(false) }
    var showMenu by rememberSaveable { mutableStateOf(false) }
    var confirmClose by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    ImmersiveMode()
    BackHandler { confirmClose = true }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            DesktopCanvas(
                desktop,
                scrollMode,
                onKeyboard = { focus.requestFocus(); keyboard?.show() },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    if (moreKeys) {
                        KeyRow {
                            ModifierKeys(desktop, listOf(ModifierLatch.SUPER))
                            IconKey(Icons.AutoMirrored.Filled.Backspace, "Backspace") { desktop.key(Keysym.BACKSPACE) }
                            Divider()
                            (1..12).forEach { n -> TextKey("F$n") { desktop.key(Keysym.function(n)) } }
                            Divider()
                            TextKey("Home") { desktop.key(Keysym.HOME) }
                            TextKey("End") { desktop.key(Keysym.END) }
                            TextKey("PgUp") { desktop.key(Keysym.PAGE_UP) }
                            TextKey("PgDn") { desktop.key(Keysym.PAGE_DOWN) }
                            TextKey("Ins") { desktop.key(Keysym.INSERT) }
                            TextKey("Del") { desktop.key(Keysym.DELETE) }
                        }
                    }
                    KeyRow {
                        IconKey(Icons.Default.MoreVert, "Menu") { showMenu = true }
                        IconKey(Icons.Default.Keyboard, "Keyboard") { focus.requestFocus(); keyboard?.show() }
                        Divider()
                        TextKey("Esc") { desktop.key(Keysym.ESCAPE) }
                        TextKey("Tab") { desktop.key(Keysym.TAB) }
                        ModifierKeys(desktop, listOf(ModifierLatch.CONTROL, ModifierLatch.ALT, ModifierLatch.SHIFT))
                        Divider()
                        TextKey("←") { desktop.key(Keysym.LEFT) }
                        TextKey("↑") { desktop.key(Keysym.UP) }
                        TextKey("↓") { desktop.key(Keysym.DOWN) }
                        TextKey("→") { desktop.key(Keysym.RIGHT) }
                        Divider()
                        IconKey(Icons.AutoMirrored.Filled.KeyboardReturn, "Enter") { desktop.key(Keysym.RETURN) }
                        Divider()
                        IconKey(Icons.Default.SwapVert, "Scroll mode", active = scrollMode) { scrollMode = !scrollMode }
                        // Long press switches to the terminal shortcuts (Ctrl+Shift+C/V).
                        IconKey(Icons.Default.ContentCopy, "Copy", active = terminal, onLongClick = { terminal = !terminal }) {
                            desktop.copyShortcut(terminal)
                        }
                        IconKey(Icons.Default.ContentPaste, "Paste", active = terminal, onLongClick = { terminal = !terminal }) {
                            desktop.pasteShortcut(terminal)
                        }
                        TextKey("Fn", active = moreKeys) { moreKeys = !moreKeys }
                    }
                }
            }
        }
        KeyboardInput(desktop, focus)
    }

    if (showMenu) {
        ModalBottomSheet(onDismissRequest = { showMenu = false }) {
            Column(
                Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ResolutionPanel(desktop)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                QualityPanel(desktop)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                TextButton(onClick = { showMenu = false; confirmClose = true }) {
                    Icon(Icons.Default.LinkOff, null)
                    Text("  Disconnect")
                }
            }
        }
    }
    if (confirmClose) {
        AlertDialog(
            onDismissRequest = { confirmClose = false },
            title = { Text("Disconnect?") },
            text = { Text("The session stays open on the server, and you can resume it later.") },
            confirmButton = { TextButton(onClick = { confirmClose = false; onDisconnect() }) { Text("Disconnect") } },
            dismissButton = { TextButton(onClick = { confirmClose = false }) { Text("Stay") } },
        )
    }
}

/**
 * One row of keys: centred when it fits (the inner screen), scrolling
 * sideways when it does not (the cover screen).
 */
@Composable
private fun KeyRow(content: @Composable RowScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .horizontalScroll(rememberScrollState())
                .widthIn(min = maxWidth)
                .padding(horizontal = 6.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

@Composable
private fun Divider() {
    VerticalDivider(Modifier.height(28.dp).padding(horizontal = 4.dp))
}

@Composable
private fun ModifierKeys(desktop: DesktopController, which: List<ModifierLatch>) {
    val modifiers by desktop.modifiers.collectAsState()
    which.forEach { m ->
        val mode = modifiers[m] ?: DesktopController.ModifierMode.Off
        // Tap latches for the next key; long press locks until tapped again.
        TextKey(
            label = m.label,
            active = mode != DesktopController.ModifierMode.Off,
            locked = mode == DesktopController.ModifierMode.Locked,
            onLongClick = { desktop.lock(m) },
        ) { desktop.toggle(m) }
    }
}

private val KEY_SIZE = 44.dp

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TextKey(
    label: String,
    active: Boolean = false,
    locked: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .sizeIn(minWidth = KEY_SIZE, minHeight = KEY_SIZE)
            .background(
                when {
                    locked -> colors.primary
                    active -> colors.primaryContainer
                    else -> colors.surfaceContainerHighest
                },
                RoundedCornerShape(10.dp),
            )
            .combinedClickable(onLongClick = onLongClick, onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            textAlign = TextAlign.Center,
            color = if (locked) colors.onPrimary else colors.onSurface,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun IconKey(
    icon: ImageVector,
    description: String,
    active: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(KEY_SIZE)
            .background(if (active) colors.primaryContainer else colors.surfaceContainerHighest, RoundedCornerShape(10.dp))
            .combinedClickable(onLongClick = onLongClick, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, tint = colors.onSurface)
    }
}

/** Hides the status and navigation bars while the desktop is up; a swipe brings them back. */
@Composable
private fun ImmersiveMode() {
    val activity = LocalContext.current as? Activity ?: return
    DisposableEffect(activity) {
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
    }
}
