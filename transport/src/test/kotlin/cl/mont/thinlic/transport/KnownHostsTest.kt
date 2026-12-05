package cl.mont.thinlic.transport

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.Base64

/** Real ed25519 keys, with the fingerprints `ssh-keygen -l` prints for them. */
object TestKeys {
    const val KEY_A = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIPeCRS5AAcHMjbmDGZNtNO/5kiQ9Sc+CU7YXKAUBJPm+"
    const val FINGERPRINT_A = "SHA256:ckXADwzZKEiP9BJUD/rBG9F9MMLcvzf488G4Qd/OQhk"
    const val KEY_B = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIH7l6adIlXFUKXlprK1A1N1p6ffbpUMlBSo3w1fTuEEX"
    const val FINGERPRINT_B = "SHA256:ZaEe6gcQAj6DBMdZ8m70OYIuuWUjdg/zZfwia9Q0Y0Q"

    fun blob(openSsh: String): ByteArray = Base64.getDecoder().decode(openSsh.split(" ")[1])
}

/**
 * Every shape a host key arrives in. The first real use of the iOS app failed
 * on a key pasted straight from `ssh-keyscan`; each of these must simply work.
 */
class HostKeyParsingTest {
    private val body = TestKeys.KEY_B.split(" ")[1]
    private val canonical = "ssh-ed25519 $body"
    private fun parse(text: String) = HostKeyRecord.parse("h:22", text).openSshKey

    @Test fun bareKeyBody() = assertEquals(canonical, parse(body))
    @Test fun typeAndBody() = assertEquals(canonical, parse(canonical))
    @Test fun pubFileWithComment() = assertEquals(canonical, parse("$canonical mont@x1"))
    @Test fun sshKeyscanOutput() = assertEquals(canonical, parse("203.0.113.10 ssh-ed25519 $body"))

    @Test fun sshKeyscanOutputIncludingItsBannerComment() = assertEquals(
        canonical,
        parse("# 203.0.113.10:22 SSH-2.0-OpenSSH_9.6p1 Ubuntu-3ubuntu13.11\n203.0.113.10 ssh-ed25519 $body"),
    )

    @Test fun knownHostsLineWithBracketedPort() =
        assertEquals(canonical, parse("[tl1.example.com]:2222 ssh-ed25519 $body"))

    @Test fun surroundingWhitespaceAndBlankLines() = assertEquals(canonical, parse("\n\n   $canonical   \n\n"))
    @Test fun tabsSeparateFieldsToo() = assertEquals(canonical, parse("host\tssh-ed25519\t$body"))

    @Test fun missingBase64Padding() {
        val rsaish = byteArrayOf(0, 0, 0, 7) + "ssh-rsa".toByteArray() + ByteArray(40) { 1 }
        val padded = Base64.getEncoder().encodeToString(rsaish)
        assertEquals("ssh-rsa $padded", parse(padded.replace("=", "")))
    }

    @Test fun firstKeyWinsWhenSeveralArePasted() =
        assertEquals(canonical, parse("host ssh-ed25519 $body\nhost ssh-rsa $body"))

    @Test fun typeIsReadFromTheKeyNotTheText() = assertEquals(canonical, parse("host ssh-rsa $body"))

    @Test fun fingerprintAndType() {
        val record = HostKeyRecord.parse("h:22", body)
        assertTrue(record.fingerprint.startsWith("SHA256:"))
        assertEquals("ssh-ed25519", record.keyType)
    }

    @Test fun emptyInput() =
        assertEquals("no SSH public key found in that text", assertThrows<KnownHostsException> { parse("") }.reason)

    @Test fun textWithNoKeyInIt() = assertEquals(
        "no SSH public key found in that text",
        assertThrows<KnownHostsException> { parse("hello there") }.reason,
    )

    @Test fun onlyACommentLine() {
        assertThrows<KnownHostsException> { parse("# 203.0.113.10:22 SSH-2.0-OpenSSH_9.6p1") }
    }

    @Test fun base64ThatIsNotAnSshKey() = assertEquals(
        "that is valid base64 but not an SSH public key",
        assertThrows<KnownHostsException> { parse(Base64.getEncoder().encodeToString(ByteArray(64) { 0x41 })) }.reason,
    )

    @Test fun aPrivateKeyIsNotAccepted() {
        assertThrows<KnownHostsException> {
            parse(
                "-----BEGIN OPENSSH PRIVATE KEY-----\n" +
                    "b3BlbnNzaC1rZXktdjEAAAAABG5vbmUAAAAEbm9uZQAAAAAAAAABAAAAMwAAAAtzc2gtZW\n" +
                    "-----END OPENSSH PRIVATE KEY-----",
            )
        }
    }

    @Test fun aHostnameAloneIsNotMistakenForAKey() {
        assertThrows<KnownHostsException> { parse("verylongsubdomain.example.com") }
    }
}

class HostKeyRecordTest {
    @Test fun fingerprintMatchesSshKeygen() {
        assertEquals(TestKeys.FINGERPRINT_A, HostKeyRecord.parse("h:22", TestKeys.KEY_A).fingerprint)
        assertEquals(TestKeys.FINGERPRINT_B, HostKeyRecord.parse("h:22", TestKeys.KEY_B).fingerprint)
    }

    @Test fun emptyInputFingerprintVector() =
        assertEquals("SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU", HostKeyRecord.fingerprint(ByteArray(0)))

