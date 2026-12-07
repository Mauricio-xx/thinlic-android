package cl.mont.thinlic.app.ui.desktop

import android.view.InputDevice
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import cl.mont.thinlic.app.session.DesktopController
import cl.mont.thinlic.protocol.input.Keysym

/**
 * Text before the cursor, so the soft keyboard always has something to delete:
 * a backspace on an empty field is often swallowed by the IME instead of
 * reaching us.
 */
private const val SENTINEL = "  "

/**
 * An invisible text field that turns the soft keyboard into remote key events.
 * A hardware keyboard's keys are taken before they reach it, by [HardwareKeys].
 *
 * The soft keyboard speaks text, not keys, so each change is diffed against
 * the sentinel: characters removed are backspaces, characters added are typed.
 */
@Composable
fun KeyboardInput(desktop: DesktopController, focusRequester: FocusRequester) {
    var value by remember { mutableStateOf(TextFieldValue(SENTINEL, TextRange(SENTINEL.length))) }

    BasicTextField(
        value = value,
        onValueChange = { new ->
            val old = value.text
            val common = old.commonPrefixWith(new.text).length
            repeat(old.length - common) { desktop.key(Keysym.BACKSPACE) }
            val typed = new.text.substring(common)
            typed.split('\n').forEachIndexed { i, part ->
                if (i > 0) desktop.key(Keysym.RETURN)
                if (part.isNotEmpty()) desktop.type(part)
            }
            value = TextFieldValue(SENTINEL, TextRange(SENTINEL.length))
        },
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Text,
        ),
        modifier = Modifier
            .size(1.dp)
            .alpha(0f)
            .focusRequester(focusRequester),
    )
}

/**
 * A hardware keyboard's real presses and releases, sent as they are, so
 * modifiers and shortcuts reach the desktop as from a PC keyboard.
 */
class HardwareKeys(private val desktop: DesktopController) {
    /**
     * Keys pressed, by key code, so the release sends the same keysym even if
     * Shift was let go in between.
     */
    private val held = mutableMapOf<Int, Int>()

    /** True if the event was taken for the desktop. */
    fun onKeyEvent(event: KeyEvent): Boolean {
        val native = event.nativeKeyEvent
        // Soft keyboards also send some key events; their text comes through
        // the text field, so only physical keyboards are taken here.
        if (native.device?.isVirtual != false || native.source and InputDevice.SOURCE_KEYBOARD == 0) return false
        return when (event.type) {
            KeyEventType.KeyDown -> {
                val keysym = keysymFor(native) ?: return false
                if (native.repeatCount == 0) held[native.keyCode] = keysym
                desktop.rawKey(keysym, down = true)
                true
            }
            KeyEventType.KeyUp -> {
                val keysym = held.remove(native.keyCode) ?: keysymFor(native) ?: return false
                desktop.rawKey(keysym, down = false)
                true
            }
            else -> false
        }
    }
}

/** An X11 keysym for a hardware key, or null to let Android handle it. */
fun keysymFor(e: AndroidKeyEvent): Int? {
    special[e.keyCode]?.let { return it }
    if (e.keyCode in AndroidKeyEvent.KEYCODE_F1..AndroidKeyEvent.KEYCODE_F12) {
        return Keysym.function(e.keyCode - AndroidKeyEvent.KEYCODE_F1 + 1)
    }
    // Ctrl and Alt go as their own key events, so the character is taken
    // without them; Shift stays, because X expects 'C', not 'c', under Shift.
    val meta = e.metaState and (AndroidKeyEvent.META_SHIFT_MASK or AndroidKeyEvent.META_CAPS_LOCK_ON)
    val char = e.getUnicodeChar(meta)
    return if (char > 0) Keysym.unicode(char) else null
}

private val special = mapOf(
    AndroidKeyEvent.KEYCODE_ENTER to Keysym.RETURN,
    AndroidKeyEvent.KEYCODE_NUMPAD_ENTER to Keysym.RETURN,
    AndroidKeyEvent.KEYCODE_DEL to Keysym.BACKSPACE,
    AndroidKeyEvent.KEYCODE_FORWARD_DEL to Keysym.DELETE,
    AndroidKeyEvent.KEYCODE_TAB to Keysym.TAB,
    AndroidKeyEvent.KEYCODE_ESCAPE to Keysym.ESCAPE,
    AndroidKeyEvent.KEYCODE_DPAD_LEFT to Keysym.LEFT,
    AndroidKeyEvent.KEYCODE_DPAD_RIGHT to Keysym.RIGHT,
    AndroidKeyEvent.KEYCODE_DPAD_UP to Keysym.UP,
    AndroidKeyEvent.KEYCODE_DPAD_DOWN to Keysym.DOWN,
    AndroidKeyEvent.KEYCODE_MOVE_HOME to Keysym.HOME,
    AndroidKeyEvent.KEYCODE_MOVE_END to Keysym.END,
    AndroidKeyEvent.KEYCODE_PAGE_UP to Keysym.PAGE_UP,
    AndroidKeyEvent.KEYCODE_PAGE_DOWN to Keysym.PAGE_DOWN,
    AndroidKeyEvent.KEYCODE_INSERT to Keysym.INSERT,
    AndroidKeyEvent.KEYCODE_SHIFT_LEFT to Keysym.SHIFT_LEFT,
    AndroidKeyEvent.KEYCODE_SHIFT_RIGHT to Keysym.SHIFT_RIGHT,
    AndroidKeyEvent.KEYCODE_CTRL_LEFT to Keysym.CONTROL_LEFT,
    AndroidKeyEvent.KEYCODE_CTRL_RIGHT to Keysym.CONTROL_RIGHT,
    AndroidKeyEvent.KEYCODE_ALT_LEFT to Keysym.ALT_LEFT,
    AndroidKeyEvent.KEYCODE_ALT_RIGHT to Keysym.ALT_RIGHT,
    AndroidKeyEvent.KEYCODE_META_LEFT to Keysym.SUPER_LEFT,
    AndroidKeyEvent.KEYCODE_META_RIGHT to Keysym.SUPER_RIGHT,
    AndroidKeyEvent.KEYCODE_CAPS_LOCK to Keysym.CAPS_LOCK,
    AndroidKeyEvent.KEYCODE_SPACE to Keysym.SPACE,
)
