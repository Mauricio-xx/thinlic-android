package cl.mont.thinlic.app.ui.desktop

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import cl.mont.thinlic.app.session.DesktopController
import cl.mont.thinlic.app.ui.TwoPaneWidth
import cl.mont.thinlic.protocol.input.Keysym
import cl.mont.thinlic.protocol.input.ModifierLatch

/**
 * The remote desktop, full screen.
 *
 * On the Fold's inner screen the keys and the quality controls live in a panel
 * beside the desktop, so the near-square screen gives the desktop its full
 * height. On the cover screen they collapse into a bar along the bottom that
 * rides up with the soft keyboard.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DesktopScreen(desktop: DesktopController, onDisconnect: () -> Unit) {
    var scrollMode by rememberSaveable { mutableStateOf(false) }
    var terminal by rememberSaveable { mutableStateOf(false) }
    var showMenu by rememberSaveable { mutableStateOf(false) }
    var confirmClose by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val actions = DesktopActions(
        desktop = desktop,
        scrollMode = scrollMode,
        terminal = terminal,
        onToggleKeyboard = { focus.requestFocus(); keyboard?.show() },
        onToggleScroll = { scrollMode = !scrollMode },
        onToggleTerminal = { terminal = !terminal },
        onMenu = { showMenu = true },
        onDisconnect = { confirmClose = true },
    )

    ImmersiveMode()
    BackHandler { confirmClose = true }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val wide = maxWidth >= TwoPaneWidth
        if (wide) {
            Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                DesktopCanvas(desktop, scrollMode, Modifier.weight(1f).fillMaxHeight())
                VerticalDivider()
                SidePanel(actions, Modifier.width(SIDE_PANEL_WIDTH).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                DesktopCanvas(desktop, scrollMode, Modifier.weight(1f).fillMaxWidth())
                KeyBar(actions, Modifier.fillMaxWidth())
            }
        }
        KeyboardInput(desktop, focus)
    }

    if (showMenu) {
        ModalBottomSheet(onDismissRequest = { showMenu = false }) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState())) {
                QualityPanel(desktop)
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                TextButton(onClick = { showMenu = false; confirmClose = true }) {
                    Icon(Icons.Default.LinkOff, null); Text("  Desconectar")
                }
            }
        }
    }
    if (confirmClose) {
        AlertDialog(
            onDismissRequest = { confirmClose = false },
            title = { Text("¿Desconectar?") },
            text = { Text("La sesión sigue abierta en el servidor y puedes retomarla después.") },
            confirmButton = { TextButton(onClick = { confirmClose = false; onDisconnect() }) { Text("Desconectar") } },
            dismissButton = { TextButton(onClick = { confirmClose = false }) { Text("Seguir") } },
        )
    }
}

private val SIDE_PANEL_WIDTH = 248.dp

/** What the key bar and the side panel can do; one set of actions, two layouts. */
private class DesktopActions(
    val desktop: DesktopController,
    val scrollMode: Boolean,
    val terminal: Boolean,
    val onToggleKeyboard: () -> Unit,
    val onToggleScroll: () -> Unit,
    val onToggleTerminal: () -> Unit,
    val onMenu: () -> Unit,
    val onDisconnect: () -> Unit,
)

/** The cover screen: one scrolling row of keys above the soft keyboard. */
@Composable
private fun KeyBar(a: DesktopActions, modifier: Modifier) {
    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // First, under the thumb, rather than floating over a corner of
            // the desktop where it would hide window buttons.
            IconKey(Icons.Default.MoreVert, "Menú", onClick = a.onMenu)
            IconKey(Icons.Default.Keyboard, "Teclado", onClick = a.onToggleKeyboard)
            ModifierKeys(a.desktop)
            TextKey("Esc") { a.desktop.key(Keysym.ESCAPE) }
            TextKey("Tab") { a.desktop.key(Keysym.TAB) }
            TextKey("↵") { a.desktop.key(Keysym.RETURN) }
            ArrowKeys(a.desktop)
            IconKey(Icons.Default.SwapVert, "Modo scroll", active = a.scrollMode, onClick = a.onToggleScroll)
            ClipboardKeys(a)
            NavigationKeys(a.desktop)
            (1..12).forEach { n -> TextKey("F$n") { a.desktop.key(Keysym.function(n)) } }
        }
    }
}