    @Test fun commentIsDropped() {
        val withComment = HostKeyRecord.parse("h:22", TestKeys.KEY_A + " mont@x1")
        assertEquals(HostKeyRecord.parse("h:22", TestKeys.KEY_A), withComment)
        assertFalse(withComment.openSshKey.contains("mont@x1"))
    }

    @Test fun rejectsKeyWithTooFewFields() {
        assertThrows<KnownHostsException> { HostKeyRecord.parse("h:22", "ssh-ed25519") }
    }

    @Test fun rejectsNonBase64Body() = assertEquals(
        "no SSH public key found in that text",
        assertThrows<KnownHostsException> { HostKeyRecord.parse("h:22", "ssh-ed25519 not!base64!") }.reason,
    )
}

class KnownHostsStoreTest {
    private val a = TestKeys.blob(TestKeys.KEY_A)
    private val b = TestKeys.blob(TestKeys.KEY_B)

    @Test fun unknownHostCarriesThePresentedKey() {
        val verdict = KnownHostsStore().verdict("tl1.example.com", 22, a)
        assertTrue(verdict is HostKeyVerdict.Unknown)
        assertEquals(TestKeys.FINGERPRINT_A, (verdict as HostKeyVerdict.Unknown).presented.fingerprint)
    }

    @Test fun trustedWhenTheKeyMatches() = assertEquals(
        HostKeyVerdict.Trusted,
        KnownHostsStore().trusting("tl1.example.com", 22, TestKeys.KEY_A).verdict("tl1.example.com", 22, a),
    )

    @Test fun mismatchWhenTheKeyChanged() {
        val verdict = KnownHostsStore().trusting("h", 22, TestKeys.KEY_A).verdict("h", 22, b)
        verdict as HostKeyVerdict.Mismatch
        assertEquals(TestKeys.FINGERPRINT_A, verdict.storedFingerprint)
        assertEquals(TestKeys.FINGERPRINT_B, verdict.presented?.fingerprint)
    }

    @Test fun commentDoesNotAffectTheVerdict() = assertEquals(
        HostKeyVerdict.Trusted,
        KnownHostsStore().trusting("h", 22, TestKeys.KEY_A + " admin@tl1").verdict("h", 22, a),
    )

    @Test fun hostnamesAreCaseInsensitive() = assertEquals(
        HostKeyVerdict.Trusted,
        KnownHostsStore().trusting("TL1.Example.COM", 22, TestKeys.KEY_A).verdict("tl1.example.com", 22, a),
    )

    @Test fun portIsPartOfTheIdentity() {
        val store = KnownHostsStore().trusting("fw.example.com", 801, TestKeys.KEY_A)
        assertEquals(HostKeyVerdict.Trusted, store.verdict("fw.example.com", 801, a))
        assertTrue(store.verdict("fw.example.com", 802, a) is HostKeyVerdict.Unknown)
    }

    @Test fun trustReplacesAnExistingRecord() {
        val store = KnownHostsStore().trusting("h", 22, TestKeys.KEY_A).trusting("h", 22, TestKeys.KEY_B)
        assertEquals(1, store.allRecords.size)
        assertEquals(HostKeyVerdict.Trusted, store.verdict("h", 22, b))
    }

    @Test fun forget() {
        val store = KnownHostsStore().trusting("h", 22, TestKeys.KEY_A).forgetting("h", 22)
        assertTrue(store.isEmpty)
    }

    @Test fun roundTripThroughText() {
        val store = KnownHostsStore().trusting("tl1.example.com", 22, TestKeys.KEY_A)
            .trusting("fw.example.com", 801, TestKeys.KEY_B)
        val restored = KnownHostsStore.parse(store.serialized())
        assertEquals(store, restored)
        assertEquals(HostKeyVerdict.Trusted, restored.verdict("tl1.example.com", 22, a))
    }

    @Test fun serializedFormatIsKnownHostsShaped() = assertEquals(
        "tl1.example.com:22 ${TestKeys.KEY_A}",
        KnownHostsStore().trusting("tl1.example.com", 22, TestKeys.KEY_A).serialized(),
    )

    @Test fun serializationIsDeterministic() = assertEquals(
        KnownHostsStore().trusting("b", 22, TestKeys.KEY_A).trusting("a", 22, TestKeys.KEY_B).serialized(),
        KnownHostsStore().trusting("a", 22, TestKeys.KEY_B).trusting("b", 22, TestKeys.KEY_A).serialized(),
    )

    @Test fun commentsAndBlankLinesAreSkipped() = assertEquals(
        1,
        KnownHostsStore.parse(
            "# Here the administrator can add system-wide known hosts\n# used by the ThinLinc client.\n" +
                "tl1.example.com:22 ${TestKeys.KEY_A}",
        ).allRecords.size,
    )

    @Test fun emptyTextGivesAnEmptyStore() = assertTrue(KnownHostsStore.parse("").isEmpty)

    @Test fun trailingCommentOnALineIsIgnored() =
        assertEquals(TestKeys.KEY_A, KnownHostsStore.parse("h:22 ${TestKeys.KEY_A} admin@tl1").allRecords.first().openSshKey)

    @Test fun malformedLineThrowsWithItsLineNumber() = assertEquals(
        2,
        assertThrows<KnownHostsException> { KnownHostsStore.parse("a:22 ${TestKeys.KEY_A}\nbroken") }.lineNumber,
    )

    @Test fun invalidBase64ThrowsAsALineError() {
        val e = assertThrows<KnownHostsException> { KnownHostsStore.parse("h:22 ssh-ed25519 not!base64!") }
        assertEquals(1, e.lineNumber)
        assertEquals("no SSH public key found in that text", e.reason)
    }
}
