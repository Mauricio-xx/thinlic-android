package cl.mont.thinlic.app.ui.desktop

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardHide
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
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
    /** Fires on press and repeats while held, like a hardware key. */
    val repeat: Boolean = false,
    val onLongClick: (() -> Unit)? = null,
    val onClick: () -> Unit,
)

/**
 * The virtual keys, after AVNC: a grid of equal keys in two rows that
 * stretches across the screen, and scrolls sideways only where it cannot fit
 * (the cover screen). Arrows sit as an inverted T. "Fn" adds a row of F-keys
 * above it.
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
    fun mod(m: ModifierLatch): Key {
        val mode = modifiers[m] ?: DesktopController.ModifierMode.Off
        // Tap latches for the next key; long press locks until tapped again.
        return Key(
            label = m.label,
            active = mode != DesktopController.ModifierMode.Off,
            locked = mode == DesktopController.ModifierMode.Locked,
            onLongClick = { desktop.lock(m) },
        ) { desktop.toggle(m) }
    }
    fun key(label: String, keysym: Int, repeat: Boolean = false) = Key(label, repeat = repeat) { desktop.key(keysym) }
    fun icon(icon: ImageVector, description: String, keysym: Int, repeat: Boolean = false) =
        Key(icon = icon, description = description, repeat = repeat) { desktop.key(keysym) }

    // Long press on copy or paste switches to the terminal shortcuts (Ctrl+Shift+C/V).
    val main = listOf(
        listOf(
            Key(icon = Icons.Default.Keyboard, description = "Keyboard", onClick = onKeyboard),
            key("Esc", Keysym.ESCAPE),
            mod(ModifierLatch.CONTROL),
            mod(ModifierLatch.ALT),
            icon(Icons.AutoMirrored.Filled.Backspace, "Backspace", Keysym.BACKSPACE, repeat = true),
            key("Home", Keysym.HOME),
            icon(Icons.Default.KeyboardArrowUp, "Up", Keysym.UP, repeat = true),
            key("End", Keysym.END),
            key("PgUp", Keysym.PAGE_UP, repeat = true),
            Key(icon = Icons.Default.ContentCopy, description = "Copy", active = terminal, onLongClick = onTerminal) {
                desktop.copyShortcut(terminal)
            },
            Key("Fn", active = moreKeys, onClick = onMoreKeys),
        ),
        listOf(
            Key(icon = Icons.Default.KeyboardHide, description = "Hide keys", onClick = onHide),
            key("Tab", Keysym.TAB),
            mod(ModifierLatch.SHIFT),
            mod(ModifierLatch.SUPER),
            icon(Icons.AutoMirrored.Filled.KeyboardReturn, "Enter", Keysym.RETURN),
            icon(Icons.Default.KeyboardArrowLeft, "Left", Keysym.LEFT, repeat = true),
            icon(Icons.Default.KeyboardArrowDown, "Down", Keysym.DOWN, repeat = true),
            icon(Icons.Default.KeyboardArrowRight, "Right", Keysym.RIGHT, repeat = true),
            key("PgDn", Keysym.PAGE_DOWN, repeat = true),
            Key(icon = Icons.Default.ContentPaste, description = "Paste", active = terminal, onLongClick = onTerminal) {
                desktop.pasteShortcut(terminal)
            },
            key("Del", Keysym.DELETE, repeat = true),
        ),
    )
    val fKeys = listOf((1..12).map { n -> key("F$n", Keysym.function(n)) } + key("Ins", Keysym.INSERT))

    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(4.dp)) {
            if (moreKeys) KeyGrid(fKeys)
            KeyGrid(main)
        }
    }
}

@Composable
private fun KeyGrid(rows: List<List<Key>>) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = rows.maxOf { it.size }
        val cell = max(KEY_MIN_WIDTH, maxWidth / columns)
        Column(Modifier.horizontalScroll(rememberScrollState())) {
            rows.forEach { row ->
                Row { row.forEach { KeyButton(it, Modifier.size(cell, KEY_HEIGHT)) } }
            }
        }
    }
}

@Composable
private fun KeyButton(key: Key, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val content = if (key.locked) colors.onPrimary else colors.onSurface
    Box(modifier.padding(2.dp)) {
        Box(
            Modifier
                .matchParentSize()
                .clip(RoundedCornerShape(6.dp))
                .background(
                    when {
                        key.locked -> colors.primary
                        key.active -> colors.primaryContainer
                        else -> colors.surfaceContainerHighest
                    },
                )
                .press(key.repeat, key.onLongClick, key.onClick),
            contentAlignment = Alignment.Center,
        ) {
            if (key.icon != null) {
                Icon(key.icon, key.description, Modifier.size(20.dp), tint = content)
            } else {
                Text(
                    key.label.orEmpty(),
                    textAlign = TextAlign.Center,
                    color = content,
                    maxLines = 1,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

private val KEY_MIN_WIDTH = 40.dp
private val KEY_HEIGHT = 42.dp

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
