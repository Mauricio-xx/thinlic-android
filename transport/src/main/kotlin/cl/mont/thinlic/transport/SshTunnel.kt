package cl.mont.thinlic.transport

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.connection.channel.direct.DirectConnection
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.transport.TransportException
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.UserAuthException
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.security.PublicKey
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * How to authenticate to the ThinLinc server's SSH service.
 *
 * The official client's `AUTHENTICATION_METHOD` offers password, publickey and
 * smartcard. Smartcard needs PKCS#11 and is out of scope.
 */
sealed interface SshCredentials {
    data class Password(val password: String) : SshCredentials {
        override fun toString() = "Password(***)"
    }

    /** An OpenSSH-format private key, as the text of an `id_ed25519` file. */
    data class PrivateKey(val openSshText: String, val passphrase: String? = null) : SshCredentials {
        override fun toString() = "PrivateKey(***)"
    }
}

data class SshTunnelConfig(
    val host: String,
    val port: Int = 22,
    val username: String,
    val credentials: SshCredentials,
    /** The host keys this client will accept. Empty refuses every server. */
    val knownHosts: KnownHostsStore,
    /** Deadline for TCP connect, key exchange and authentication together. */
    val connectTimeout: Duration = 20.seconds,
)

sealed class SshTunnelException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /**
     * The server's host key is not the one on file, or none is on file. Carries
     * the verdict so the caller can tell the two apart: unknown is a question
     * for the user, mismatch is a warning.
     */
    class HostKeyRejected(val verdict: HostKeyVerdict) :
        SshTunnelException(
            when (verdict) {
                is HostKeyVerdict.Unknown -> "This server's host key is not known yet."
                is HostKeyVerdict.Mismatch -> "The server's host key changed. Refusing to connect."
                HostKeyVerdict.Trusted -> "Host key trusted."
            },
        )

    class AuthenticationFailed(cause: Throwable?) :
        SshTunnelException("The server refused the username or password.", cause)

    class NotConnected : SshTunnelException("The SSH connection is not open.")

    class TimedOut(step: String) : SshTunnelException("No answer from the server while $step.")
}

/** A remote command's three pipes. Closing it closes the SSH channel. */
class RemoteCommand internal constructor(
    private val session: Session,
    private val command: Session.Command,
) : Closeable {
    val stdin: OutputStream get() = command.outputStream
    val stdout: InputStream get() = command.inputStream

    /** Kept apart from stdout on purpose: `thinlinc-login` greets on stderr. */
    val stderr: InputStream get() = command.errorStream

    val isOpen: Boolean get() = command.isOpen

    override fun close() {
        runCatching { command.close() }
        runCatching { session.close() }
    }
}

/** A forwarded TCP connection (`direct-tcpip`) through the tunnel. */
class ForwardedStream internal constructor(private val connection: DirectConnection) : Closeable {
    val input: InputStream get() = connection.inputStream
    val output: OutputStream get() = connection.outputStream
    val isOpen: Boolean get() = connection.isOpen

    override fun close() {
        runCatching { connection.close() }
    }
}

/**
 * An SSH connection that can run commands and open forwarded TCP channels.
 *
 * This is the transport ThinLinc rides on: the official client runs a bundled
 * OpenSSH, negotiates the session by running `thinlinc-login master` over it,
 * and forwards the session's VNC port through it. See docs/PROTOCOL.md.
 *
 * Every step that waits on the network has a deadline. Nothing between SSH,
 * the channel and the protocol above reports a stall on its own; the iOS
 * client earned that rule with three separate hangs.
 */
class SshTunnel(private val config: SshTunnelConfig) : Closeable {
    private var client: SSHClient? = null

    val isConnected: Boolean get() = client?.let { it.isConnected && it.isAuthenticated } ?: false

    /**
     * The key the server presented, once the key exchange has seen it. Set
     * even when verification refused it, so the caller can show it.
     */
    @Volatile
    var presentedHostKey: HostKeyRecord? = null
        private set

