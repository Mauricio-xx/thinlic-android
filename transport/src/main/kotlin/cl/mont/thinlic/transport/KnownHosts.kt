package cl.mont.thinlic.transport

import java.security.MessageDigest
import java.util.Base64

/** What a stored record says about the host key a server just presented. */
sealed interface HostKeyVerdict {
    /** The key matches the stored one. Connect without asking. */
    data object Trusted : HostKeyVerdict

    /**
     * Nothing is stored for this host.
     *
     * Unlike the iOS client, whose SSH library could not serialise a presented
     * key, sshj hands over the key itself, so this carries it. That lets the
     * app show the fingerprint and ask the user to confirm it — never accept
     * it silently — and then store exactly the key that was shown.
     */
    data class Unknown(val presented: HostKeyRecord) : HostKeyVerdict

    /**
     * A key is stored for this host and the server presented a different one.
     * Either the server was rebuilt, or something is between client and
     * server. Never resolve this by quietly replacing the record.
     */
    data class Mismatch(val storedFingerprint: String, val presented: HostKeyRecord?) : HostKeyVerdict
}

class KnownHostsException(message: String, val lineNumber: Int? = null) : Exception(message) {
    /** The reason without the line prefix, for comparing in tests and UI. */
    val reason: String get() = message ?: ""
}

/**
 * One trusted host key, held as the OpenSSH text form `<type> <base64>`.
 *
 * Text because it is the format every other tool uses, so a key can be pasted
 * straight out of a `known_hosts` file, a `.pub` file, or an administrator's
 * email.
 */
