// Configuration comes from the environment, never from arguments, so that a
// password does not land in shell history:
//
//   THINLIC_HOST            server address
//   THINLIC_USER            SSH user
//   THINLIC_PASSWORD_FILE   file holding the password (mode 600)
//   THINLIC_KNOWN_HOSTS     known_hosts file with the server's key
//                           (default: ~/.thinlinc/known_hosts, the official client's)
//
// Usage:
//   probe exec '<command>'         run a command, print stdout and stderr
//   probe sessions                 list the user's sessions (read-only)
//   probe frame <out.png> [secs]   TAKES the session (kicks whoever is attached)
//                                  and saves the desktop
package cl.mont.thinlic.probe

import cl.mont.thinlic.transport.HostKeyRecord
import cl.mont.thinlic.transport.KnownHostsStore
import cl.mont.thinlic.transport.SshCredentials
import cl.mont.thinlic.transport.SshTunnel
import cl.mont.thinlic.transport.SshTunnelConfig
import cl.mont.thinlic.transport.VsmClient
import cl.mont.thinlic.transport.sessions
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.system.exitProcess

fun env(name: String): String = System.getenv(name)?.takeIf { it.isNotEmpty() } ?: fail("set $name")

fun fail(message: String): Nothing {
    System.err.println("error: $message")
    exitProcess(1)
}

/** Every key the known_hosts file holds for the host; sshj is steered to the first. */
fun knownHosts(host: String): KnownHostsStore {
    val path = System.getenv("THINLIC_KNOWN_HOSTS") ?: (System.getProperty("user.home") + "/.thinlinc/known_hosts")
    val line = File(path).readLines()
        .map { it.trim().split(Regex("\\s+")) }
        .firstOrNull { it.size >= 3 && it[0].split(',').contains(host) && it[1] == "ssh-ed25519" }
        ?: fail("no ssh-ed25519 key for $host in $path")
    return KnownHostsStore().trusting(host, 22, "${line[1]} ${line[2]}")
}

suspend fun connect(): SshTunnel {
    val host = env("THINLIC_HOST")
    val tunnel = SshTunnel(
        SshTunnelConfig(
            host = host,
            username = env("THINLIC_USER"),
            credentials = SshCredentials.Password(File(env("THINLIC_PASSWORD_FILE")).readText().trimEnd('\n')),
            knownHosts = knownHosts(host),
        ),
    )
    tunnel.connect()
    return tunnel
}

fun main(args: Array<String>) = runBlocking {
    ensureBouncyCastle()
    when (args.firstOrNull()) {
        "exec" -> {
            val tunnel = connect()
            val cmd = tunnel.execute(args.getOrNull(1) ?: fail("exec needs a command"))
            cmd.stdin.close()
            print(cmd.stdout.readBytes().decodeToString())
            System.err.print(cmd.stderr.readBytes().decodeToString())
            cmd.close(); tunnel.close()
        }
        "sessions" -> {
            val tunnel = connect()
            val (client, greeting) = VsmClient.connect(tunnel)
            println("greeting: ${greeting.version} ${greeting.target}")
            client.sessions(env("THINLIC_USER")).forEach { println(it.summary) }
            client.close(); tunnel.close()
        }
        "frame" -> runFrame(args.getOrNull(1) ?: fail("frame needs an output file"), args.getOrNull(2)?.toIntOrNull() ?: 3)
        else -> fail("usage: probe exec <cmd> | sessions | frame <out.png> [seconds]")
    }
}

fun ensureBouncyCastle() {
    java.security.Security.addProvider(org.bouncycastle.jce.provider.BouncyCastleProvider())
}

@Suppress("unused")
private fun describe(record: HostKeyRecord) = "${record.keyType} ${record.fingerprint}"
