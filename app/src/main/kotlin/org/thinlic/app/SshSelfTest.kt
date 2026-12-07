package org.thinlic.app

import android.util.Log
import org.thinlic.transport.KnownHostsStore
import org.thinlic.transport.SshCredentials
import org.thinlic.transport.SshTunnel
import org.thinlic.transport.SshTunnelConfig

/**
 * Debug-only check that sshj works on Android, not just on the JVM: key
 * exchange, ed25519 host key and user key, exec with stderr apart.
 *
 * adb shell am start -n org.thinlic.android/org.thinlic.app.MainActivity --es selftest_host 10.0.2.2 ...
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