class HostKeyRecord private constructor(
    /** Host and port as `host:port`; the port belongs to the identity. */
    val host: String,
    /** The key blob in SSH wire format. */
    val keyBlob: ByteArray,
    /** The algorithm name read out of the blob, e.g. `ssh-ed25519`. */
    val keyType: String,
) {
    /** `<type> <base64>`, comment dropped. */
    val openSshKey: String get() = "$keyType ${Base64.getEncoder().encodeToString(keyBlob)}"

    /** `SHA256:` plus unpadded base64: byte-for-byte what `ssh-keygen -l` prints. */
    val fingerprint: String get() = fingerprint(keyBlob)

    fun sameKeyAs(blob: ByteArray): Boolean = keyBlob.contentEquals(blob)

    override fun equals(other: Any?): Boolean =
        other is HostKeyRecord && other.host == host && other.keyBlob.contentEquals(keyBlob)

    override fun hashCode(): Int = host.hashCode() * 31 + keyBlob.contentHashCode()

    override fun toString(): String = "HostKeyRecord($host $keyType $fingerprint)"

    companion object {
        /**
         * Accepts whatever shape the user pasted and reduces it to the key.
         *
         * ```
         * AAAAC3NzaC1lZDI1NTE5AAAA...                     just the key body
         * ssh-ed25519 AAAAC3Nza...                        a .pub file
         * ssh-ed25519 AAAAC3Nza... user@host              with its comment
         * 10.0.0.1 ssh-ed25519 AAAAC3Nza...               ssh-keyscan output
         * [host]:2222 ssh-ed25519 AAAAC3Nza...            known_hosts, non-default port
         * # 10.0.0.1:22 SSH-2.0-OpenSSH_9.6p1             banner lines, skipped
         * ```
         *
         * The type is never taken on trust from the text: an SSH public key
         * begins with its own algorithm name, so the name is read out of the
         * key itself. A line whose label disagrees with its key cannot slip
         * through, and a bare body paste works.
         */
        fun parse(host: String, text: String): HostKeyRecord {
            var sawBase64 = false
            for (rawLine in text.lines()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                for (token in line.split(' ', '\t').filter { it.isNotEmpty() }) {
                    val blob = decodeBase64(token) ?: continue
                    sawBase64 = true
                    val algorithm = algorithmName(blob) ?: continue
                    return HostKeyRecord(host, blob, algorithm)
                }
            }
            if (sawBase64) throw KnownHostsException("that is valid base64 but not an SSH public key")
            throw KnownHostsException("no SSH public key found in that text")
        }

        /** A record for a key presented by a server, already in wire format. */
        fun fromBlob(host: String, blob: ByteArray): HostKeyRecord {
            val algorithm = algorithmName(blob)
                ?: throw KnownHostsException("the server presented a key with no algorithm name")
            return HostKeyRecord(host, blob.copyOf(), algorithm)
        }

        fun fingerprint(blob: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(blob)
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
        }

        /** Base64 that tolerates missing padding, which trimmed pastes often lose. */
        private fun decodeBase64(token: String): ByteArray? {
            // Shorter than this cannot hold a length prefix and an algorithm
            // name; skipping them keeps a hostname from being read as a key.
            if (token.length < 16) return null
            val padded = token + "=".repeat((4 - token.length % 4) % 4)
            return try {
                Base64.getDecoder().decode(padded)
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        /** The algorithm name an SSH public key carries in its first field. */
        private fun algorithmName(blob: ByteArray): String? {
            if (blob.size < 4) return null
            val length = ((blob[0].toInt() and 0xFF) shl 24) or ((blob[1].toInt() and 0xFF) shl 16) or
                ((blob[2].toInt() and 0xFF) shl 8) or (blob[3].toInt() and 0xFF)
            if (length <= 0 || length > 64 || blob.size < 4 + length) return null
            val name = String(blob, 4, length, Charsets.ISO_8859_1)
            // Guard against a blob that happens to start with plausible bytes.
            val known = name.startsWith("ssh-") || name.startsWith("ecdsa-sha2-") ||
                name.startsWith("sk-ssh-") || name.startsWith("sk-ecdsa-") || name.startsWith("rsa-sha2-")
            return if (known) name else null
        }
    }
}

/**
 * The trusted host keys: this client's `known_hosts`.
 *
 * The official ThinLinc client keeps the same thing in
 * `/opt/thinlinc/etc/ssh_known_hosts`. The format here is the same, so entries
 * can be moved between them. Immutable: mutations return a new store.
 */
data class KnownHostsStore(private val records: Map<String, HostKeyRecord> = emptyMap()) {

    /** Every record, ordered by host so output is deterministic. */
    val allRecords: List<HostKeyRecord> get() = records.values.sortedBy { it.host }

    val isEmpty: Boolean get() = records.isEmpty()

    fun record(host: String, port: Int): HostKeyRecord? = records[identity(host, port)]

    /**
     * Judges the key a server presented against what is stored.
     *
     * Comparison is on the key blob, not on text or a fingerprint: the same key
     * can be written with different whitespace or comments, and a fingerprint
     * is a hash meant for people to read.
     */
    fun verdict(host: String, port: Int, presentedBlob: ByteArray): HostKeyVerdict {
        val id = identity(host, port)
        // A presented key we cannot even name is still compared, and refused.
        val presented = runCatching { HostKeyRecord.fromBlob(id, presentedBlob) }.getOrNull()
        val stored = records[id]
            ?: return if (presented != null) HostKeyVerdict.Unknown(presented)
            else HostKeyVerdict.Mismatch(storedFingerprint = "", presented = null)
        return if (stored.sameKeyAs(presentedBlob)) HostKeyVerdict.Trusted
        else HostKeyVerdict.Mismatch(stored.fingerprint, presented)
    }

    /**
     * Stores a key as trusted, replacing any record for that host.
     *
     * Call this when importing a key the user supplied or confirmed. Calling it
     * to clear a [HostKeyVerdict.Mismatch] throws away the protection the store
     * exists to give.
     */
    fun trusting(host: String, port: Int, openSshKey: String): KnownHostsStore {
        val id = identity(host, port)
        return KnownHostsStore(records + (id to HostKeyRecord.parse(id, openSshKey)))
    }

    fun forgetting(host: String, port: Int): KnownHostsStore =
        KnownHostsStore(records - identity(host, port))

    /** One line per host: `<host:port> <type> <base64>`. */
    fun serialized(): String = allRecords.joinToString("\n") { "${it.host} ${it.openSshKey}" }

    companion object {
        /** Lowercased because DNS is case-insensitive. */
        fun identity(host: String, port: Int): String = "${host.lowercase()}:$port"

        /**
         * Reads the format [serialized] writes. Blank lines and `#` comments
         * are skipped. A malformed line throws rather than being skipped:
         * dropping an entry silently would turn a mismatch into an unknown,
         * downgrading a warning into a question.
         */
        fun parse(text: String): KnownHostsStore {
            val records = mutableMapOf<String, HostKeyRecord>()
            text.split("\n").forEachIndexed { index, rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
                val fields = line.split(' ').filter { it.isNotEmpty() }
                if (fields.size < 2) {
                    throw KnownHostsException(
                        "expected '<host:port> <type> <base64>', found ${fields.size} fields", index + 1,
                    )
                }
                val host = fields[0]
                try {
                    records[host] = HostKeyRecord.parse(host, fields.drop(1).joinToString(" "))
                } catch (e: KnownHostsException) {
                    throw KnownHostsException(e.reason, index + 1)
                }
            }
            return KnownHostsStore(records)
        }
    }
}
