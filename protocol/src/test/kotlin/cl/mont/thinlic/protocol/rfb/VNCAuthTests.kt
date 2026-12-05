package cl.mont.thinlic.protocol.rfb

import cl.mont.thinlic.protocol.hex
import cl.mont.thinlic.protocol.sequence
import cl.mont.thinlic.protocol.wire.WireException
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

// Expected values come from `openssl enc -des-ecb -nopad` (legacy provider),
// not from this code, so a mistake here cannot agree with itself.

class DESTests {

    /** The textbook vector, worked through step by step in most DES write-ups. */
    @Test
    fun testEncryptsTheClassicVector() {
        val des = DES(hex("133457799bbcdff1"))
        assertArrayEquals(hex("85e813540f0ab405"), des.encrypt(hex("0123456789abcdef")))
    }

    @Test
    fun testDecryptUndoesEncrypt() {
        val des = DES(hex("133457799bbcdff1"))
        assertArrayEquals(hex("0123456789abcdef"), des.decrypt(hex("85e813540f0ab405")))
    }

    /** Parity bits are ignored, so flipping every low bit changes nothing. */
    @Test
    fun testIgnoresParityBits() {
        val key = hex("133457799bbcdff1")
        val flipped = ByteArray(key.size) { (key[it].toInt() xor 1).toByte() }
        assertArrayEquals(hex("85e813540f0ab405"), DES(flipped).encrypt(hex("0123456789abcdef")))
    }
}

class VNCAuthTests {

    /**
     * `vncpasswd` stores "password" as dbd83cfd727a1458, a value quoted all
     * over the VNC world. ThinLinc's `vncpassword` is base64 of exactly that.
     */
    @Test
    fun testRecoversTheSessionPasswordFromThinLincsField() {
        val password = VNCAuth.sessionPassword("29g8/XJ6FFg=")
        assertArrayEquals("password".encodeToByteArray(), password)
    }

    @Test
    fun testRejectsAFieldThatIsNotEightBytes() {
        assertThrows<WireException> { VNCAuth.sessionPassword("AAAA") }
        assertThrows<WireException> { VNCAuth.sessionPassword("not base64!") }
    }

    /**
     * The key is the password with each byte bit-reversed: "password" becomes
     * 0e86ceceeef64e26, and the challenge is encrypted under that.
     */
    @Test
    fun testAnswersTheChallengeWithBitReversedKey() {
        val challenge = sequence(16)
        val response = VNCAuth.response(challenge, "password".encodeToByteArray())
        assertArrayEquals(hex("b866924125c8eebb9debc1db61c538e2"), response)
    }

    @Test
    fun testPadsAShortPasswordWithZeros() {
        val challenge = sequence(16)
        assertArrayEquals(
            VNCAuth.response(challenge, "pass".encodeToByteArray() + ByteArray(4)),
            VNCAuth.response(challenge, "pass".encodeToByteArray()),
        )
    }

    @Test
    fun testRejectsAChallengeOfTheWrongSize() {
        assertThrows<WireException> { VNCAuth.response(byteArrayOf(0, 1, 2), ByteArray(0)) }
    }

    @Test
    fun testReversesBits() {
        assertEquals(0b1000_0000.toByte(), VNCAuth.reverseBits(0b0000_0001.toByte()))
        assertEquals(0b0101_0011.toByte(), VNCAuth.reverseBits(0b1100_1010.toByte()))
    }
}
