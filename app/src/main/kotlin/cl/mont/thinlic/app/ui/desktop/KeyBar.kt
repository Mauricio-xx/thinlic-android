package cl.mont.thinlic.app.ui.desktop

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cl.mont.thinlic.app.session.DesktopController
import cl.mont.thinlic.protocol.input.Keysym
import cl.mont.thinlic.protocol.input.ModifierLatch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One key of the bar: a label or an icon, and what it does. */
private class Key(
    val label: String? = null,
    val icon: ImageVector? = null,
    val description: String? = label,
    val active: Boolean = false,
    val locked: Boolean = false,
    /** Drawn in the accent colour, for the keys that act on the bar itself. */
    val accent: Boolean = false,
    /** Fires on press and repeats while held, like a hardware key. */
    val repeat: Boolean = false,
    val onLongClick: (() -> Unit)? = null,
    val onClick: () -> Unit,
)

/**
 * The virtual keys, after AVNC: a compact dark panel of flat keys centred
 * under the desktop, two rows with the arrows as an inverted T. "Fn" adds two
 * rows above for F-keys, editing keys and the clipboard.
 */
@Composable
fun KeyBar(
    desktop: DesktopController,
    moreKeys: Boolean,
    terminal: Boolean,
    onKeyboard: () -> Unit,
    onHide: () -> Unit,
    onMoreKeys: () -> Unit,
    onTerminal: () -> Unit,
) {
    val modifiers by desktop.modifiers.collectAsState()
    fun mod(m: ModifierLatch, icon: ImageVector? = null): Key {
        val mode = modifiers[m] ?: DesktopController.ModifierMode.Off
        // Tap latches for the next key; long press locks until tapped again.
        return Key(
            label = m.label,
            icon = icon,
            active = mode != DesktopController.ModifierMode.Off,
            locked = mode == DesktopController.ModifierMode.Locked,
            onLongClick = { desktop.lock(m) },
        ) { desktop.toggle(m) }
    }
    fun key(label: String, keysym: Int, repeat: Boolean = false) = Key(label, repeat = repeat) { desktop.key(keysym) }
    fun icon(icon: ImageVector, description: String, keysym: Int, repeat: Boolean = false) =
        Key(icon = icon, description = description, repeat = repeat) { desktop.key(keysym) }

    val main = listOf(
        listOf(
            Key(icon = Icons.Default.Keyboard, description = "Keyboard", accent = true, onClick = onKeyboard),
            key("Esc", Keysym.ESCAPE),
            key("Tab", Keysym.TAB),
            mod(ModifierLatch.SHIFT),
            key("Home", Keysym.HOME),
            icon(Icons.Default.KeyboardArrowUp, "Up", Keysym.UP, repeat = true),
            key("End", Keysym.END),
            key("PgUp", Keysym.PAGE_UP, repeat = true),
            Key("Fn", active = moreKeys, onClick = onMoreKeys),
        ),
        listOf(
            Key(icon = Icons.Default.Close, description = "Hide keys", accent = true, onClick = onHide),
            mod(ModifierLatch.SUPER, Icons.Default.GridView),
            mod(ModifierLatch.CONTROL),
            mod(ModifierLatch.ALT),
            icon(Icons.Default.KeyboardArrowLeft, "Left", Keysym.LEFT, repeat = true),
            icon(Icons.Default.KeyboardArrowDown, "Down", Keysym.DOWN, repeat = true),
            icon(Icons.Default.KeyboardArrowRight, "Right", Keysym.RIGHT, repeat = true),
            key("PgDn", Keysym.PAGE_DOWN, repeat = true),
            icon(Icons.AutoMirrored.Filled.Backspace, "Backspace", Keysym.BACKSPACE, repeat = true),
        ),
    )
    // Long press on copy or paste switches to the terminal shortcuts (Ctrl+Shift+C/V).
    val more = listOf(
        (1..9).map { n -> key("F$n", Keysym.function(n)) },
        (10..12).map { n -> key("F$n", Keysym.function(n)) } + listOf(
            key("Ins", Keysym.INSERT),
            key("Del", Keysym.DELETE, repeat = true),
            icon(Icons.AutoMirrored.Filled.KeyboardReturn, "Enter", Keysym.RETURN),
            Key(icon = Icons.Default.ContentCopy, description = "Copy", active = terminal, onLongClick = onTerminal) {
                desktop.copyShortcut(terminal)
            },
            Key(icon = Icons.Default.ContentPaste, description = "Paste", active = terminal, onLongClick = onTerminal) {
                desktop.pasteShortcut(terminal)
            },
        ),
    )

    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(Modifier.horizontalScroll(rememberScrollState()).background(PANEL)) {
            (if (moreKeys) more + main else main).forEach { row ->
                Row { row.forEach { KeyButton(it) } }
            }
        }
    }
}

@Composable
private fun KeyButton(key: Key) {
    val tint = when {
        key.locked -> ACCENT
        key.accent -> ACCENT
        else -> Color.White
    }
    Box(
        Modifier
            .size(KEY_WIDTH, KEY_HEIGHT)
            .background(if (key.active) ACTIVE else Color.Transparent)
            .press(key.repeat, key.onLongClick, key.onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (key.icon != null) {
            Icon(key.icon, key.description, Modifier.size(24.dp), tint = tint)
        } else {
            Text(key.label.orEmpty(), color = tint, maxLines = 1, softWrap = false, fontSize = 15.sp)
        }
    }
}

private val KEY_WIDTH = 52.dp
private val KEY_HEIGHT = 34.dp
private val PANEL = Color(0xFF0E0E0E)
private val ACTIVE = Color(0xFF3A3A3A)
internal val ACCENT = Color(0xFFB59AF0)

/** A click, or with [repeat] a key that fires on press and repeats while held. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.press(repeat: Boolean, onLongClick: (() -> Unit)?, onClick: () -> Unit): Modifier {
    if (!repeat) return combinedClickable(onLongClick = onLongClick, onClick = onClick)
    val current by rememberUpdatedState(onClick)
    return pointerInput(Unit) {
        val input = this
        coroutineScope {
            input.awaitEachGesture {
                awaitFirstDown()
                current()
                val repeating = launch {
                    delay(REPEAT_DELAY_MS)
                    while (true) {
                        current()
                        delay(REPEAT_INTERVAL_MS)
                    }
                }
                waitForUpOrCancellation()
                repeating.cancel()
            }
        }
    }
}

private const val REPEAT_DELAY_MS = 400L
private const val REPEAT_INTERVAL_MS = 50L
