package cl.mont.thinlic.protocol.input

import cl.mont.thinlic.protocol.wire.codePointList

/**
 * X11 keysyms, the key codes RFB's `KeyEvent` carries.
 *
 * RFB does not send scan codes; it sends X11 keysyms (RFC 6143 section 7.5.4).
 * For printable characters the keysym is the Unicode scalar for anything in
 * Latin-1, and `0x01000000 + scalar` above that. Non-printing keys have fixed
 * values from X11's `keysymdef.h`.
 *
 * This matters more on a phone than on a desktop: an Android software keyboard
 * (IME) hands us characters, not keys, and it usually has no Ctrl, Alt, Esc,
 * Tab, function or arrow keys at all. Those have to come from our own
 * on-screen toolbar, and every one of them needs its keysym here.
 *
 * Keysyms fit in 29 bits, so they are plain [Int]s.
 */
object Keysym {

    // Modifiers

    const val SHIFT_LEFT = 0xFFE1
    const val SHIFT_RIGHT = 0xFFE2
    const val CONTROL_LEFT = 0xFFE3
    const val CONTROL_RIGHT = 0xFFE4
    const val CAPS_LOCK = 0xFFE5
    const val META_LEFT = 0xFFE7
    const val META_RIGHT = 0xFFE8
    const val ALT_LEFT = 0xFFE9
    const val ALT_RIGHT = 0xFFEA

    /**
     * The Super/Windows key. Most Linux desktops bind it to the activities or
     * overview shortcut, so the toolbar needs it.
     */
    const val SUPER_LEFT = 0xFFEB
    const val SUPER_RIGHT = 0xFFEC

    // Editing and navigation

    const val BACKSPACE = 0xFF08
    const val TAB = 0xFF09
    const val RETURN = 0xFF0D
    const val ESCAPE = 0xFF1B
    const val DELETE = 0xFFFF
    const val HOME = 0xFF50
    const val LEFT = 0xFF51
    const val UP = 0xFF52
    const val RIGHT = 0xFF53
    const val DOWN = 0xFF54
    const val PAGE_UP = 0xFF55
    const val PAGE_DOWN = 0xFF56
    const val END = 0xFF57
    const val INSERT = 0xFF63
    const val SPACE = 0x0020

    // Function keys

    /**
     * F1 through F12. X11 lays them out contiguously from `0xFFBE`.
     * @param number 1 through 12.
     */
    fun function(number: Int): Int {
        require(number in 1..12) { "function key outside F1...F12: $number" }
        return 0xFFBE + (number - 1)
    }

    // Printable characters

    /**
     * The keysym for a Unicode code point.
     *
     * Latin-1 maps one to one; everything above it uses X11's Unicode
     * escape, `0x01000000 + scalar`. That range is what lets the phone's
     * keyboard type accented and non-Latin characters at all.
     */
    fun unicode(codePoint: Int): Int = if (codePoint <= 0xFF) codePoint else 0x01000000 + codePoint

    /** The keysym for a character in the Basic Multilingual Plane. */
    fun unicode(char: Char): Int = unicode(char.code)

    /**
     * The keysyms for a string, one per code point (not per UTF-16 unit).
     *
     * Used for pasting and for the software keyboard, which delivers whole
     * strings rather than individual key presses.
     */
    fun keysyms(text: String): List<Int> = text.codePointList().map(::unicode)
}

/**
 * A modifier that the on-screen toolbar can latch.
 *
 * A physical keyboard reports modifiers as held state. A touch toolbar cannot:
 * the user taps Ctrl, then taps C, and expects Ctrl+C. So modifiers are
 * latched — held down until the next non-modifier key is sent, then released.
 * [ModifierLatch] tracks that, and [StickyModifiers] applies it.
 *
 * @property keysym the keysym pressed for this modifier.
 * @property label the label to show on the toolbar button.
 */
enum class ModifierLatch(val keysym: Int, val label: String) {
    CONTROL(Keysym.CONTROL_LEFT, "Ctrl"),
    ALT(Keysym.ALT_LEFT, "Alt"),
    SHIFT(Keysym.SHIFT_LEFT, "Shift"),
    SUPER(Keysym.SUPER_LEFT, "Super"),
}
