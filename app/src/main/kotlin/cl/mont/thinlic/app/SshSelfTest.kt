package cl.mont.thinlic.app

import android.util.Log
import cl.mont.thinlic.transport.KnownHostsStore
import cl.mont.thinlic.transport.SshCredentials
import cl.mont.thinlic.transport.SshTunnel
import cl.mont.thinlic.transport.SshTunnelConfig

/**
 * Debug-only check that sshj works on Android, not just on the JVM: key
 * exchange, ed25519 host key and user key, exec with stderr apart.
 *
 * adb shell am start -n cl.mont.thinlic/.app.MainActivity --es selftest_host 10.0.2.2 ...
 */
object SshSelfTest {
    suspend fun run(host: String, port: Int, user: String, privateKey: String, hostKey: String): String {
        val tunnel = SshTunnel(
            SshTunnelConfig(
                host = host, port = port, username = user,
                credentials = SshCredentials.PrivateKey(privateKey),
                knownHosts = KnownHostsStore().trusting(host, port, hostKey),
            ),
        )
        return try {
            tunnel.connect()
            val cmd = tunnel.execute("echo out; echo err >&2")
            val out = cmd.stdout.readBytes().decodeToString().trim()
            val err = cmd.stderr.readBytes().decodeToString().trim()
            cmd.close()
            "SELFTEST OK out=$out err=$err"
        } catch (e: Throwable) {
            Log.e("SshSelfTest", "failed", e)
            "SELFTEST FAIL ${e::class.qualifiedName}: ${e.message}"
        } finally {
            tunnel.close()
        }
    }
}
