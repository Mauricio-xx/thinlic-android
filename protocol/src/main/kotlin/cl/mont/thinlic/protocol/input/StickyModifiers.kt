package cl.mont.thinlic.protocol.input

import cl.mont.thinlic.protocol.rfb.RFBClientMessage
import cl.mont.thinlic.protocol.wire.codePointList

/** A single key transition to send to the server. */
data class KeyTransition(val keysym: Int, val isDown: Boolean) {
    /** The encoded `KeyEvent` for this transition. */
    val wireBytes: ByteArray get() = RFBClientMessage.keyEvent(keysym, isDown)
}

/**
 * Turns latched on-screen modifiers into well-formed key sequences.
 *
 * On a physical keyboard, Ctrl+C is Ctrl held while C is struck. A touch
 * toolbar cannot express "held": the user taps Ctrl, then taps C. So the
 * toolbar latches modifiers, and this type expands a latched set plus a key
 * into the press/release sequence a server expects:
 *
 * ```text
 * Ctrl down, C down, C up, Ctrl up
 * ```
 *
 * Latches clear after one key, which matches what people expect from
 * sticky-keys behaviour everywhere else. [lock] keeps a modifier held across
 * several keys instead, for things like Ctrl+Alt+F2 or holding Shift to
 * select a run of text with the arrow keys.
 *
 * Getting the releases right is not cosmetic. RFB has no way to resynchronise
 * modifier state, so a `Ctrl down` with no matching `Ctrl up` leaves the
 * server convinced Ctrl is held forever, and every later keystroke becomes a
 * shortcut. That is the single most common way a touch VNC client becomes
 * unusable mid-session.
 */
class StickyModifiers {
    private val latchedSet = mutableSetOf<ModifierLatch>()
    private val lockedSet = mutableSetOf<ModifierLatch>()

    /** Modifiers latched for the next key only. */
    val latched: Set<ModifierLatch> get() = latchedSet.toSet()

    /** Modifiers held until explicitly released. */
    val locked: Set<ModifierLatch> get() = lockedSet.toSet()

    /** Every modifier currently in effect. */
    val active: Set<ModifierLatch> get() = latchedSet + lockedSet

    fun isLatched(modifier: ModifierLatch): Boolean = modifier in latchedSet
    fun isLocked(modifier: ModifierLatch): Boolean = modifier in lockedSet
    fun isActive(modifier: ModifierLatch): Boolean = modifier in latchedSet || modifier in lockedSet

    // Toolbar actions

    /**
     * Toggles a one-shot latch, as a tap on the toolbar button does.
     *
     * Tapping a locked modifier unlocks it, so one button cycles
     * off -> latched -> off, and a long press is what reaches [lock].
     */
    fun toggleLatch(modifier: ModifierLatch) {
        if (lockedSet.remove(modifier)) return
        if (!latchedSet.remove(modifier)) latchedSet.add(modifier)
    }

    /** Locks a modifier until it is tapped again, as a long press does. */
    fun lock(modifier: ModifierLatch) {
        latchedSet.remove(modifier)
        lockedSet.add(modifier)
    }

    /**
     * Clears every latch and lock.
     *
     * The transitions it returns release whatever was held, so calling this on
     * disconnect leaves no modifier stuck on the server.
     */
    fun releaseAll(): List<KeyTransition> {
        val held = active
        latchedSet.clear()
        lockedSet.clear()
        return held.sortedBy { it.keysym }.map { KeyTransition(it.keysym, isDown = false) }
    }

    // Sending keys

    /**
     * Expands a key press into the full sequence, applying active modifiers.
     *
     * Modifiers press in ascending keysym order and release in the reverse,
     * so the sequence nests properly. One-shot latches clear; locks stay.
     */
    fun transitionsForKeysym(keysym: Int): List<KeyTransition> {
        val modifiers = active.sortedBy { it.keysym }

        val result = ArrayList<KeyTransition>(modifiers.size * 2 + 2)
        for (modifier in modifiers) {
            result.add(KeyTransition(modifier.keysym, isDown = true))
        }
        result.add(KeyTransition(keysym, isDown = true))
        result.add(KeyTransition(keysym, isDown = false))
        for (modifier in modifiers.asReversed()) {
            if (modifier !in lockedSet) result.add(KeyTransition(modifier.keysym, isDown = false))
        }

        latchedSet.clear()
        return result
    }

    /**
     * Expands typed text into transitions, one key per code point.
     *
     * Active modifiers apply to the first code point only. Typing a word with
     * Ctrl latched should mean Ctrl+<first letter> and then plain letters, not
     * a run of shortcuts.
     */
    fun transitionsForText(text: String): List<KeyTransition> =
        text.codePointList().flatMap { transitionsForKeysym(Keysym.unicode(it)) }
}
