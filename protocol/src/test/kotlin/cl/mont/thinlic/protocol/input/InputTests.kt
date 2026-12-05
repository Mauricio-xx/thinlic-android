package cl.mont.thinlic.protocol.input

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KeysymTests {

    @Test
    fun testLatin1MapsToItsOwnScalar() {
        assertEquals(0x41, Keysym.unicode('A'))
        assertEquals(0x20, Keysym.unicode(' '))
        assertEquals(0xFF, Keysym.unicode('\u00FF'))
    }

    @Test
    fun testAboveLatin1UsesTheUnicodeEscape() {
        // X11 encodes anything past Latin-1 as 0x01000000 + scalar. Without
        // this, accented and non-Latin keyboards cannot type at all.
        assertEquals(0x0100_0100, Keysym.unicode('\u0100'))
        assertEquals(0x0100_20AC, Keysym.unicode('\u20AC')) // euro sign
    }

    @Test
    fun testLatin1BoundaryIsInclusive() {
        assertEquals(0xFF, Keysym.unicode('\u00FF'))
        assertEquals(0x0100_0100, Keysym.unicode('\u0100'))
    }

    @Test
    fun testFunctionKeysAreContiguous() {
        assertEquals(0xFFBE, Keysym.function(1))
        assertEquals(0xFFC9, Keysym.function(12))
        for (n in 1..12) {
            assertEquals(0xFFBE + (n - 1), Keysym.function(n))
        }
    }

    @Test
    fun testKnownNonPrintingKeysyms() {
        // Pinned against X11 keysymdef.h.
        assertEquals(0xFF1B, Keysym.ESCAPE)
        assertEquals(0xFF09, Keysym.TAB)
        assertEquals(0xFF0D, Keysym.RETURN)
        assertEquals(0xFF08, Keysym.BACKSPACE)
        assertEquals(0xFFE3, Keysym.CONTROL_LEFT)
        assertEquals(0xFFE9, Keysym.ALT_LEFT)
        assertEquals(0xFFEB, Keysym.SUPER_LEFT)
        assertEquals(0xFF51, Keysym.LEFT)
        assertEquals(0xFF52, Keysym.UP)
        assertEquals(0xFF53, Keysym.RIGHT)
        assertEquals(0xFF54, Keysym.DOWN)
    }

    @Test
    fun testKeysymsForText() {
        assertEquals(listOf(0x61, 0x62), Keysym.keysyms("ab"))
        assertEquals(emptyList<Int>(), Keysym.keysyms(""))
    }
}

class StickyModifiersTests {

    @Test
    fun testPlainKeySendsPressThenRelease() {
        val mods = StickyModifiers()
        val events = mods.transitionsForKeysym(Keysym.unicode('a'))
        assertEquals(
            listOf(
                KeyTransition(keysym = 0x61, isDown = true),
                KeyTransition(keysym = 0x61, isDown = false),
            ),
            events,
        )
    }

    @Test
    fun testLatchedControlWrapsTheKey() {
        val mods = StickyModifiers()
        mods.toggleLatch(ModifierLatch.CONTROL)
        val events = mods.transitionsForKeysym(Keysym.unicode('c'))
        assertEquals(
            listOf(
                KeyTransition(keysym = Keysym.CONTROL_LEFT, isDown = true),
                KeyTransition(keysym = 0x63, isDown = true),
                KeyTransition(keysym = 0x63, isDown = false),
                KeyTransition(keysym = Keysym.CONTROL_LEFT, isDown = false),
            ),
            events,
        )
    }

    @Test
    fun testLatchClearsAfterOneKey() {
        val mods = StickyModifiers()
        mods.toggleLatch(ModifierLatch.CONTROL)
        mods.transitionsForKeysym(Keysym.unicode('c'))
        assertFalse(mods.isActive(ModifierLatch.CONTROL))

        // The next key must be plain, not another shortcut.
        val events = mods.transitionsForKeysym(Keysym.unicode('v'))
        assertEquals(2, events.size)
    }

    @Test
    fun testEveryPressHasAMatchingRelease() {
        // The invariant that keeps a session usable: no key may be left down.
        val mods = StickyModifiers()
        mods.toggleLatch(ModifierLatch.CONTROL)
        mods.toggleLatch(ModifierLatch.ALT)
        val events = mods.transitionsForKeysym(Keysym.function(2))

        val held = mutableMapOf<Int, Int>()
        for (event in events) {
            held[event.keysym] = (held[event.keysym] ?: 0) + if (event.isDown) 1 else -1
        }
        assertTrue(held.values.all { it == 0 }, "a key was left held: $held")
    }

