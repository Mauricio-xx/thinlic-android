// DES, for VNC authentication and nothing else.
//
// VNC's security type 2 is DES challenge-response, and ThinLinc hands out the
// session's VNC password DES-obfuscated, so this client needs DES twice. This
// module takes no dependencies and stays self-contained, so it is written
// here: FIPS 46-3, straight from the tables, pinned by the openssl vectors in
// the tests.
//
// This is not a general-purpose cipher. DES is broken; it is here only because
// the protocol says so, and the connection it runs inside is already
// encrypted by SSH.
package cl.mont.thinlic.protocol.rfb

/**
 * Single-block DES in ECB mode.
 *
 * @param key 8 bytes. The low bit of each byte is parity and is ignored, as
 *   DES specifies.
 */
class DES(key: ByteArray) {
    private val subkeys: List<ULong>

    init {
        require(key.size == 8) { "DES key must be 8 bytes, got ${key.size}" }
        val k = permute(pack(key), pc1, inputBits = 64)
        var c = (k shr 28).toUInt() and 0x0FFF_FFFFu
        var d = k.toUInt() and 0x0FFF_FFFFu
        val keys = ArrayList<ULong>(16)
        for (shift in shifts) {
            c = ((c shl shift) or (c shr (28 - shift))) and 0x0FFF_FFFFu
            d = ((d shl shift) or (d shr (28 - shift))) and 0x0FFF_FFFFu
            val cd = (c.toULong() shl 28) or d.toULong()
            keys.add(permute(cd, pc2, inputBits = 56))
        }
        subkeys = keys
    }

    /** Encrypts one 8-byte block. */
    fun encrypt(block: ByteArray): ByteArray = crypt(block, subkeys)

    /** Decrypts one 8-byte block. */
    fun decrypt(block: ByteArray): ByteArray = crypt(block, subkeys.asReversed())

    private fun crypt(block: ByteArray, subkeys: List<ULong>): ByteArray {
        require(block.size == 8) { "DES block must be 8 bytes, got ${block.size}" }
        val ip = permute(pack(block), initialPermutation, inputBits = 64)
        var left = (ip shr 32).toUInt()
        var right = ip.toUInt()
        for (subkey in subkeys) {
            val next = left xor feistel(right, subkey)
            left = right
            right = next
        }
        // The halves are swapped once more after the last round.
        val preoutput = (right.toULong() shl 32) or left.toULong()
        return unpack(permute(preoutput, finalPermutation, inputBits = 64))
    }

