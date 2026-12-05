package cl.mont.thinlic.transport

import java.util.UUID

/**
 * A saved ThinLinc server.
 *
 * Deliberately holds no password. The secret lives in the Android Keystore,
 * keyed by this profile's [id], so a profile can be serialised or logged
 * without carrying a credential along with it.
 */
data class ServerProfile(
    val id: String = UUID.randomUUID().toString(),
    /** What the user calls this server. Empty falls back to the host. */
    val name: String = "",
    val host: String = "",
    /**
     * SSH port. ThinLinc deployments often publish several servers through one
     * firewall on different ports (the official client's `HOST_ALIASES`).
     */
    val port: Int = DEFAULT_PORT,
    val username: String = "",
    /**
     * The server's SSH host key in OpenSSH text form, or empty.
     *
     * Empty is allowed: on first connection the app shows the fingerprint the
     * server presented and stores the key only once the user confirms it.
     */
    val hostKey: String = "",
    /** JPEG quality for Tight, 0 (worst) to 9 (best). The official client uses 8. */
    val jpegQuality: Int = DEFAULT_JPEG_QUALITY,
) {
    val title: String get() = name.trim().ifEmpty { host }

    /** `user@host`, plus `:port` only when it is not 22. */
    val subtitle: String
        get() {
            val location = if (port == DEFAULT_PORT) host else "$host:$port"
            return if (username.isEmpty()) location else "$username@$location"
        }

    val hasHostKey: Boolean get() = hostKey.isNotBlank()

    val hostKeyFingerprint: String?
        get() = if (!hasHostKey) null else runCatching { HostKeyRecord.parse("", hostKey).fingerprint }.getOrNull()

    enum class Problem(val message: String) {
        EmptyHost("Enter the server's address."),
        InvalidPort("The port must be between 1 and 65535."),
        EmptyUsername("Enter the username to log in as."),
        BadHostKey("The host key could not be read."),
        InvalidJpegQuality("JPEG quality must be between 0 and 9."),
    }

    /**
     * Every problem, in form order. All of them rather than the first: a form
     * that reports one mistake at a time makes the user submit repeatedly.
     */
    fun problems(): List<Problem> = buildList {
        if (host.isBlank()) add(Problem.EmptyHost)
        if (port !in 1..65535) add(Problem.InvalidPort)
        if (username.isBlank()) add(Problem.EmptyUsername)
        if (hasHostKey && runCatching { HostKeyRecord.parse("", hostKey) }.isFailure) add(Problem.BadHostKey)
        if (jpegQuality !in 0..9) add(Problem.InvalidJpegQuality)
    }

    val isValid: Boolean get() = problems().isEmpty()

    /** The transport configuration; refuses a half-filled profile. */
    fun tunnelConfig(password: String): SshTunnelConfig {
        problems().firstOrNull()?.let { throw IllegalStateException(it.message) }
        val store = if (hasHostKey) KnownHostsStore().trusting(host.trim(), port, hostKey) else KnownHostsStore()
        return SshTunnelConfig(
            host = host.trim(),
            port = port,
            username = username.trim(),
            credentials = SshCredentials.Password(password),
            knownHosts = store,
        )
    }

    companion object {
        const val DEFAULT_PORT = 22
        const val DEFAULT_JPEG_QUALITY = 8
    }
}