    @Test
    fun testModifiersNestProperly() {
        val mods = StickyModifiers()
        mods.toggleLatch(ModifierLatch.CONTROL)
        mods.toggleLatch(ModifierLatch.ALT)
        val events = mods.transitionsForKeysym(Keysym.function(2))

        // Ctrl+Alt+F2: both modifiers down, key, both up in reverse order.
        assertEquals(6, events.size)
        assertTrue(events[0].isDown)
        assertTrue(events[1].isDown)
        assertEquals(Keysym.function(2), events[2].keysym)
        assertTrue(events[2].isDown)
        assertEquals(Keysym.function(2), events[3].keysym)
        assertFalse(events[3].isDown)
        assertFalse(events[4].isDown)
        assertFalse(events[5].isDown)
        // Release order mirrors press order.
        assertEquals(events[0].keysym, events[5].keysym)
        assertEquals(events[1].keysym, events[4].keysym)
    }

    @Test
    fun testTappingALatchedModifierTurnsItOff() {
        val mods = StickyModifiers()
        mods.toggleLatch(ModifierLatch.CONTROL)
        assertTrue(mods.isLatched(ModifierLatch.CONTROL))
        mods.toggleLatch(ModifierLatch.CONTROL)
        assertFalse(mods.isActive(ModifierLatch.CONTROL))
    }

    @Test
    fun testLockedModifierSurvivesMultipleKeys() {
        val mods = StickyModifiers()
        mods.lock(ModifierLatch.SHIFT)

        repeat(3) {
            val events = mods.transitionsForKeysym(Keysym.RIGHT)
            // Shift stays down, so only the arrow releases: down, down, up.
            assertEquals(3, events.size)
            assertEquals(Keysym.SHIFT_LEFT, events[0].keysym)
            assertTrue(events[0].isDown)
            assertFalse(events[2].isDown)
            assertEquals(Keysym.RIGHT, events[2].keysym)
            assertTrue(mods.isLocked(ModifierLatch.SHIFT))
        }
    }

    @Test
    fun testTappingALockedModifierUnlocksIt() {
        val mods = StickyModifiers()
        mods.lock(ModifierLatch.CONTROL)
        mods.toggleLatch(ModifierLatch.CONTROL)
        assertFalse(mods.isActive(ModifierLatch.CONTROL))
    }

    @Test
    fun testLockSupersedesLatch() {
        val mods = StickyModifiers()
        mods.toggleLatch(ModifierLatch.CONTROL)
        mods.lock(ModifierLatch.CONTROL)
        assertTrue(mods.isLocked(ModifierLatch.CONTROL))
        assertFalse(mods.isLatched(ModifierLatch.CONTROL))
    }

    @Test
    fun testReleaseAllFreesHeldModifiers() {
        val mods = StickyModifiers()
        mods.lock(ModifierLatch.CONTROL)
        mods.toggleLatch(ModifierLatch.ALT)

        val events = mods.releaseAll()
        assertEquals(2, events.size)
        assertTrue(events.all { !it.isDown })
        assertTrue(mods.active.isEmpty())
    }

    @Test
    fun testReleaseAllOnACleanStateSendsNothing() {
        val mods = StickyModifiers()
        assertTrue(mods.releaseAll().isEmpty())
    }

    @Test
    fun testTypedTextAppliesModifiersToTheFirstKeyOnly() {
        val mods = StickyModifiers()
        mods.toggleLatch(ModifierLatch.CONTROL)
        val events = mods.transitionsForText("ab")

        // Ctrl+a (4 events), then a plain b (2 events).
        assertEquals(6, events.size)
        assertEquals(Keysym.CONTROL_LEFT, events[0].keysym)
        assertEquals(0x62, events[4].keysym)
        assertEquals(0x62, events[5].keysym)
        assertFalse(mods.isActive(ModifierLatch.CONTROL))
    }

    @Test
    fun testTypedTextWithNoModifiersIsJustKeyPairs() {
        val mods = StickyModifiers()
        val events = mods.transitionsForText("hey")
        assertEquals(6, events.size)
        assertEquals(listOf(0x68, 0x68, 0x65, 0x65, 0x79, 0x79), events.map { it.keysym })
    }
}