    /** Connects, verifies the host key and authenticates. */
    suspend fun connect() {
        val verifier = StoreVerifier(config.knownHosts)
        val ssh = SSHClient(sshConfig())
        ssh.addHostKeyVerifier(verifier)
        ssh.connectTimeout = config.connectTimeout.inWholeMilliseconds.toInt()
        // Per-request deadline for sshj's own waits (key exchange, auth,
        // channel open, exec reply). Not a socket read timeout: an idle
        // desktop legitimately sends nothing for minutes.
        ssh.transport.timeoutMs = config.connectTimeout.inWholeMilliseconds.toInt()
        try {
            withTimeout(config.connectTimeout) {
                runInterruptible(Dispatchers.IO) {
                    ssh.connect(config.host, config.port)
                    // Nagle holds back small writes waiting for more; every
                    // keystroke and pointer move here is a small write whose
                    // latency the user feels.
                    ssh.socket?.tcpNoDelay = true
                    when (val c = config.credentials) {
                        is SshCredentials.Password -> ssh.authPassword(config.username, c.password)
                        is SshCredentials.PrivateKey -> {
                            val provider = if (c.passphrase != null) {
                                ssh.loadKeys(c.openSshText, null, net.schmizz.sshj.userauth.password.PasswordUtils.createOneOff(c.passphrase.toCharArray()))
                            } else {
                                ssh.loadKeys(c.openSshText, null, null)
                            }
                            ssh.authPublickey(config.username, provider)
                        }
                    }
                }
            }
            // A dead link (a phone moving between networks) otherwise goes
            // unnoticed until the next write.
            ssh.connection.keepAlive.keepAliveInterval = 15
        } catch (e: Throwable) {
            runCatching { ssh.disconnect() }
            presentedHostKey = verifier.presented
            verifier.rejection?.let { throw SshTunnelException.HostKeyRejected(it) }
            throw when (e) {
                is kotlinx.coroutines.TimeoutCancellationException -> SshTunnelException.TimedOut("connecting")
                is UserAuthException -> SshTunnelException.AuthenticationFailed(e)
                is TransportException -> e
                else -> e
            }
        }
        presentedHostKey = verifier.presented
        client = ssh
    }

    /**
     * Runs a command on the server and hands back its pipes.
     *
     * This is how ThinLinc reaches its session manager: `vsmserver` trusts the
     * `thinlinc-login` helper and refuses anything that dials its socket
     * directly, answering `Go away!` (docs/PROTOCOL.md).
     */
    suspend fun execute(command: String, timeout: Duration = 15.seconds): RemoteCommand {
        val ssh = requireClient()
        return withTimeoutNamed("starting '$command'", timeout) {
            val session = ssh.startSession()
            try {
                RemoteCommand(session, session.exec(command))
            } catch (e: Throwable) {
                runCatching { session.close() }
                throw e
            }
        }
    }

    /**
     * Opens a forwarded TCP connection: SSH's `direct-tcpip`, where the server
     * dials `host:port` on our behalf. Used for the session's VNC port.
     */
    suspend fun openForward(host: String, port: Int, timeout: Duration = 15.seconds): ForwardedStream {
        val ssh = requireClient()
        return withTimeoutNamed("opening a tunnel to $host:$port", timeout) {
            ForwardedStream(ssh.newDirectConnection(host, port))
        }
    }

    override fun close() {
        client?.let { runCatching { it.disconnect() } }
        client = null
    }

    private fun requireClient(): SSHClient =
        client?.takeIf { it.isConnected } ?: throw SshTunnelException.NotConnected()

    private suspend fun <T> withTimeoutNamed(step: String, timeout: Duration, block: () -> T): T =
        try {
            withTimeout(timeout) { runInterruptible(Dispatchers.IO) { block() } }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            throw SshTunnelException.TimedOut(step)
        }

    private fun sshConfig() = DefaultConfig()

    /** Bridges [KnownHostsStore] into sshj, remembering why a key was refused. */
    private inner class StoreVerifier(private val store: KnownHostsStore) : HostKeyVerifier {
        @Volatile var presented: HostKeyRecord? = null
        @Volatile var rejection: HostKeyVerdict? = null

        override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
            val blob = Buffer.PlainBuffer().putPublicKey(key).compactData
            // Judge against the configured host, not whatever sshj resolved,
            // so the identity matches the one the record was stored under.
            val verdict = store.verdict(config.host, config.port, blob)
            presented = runCatching {
                HostKeyRecord.fromBlob(KnownHostsStore.identity(config.host, config.port), blob)
            }.getOrNull()
            return if (verdict == HostKeyVerdict.Trusted) {
                true
            } else {
                rejection = verdict
                false
            }
        }

        /**
         * Steers key exchange towards the key type on file. Without this the
         * server may present, say, its ECDSA key while the user stored the
         * ed25519 one, and an honest server would look like a changed key.
         */
        override fun findExistingAlgorithms(hostname: String, port: Int): List<String> {
            val stored = store.record(config.host, config.port) ?: return emptyList()
            return when (stored.keyType) {
                KeyType.RSA.toString() -> listOf("rsa-sha2-512", "rsa-sha2-256", "ssh-rsa")
                else -> listOf(stored.keyType)
            }
        }
    }
}