/** The inner screen: everything at hand in a column beside the desktop. */
@Composable
private fun SidePanel(a: DesktopActions, modifier: Modifier) {
    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainer) {
        Row {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconKey(Icons.Default.Keyboard, "Teclado", onClick = a.onToggleKeyboard)
                    IconKey(Icons.Default.SwapVert, "Modo scroll", active = a.scrollMode, onClick = a.onToggleScroll)
                    IconKey(Icons.Default.LinkOff, "Desconectar", onClick = a.onDisconnect)
                }
                KeyGrid { ModifierKeys(a.desktop) }
                KeyGrid {
                    TextKey("Esc") { a.desktop.key(Keysym.ESCAPE) }
                    TextKey("Tab") { a.desktop.key(Keysym.TAB) }
                    TextKey("↵") { a.desktop.key(Keysym.RETURN) }
                    TextKey("⌫") { a.desktop.key(Keysym.BACKSPACE) }
                }
                KeyGrid { ArrowKeys(a.desktop) }
                KeyGrid { NavigationKeys(a.desktop) }
                KeyGrid { ClipboardKeys(a) }
                KeyGrid { (1..12).forEach { n -> TextKey("F$n") { a.desktop.key(Keysym.function(n)) } } }
                HorizontalDivider()
                QualityPanel(a.desktop)
            }
            ScrollStrip(a.desktop)
        }
    }
}

@Composable
private fun KeyGrid(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        content()
    }
}

@Composable
private fun ModifierKeys(desktop: DesktopController) {
    val modifiers by desktop.modifiers.collectAsState()
    ModifierLatch.entries.forEach { m ->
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

@Composable
private fun ArrowKeys(desktop: DesktopController) {
    TextKey("←") { desktop.key(Keysym.LEFT) }
    TextKey("↑") { desktop.key(Keysym.UP) }
    TextKey("↓") { desktop.key(Keysym.DOWN) }
    TextKey("→") { desktop.key(Keysym.RIGHT) }
}

@Composable
private fun NavigationKeys(desktop: DesktopController) {
    TextKey("Inicio") { desktop.key(Keysym.HOME) }
    TextKey("Fin") { desktop.key(Keysym.END) }
    TextKey("RePág") { desktop.key(Keysym.PAGE_UP) }
    TextKey("AvPág") { desktop.key(Keysym.PAGE_DOWN) }
    TextKey("Supr") { desktop.key(Keysym.DELETE) }
}

/** Tap: copy or paste. Long press: switch to the terminal shortcuts (Ctrl+Shift). */
@Composable
private fun ClipboardKeys(a: DesktopActions) {
    IconKey(Icons.Default.ContentCopy, "Copiar", active = a.terminal, onLongClick = a.onToggleTerminal) {
        a.desktop.copyShortcut(a.terminal)
    }
    IconKey(Icons.Default.ContentPaste, "Pegar", active = a.terminal, onLongClick = a.onToggleTerminal) {
        a.desktop.pasteShortcut(a.terminal)
    }
}

/**
 * A strip along the panel's edge: slide a thumb on it and the remote desktop
 * scrolls where the pointer last was. Two-finger scrolling on the desktop
 * fights the pinch; this has the gesture to itself.
 */
@Composable
private fun ScrollStrip(desktop: DesktopController) {
    var travel by remember { mutableStateOf(0f) }
    Box(
        Modifier
            .width(28.dp)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .pointerInput(Unit) {
                detectVerticalDragGestures(onDragEnd = { travel = 0f }) { change, dy ->
                    change.consume()
                    travel += dy
                    while (kotlin.math.abs(travel) >= 40f) {
                        desktop.scroll(up = travel > 0)
                        travel -= if (travel > 0) 40f else -40f
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text("⇕", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** At least 48dp, the minimum a thumb hits reliably. */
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
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .background(
                when {
                    locked -> colors.primary
                    active -> colors.primaryContainer
                    else -> colors.surfaceContainerHighest
                },
                RoundedCornerShape(10.dp),
            )
            .combinedClickable(onLongClick = onLongClick, onClick = onClick)
            .padding(horizontal = 10.dp),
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
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .height(48.dp)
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
