package cl.mont.thinlic.transport

import java.io.InputStream

/**
 * The greeting `thinlinc-login` sends before anything else.
 *
 * The official client runs `thinlinc-login master` over SSH and the helper
 * answers with two lines before the channel becomes an XML-RPC transport:
 *
 * ```
 * THINLINC-LOGIN: HELLO 4.18.0
 * THINLINC-LOGIN: CONNECTED MASTER
 * ```
 */
data class ThinLincGreeting(
    /** The protocol version the helper announces, e.g. `4.18.0`. */
    val version: String,
    /** What it connected to, e.g. `MASTER`. */
    val target: String,
)

sealed class ThinLincLoginException(message: String) : Exception(message) {
    class Refused(val line: String) : ThinLincLoginException("The server's login helper refused: $line")
    class ClosedDuringGreeting : ThinLincLoginException("The login helper closed before it was ready.")
    class GreetingTimedOut :
        ThinLincLoginException("The login helper never greeted. Does this server run ThinLinc?")
}

/**
 * Reads the `thinlinc-login` greeting out of a command's stderr.
 *
 * The greeting arrives on stderr while XML-RPC flows over stdout. Reading the
 * wrong stream costs a silent hang: the bytes are simply never seen.
 */
object ThinLincGreetingReader {
    private const val PREFIX = "THINLINC-LOGIN:"

    /**
     * Blocks until the helper says `CONNECTED`, refuses, or closes. The caller
     * supplies the deadline (it runs this under `withTimeout`).
     */
    fun read(stderr: InputStream): ThinLincGreeting {
        var version = ""
        val line = StringBuilder()
        while (true) {
            val b = stderr.read()
            if (b < 0) throw ThinLincLoginException.ClosedDuringGreeting()
            if (b != '\n'.code) {
                line.append(b.toChar())
                continue
            }
            val text = line.toString().trim()
            line.setLength(0)
            parseLine(text)?.let { (keyword, argument, body) ->
                when (keyword) {
                    "HELLO" -> version = argument
                    "CONNECTED" -> return ThinLincGreeting(version, argument)
                    // The helper says why when it will not proceed, and that
                    // reason is the most useful thing to show a user.
                    else -> throw ThinLincLoginException.Refused(body)
                }
            }
        }
    }

    /**
     * `(keyword, argument, body)` for a helper line, or null for anything
     * else: the helper shares stderr with other chatter, so an unrecognised
     * line is noise, not a failure.
     */
    internal fun parseLine(text: String): Triple<String, String, String>? {
        if (!text.startsWith(PREFIX)) return null
        val body = text.removePrefix(PREFIX).trim()
        if (body.isEmpty()) return null
        val parts = body.split(' ', limit = 2)
        return Triple(parts[0], parts.getOrElse(1) { "" }, body)
    }
}
