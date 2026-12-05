package cl.mont.thinlic.transport

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * Runs the tunnel against a real sshd. Skipped unless one is up:
 *
 * ```
 * eval "$(scripts/test-sshd.sh)"
 * ./gradlew :transport:test
 * ```
 */
class SshTunnelIntegrationTest {
    private val host = System.getenv("THINLIC_SSH_HOST")
    private val port = System.getenv("THINLIC_SSH_PORT")?.toIntOrNull() ?: 0
    private val user = System.getenv("THINLIC_SSH_USER")
    private val authorizedKeys = System.getenv("THINLIC_SSH_AUTHORIZED_KEYS")
    private val hostKeyPub = System.getenv("THINLIC_SSH_HOSTKEY_PUB")

    @TempDir lateinit var dir: File
    private lateinit var privateKey: String

    @BeforeEach fun setUp() {
        assumeTrue(host != null && authorizedKeys != null, "no test sshd; run scripts/test-sshd.sh")
        val key = File(dir, "id")
        val gen = ProcessBuilder("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", key.path).start()
        assertEquals(0, gen.waitFor())
        File(authorizedKeys).writeText(File(dir, "id.pub").readText())
        privateKey = key.readText()
    }

    private fun config(store: KnownHostsStore) = SshTunnelConfig(
        host = host, port = port, username = user,
        credentials = SshCredentials.PrivateKey(privateKey), knownHosts = store,
    )

    private fun trusted() = KnownHostsStore().trusting(host, port, File(hostKeyPub).readText())

    @Test fun connectsWithATrustedKey() = runBlocking {
        val tunnel = SshTunnel(config(trusted()))
        tunnel.connect()
        assertTrue(tunnel.isConnected)
        tunnel.close()
    }

    @Test fun unknownHostIsRefusedButItsKeyIsReported() = runBlocking {
        val e = assertThrows<SshTunnelException.HostKeyRejected> {
            runBlocking { SshTunnel(config(KnownHostsStore())).connect() }
        }
        val verdict = e.verdict as HostKeyVerdict.Unknown
        val expected = HostKeyRecord.parse("x", File(hostKeyPub).readText()).fingerprint
        assertEquals(expected, verdict.presented.fingerprint)
    }

    @Test fun changedHostKeyIsRefused() = runBlocking {
        val store = KnownHostsStore().trusting(host, port, TestKeys.KEY_A)
        val e = assertThrows<SshTunnelException.HostKeyRejected> { runBlocking { SshTunnel(config(store)).connect() } }
        assertTrue(e.verdict is HostKeyVerdict.Mismatch)
    }

    @Test fun execKeepsStderrApartFromStdout() = runBlocking {
        val tunnel = SshTunnel(config(trusted()))
        tunnel.connect()
        // The thinlinc-login greeting arrives on stderr while XML-RPC uses
        // stdout; mixing the two up costs a silent hang.
        val cmd = tunnel.execute("echo out; echo err >&2; cat")
        cmd.stdin.write("echoed\n".toByteArray()); cmd.stdin.flush(); cmd.stdin.close()
        assertEquals("out\nechoed\n", cmd.stdout.readBytes().decodeToString())
        assertEquals("err\n", cmd.stderr.readBytes().decodeToString())
        cmd.close(); tunnel.close()
    }

    @Test fun forwardCarriesRealTcpTraffic() = runBlocking {
        ServerSocket(0).use { server ->
            thread(isDaemon = true) {
                server.accept().use { s -> s.getOutputStream().write(s.getInputStream().readNBytes(5).reversedArray()) }
            }
            val tunnel = SshTunnel(config(trusted()))
            tunnel.connect()
            val fwd = tunnel.openForward("127.0.0.1", server.localPort)
            fwd.output.write("hello".toByteArray()); fwd.output.flush()
            assertEquals("olleh", fwd.input.readNBytes(5).decodeToString())
            fwd.close(); tunnel.close()
        }
    }
}