    private companion object {
        fun feistel(half: UInt, subkey: ULong): UInt {
            val expanded = permute(half.toULong(), expansion, inputBits = 32) xor subkey
            var output = 0u
            for (box in 0 until 8) {
                val six = ((expanded shr (42 - 6 * box)) and 0x3Fu).toInt()
                // Outer bits pick the row, inner four the column.
                val row = ((six and 0x20) shr 4) or (six and 1)
                val column = (six shr 1) and 0xF
                output = (output shl 4) or sBoxes[box][row * 16 + column].toUInt()
            }
            return permute(output.toULong(), pBox, inputBits = 32).toUInt()
        }

        /**
         * Applies a DES permutation table. Tables number bits from 1 at the most
         * significant end, as FIPS 46-3 writes them.
         */
        fun permute(input: ULong, table: IntArray, inputBits: Int): ULong {
            var output = 0uL
            for (position in table) {
                output = (output shl 1) or ((input shr (inputBits - position)) and 1uL)
            }
            return output
        }

        fun pack(bytes: ByteArray): ULong =
            bytes.fold(0uL) { acc, b -> (acc shl 8) or (b.toULong() and 0xFFuL) }

        fun unpack(value: ULong): ByteArray =
            ByteArray(8) { (value shr (56 - 8 * it)).toByte() }

        // FIPS 46-3 tables

        val initialPermutation = intArrayOf(
            58, 50, 42, 34, 26, 18, 10, 2, 60, 52, 44, 36, 28, 20, 12, 4,
            62, 54, 46, 38, 30, 22, 14, 6, 64, 56, 48, 40, 32, 24, 16, 8,
            57, 49, 41, 33, 25, 17, 9, 1, 59, 51, 43, 35, 27, 19, 11, 3,
            61, 53, 45, 37, 29, 21, 13, 5, 63, 55, 47, 39, 31, 23, 15, 7,
        )

        val finalPermutation = intArrayOf(
            40, 8, 48, 16, 56, 24, 64, 32, 39, 7, 47, 15, 55, 23, 63, 31,
            38, 6, 46, 14, 54, 22, 62, 30, 37, 5, 45, 13, 53, 21, 61, 29,
            36, 4, 44, 12, 52, 20, 60, 28, 35, 3, 43, 11, 51, 19, 59, 27,
            34, 2, 42, 10, 50, 18, 58, 26, 33, 1, 41, 9, 49, 17, 57, 25,
        )

        val expansion = intArrayOf(
            32, 1, 2, 3, 4, 5, 4, 5, 6, 7, 8, 9,
            8, 9, 10, 11, 12, 13, 12, 13, 14, 15, 16, 17,
            16, 17, 18, 19, 20, 21, 20, 21, 22, 23, 24, 25,
            24, 25, 26, 27, 28, 29, 28, 29, 30, 31, 32, 1,
        )

        val pBox = intArrayOf(
            16, 7, 20, 21, 29, 12, 28, 17, 1, 15, 23, 26, 5, 18, 31, 10,
            2, 8, 24, 14, 32, 27, 3, 9, 19, 13, 30, 6, 22, 11, 4, 25,
        )

        val pc1 = intArrayOf(
            57, 49, 41, 33, 25, 17, 9, 1, 58, 50, 42, 34, 26, 18,
            10, 2, 59, 51, 43, 35, 27, 19, 11, 3, 60, 52, 44, 36,
            63, 55, 47, 39, 31, 23, 15, 7, 62, 54, 46, 38, 30, 22,
            14, 6, 61, 53, 45, 37, 29, 21, 13, 5, 28, 20, 12, 4,
        )

        val pc2 = intArrayOf(
            14, 17, 11, 24, 1, 5, 3, 28, 15, 6, 21, 10,
            23, 19, 12, 4, 26, 8, 16, 7, 27, 20, 13, 2,
            41, 52, 31, 37, 47, 55, 30, 40, 51, 45, 33, 48,
            44, 49, 39, 56, 34, 53, 46, 42, 50, 36, 29, 32,
        )

        val shifts = intArrayOf(
            1, 1, 2, 2, 2, 2, 2, 2, 1, 2, 2, 2, 2, 2, 2, 1,
        )

        val sBoxes = arrayOf(
            intArrayOf(
                14, 4, 13, 1, 2, 15, 11, 8, 3, 10, 6, 12, 5, 9, 0, 7,
                0, 15, 7, 4, 14, 2, 13, 1, 10, 6, 12, 11, 9, 5, 3, 8,
                4, 1, 14, 8, 13, 6, 2, 11, 15, 12, 9, 7, 3, 10, 5, 0,
                15, 12, 8, 2, 4, 9, 1, 7, 5, 11, 3, 14, 10, 0, 6, 13,
            ),
            intArrayOf(
                15, 1, 8, 14, 6, 11, 3, 4, 9, 7, 2, 13, 12, 0, 5, 10,
                3, 13, 4, 7, 15, 2, 8, 14, 12, 0, 1, 10, 6, 9, 11, 5,
                0, 14, 7, 11, 10, 4, 13, 1, 5, 8, 12, 6, 9, 3, 2, 15,
                13, 8, 10, 1, 3, 15, 4, 2, 11, 6, 7, 12, 0, 5, 14, 9,
            ),
            intArrayOf(
                10, 0, 9, 14, 6, 3, 15, 5, 1, 13, 12, 7, 11, 4, 2, 8,
                13, 7, 0, 9, 3, 4, 6, 10, 2, 8, 5, 14, 12, 11, 15, 1,
                13, 6, 4, 9, 8, 15, 3, 0, 11, 1, 2, 12, 5, 10, 14, 7,
                1, 10, 13, 0, 6, 9, 8, 7, 4, 15, 14, 3, 11, 5, 2, 12,
            ),
            intArrayOf(
                7, 13, 14, 3, 0, 6, 9, 10, 1, 2, 8, 5, 11, 12, 4, 15,
                13, 8, 11, 5, 6, 15, 0, 3, 4, 7, 2, 12, 1, 10, 14, 9,
                10, 6, 9, 0, 12, 11, 7, 13, 15, 1, 3, 14, 5, 2, 8, 4,
                3, 15, 0, 6, 10, 1, 13, 8, 9, 4, 5, 11, 12, 7, 2, 14,
            ),
            intArrayOf(
                2, 12, 4, 1, 7, 10, 11, 6, 8, 5, 3, 15, 13, 0, 14, 9,
                14, 11, 2, 12, 4, 7, 13, 1, 5, 0, 15, 10, 3, 9, 8, 6,
                4, 2, 1, 11, 10, 13, 7, 8, 15, 9, 12, 5, 6, 3, 0, 14,
                11, 8, 12, 7, 1, 14, 2, 13, 6, 15, 0, 9, 10, 4, 5, 3,
            ),
            intArrayOf(
                12, 1, 10, 15, 9, 2, 6, 8, 0, 13, 3, 4, 14, 7, 5, 11,
                10, 15, 4, 2, 7, 12, 9, 5, 6, 1, 13, 14, 0, 11, 3, 8,
                9, 14, 15, 5, 2, 8, 12, 3, 7, 0, 4, 10, 1, 13, 11, 6,
                4, 3, 2, 12, 9, 5, 15, 10, 11, 14, 1, 7, 6, 0, 8, 13,
            ),
            intArrayOf(
                4, 11, 2, 14, 15, 0, 8, 13, 3, 12, 9, 7, 5, 10, 6, 1,
                13, 0, 11, 7, 4, 9, 1, 10, 14, 3, 5, 12, 2, 15, 8, 6,
                1, 4, 11, 13, 12, 3, 7, 14, 10, 15, 6, 8, 0, 5, 9, 2,
                6, 11, 13, 8, 1, 4, 10, 7, 9, 5, 0, 15, 14, 2, 3, 12,
            ),
            intArrayOf(
                13, 2, 8, 4, 6, 15, 11, 1, 10, 9, 3, 14, 5, 0, 12, 7,
                1, 15, 13, 8, 10, 3, 7, 4, 12, 5, 6, 11, 0, 14, 9, 2,
                7, 11, 4, 1, 9, 12, 14, 2, 0, 6, 10, 13, 15, 3, 5, 8,
                2, 1, 14, 7, 4, 10, 8, 13, 15, 12, 9, 0, 3, 5, 6, 11,
            ),
        )
    }
}
