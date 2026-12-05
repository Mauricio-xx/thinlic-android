package cl.mont.thinlic.transport

import cl.mont.thinlic.protocol.xmlrpc.HTTPResponse
import cl.mont.thinlic.protocol.xmlrpc.XMLRPCRequest
import cl.mont.thinlic.protocol.xmlrpc.XMLRPCResponse
import cl.mont.thinlic.protocol.xmlrpc.XMLRPCValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.io.Closeable
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

sealed class VsmException(message: String) : Exception(message) {
    class TimedOut : VsmException("The session manager did not answer in time.")
    class Closed : VsmException("The session manager closed the connection.")
    class HttpError(val status: Int, val body: String) : VsmException("HTTP $status: ${body.take(200)}")
}

/**
 * Talks XML-RPC to ThinLinc's session manager across the pipes of
 * `thinlinc-login master`, the way the official client does.
 *
 * The transport is plain HTTP inside the SSH channel: the endpoint is `/RPC2`
 * (not documented by Cendio; found against a live server).
 */
class VsmClient private constructor(private val command: RemoteCommand) : Closeable {

    /** Makes one call and returns the raw HTTP reply. */
    suspend fun send(request: XMLRPCRequest, timeout: Duration = 6.seconds): HTTPResponse = try {
        // A channel to a service that never answers would otherwise hang with
        // no error at any layer.
        withTimeout(timeout) {
            runInterruptible(Dispatchers.IO) {
                command.stdin.write(request.httpRequest(host = "localhost", path = PATH))
                command.stdin.flush()
                readResponse()
            }
        }
    } catch (_: TimeoutCancellationException) {
        throw VsmException.TimedOut()
    }

    /** Makes one call and returns its XML-RPC value. */
    suspend fun call(request: XMLRPCRequest, timeout: Duration = 6.seconds): XMLRPCValue {
        val http = send(request, timeout)
        if (http.statusCode != 200) throw VsmException.HttpError(http.statusCode, http.bodyText)
        return XMLRPCResponse.parse(http.bodyText).get()
    }

    private fun readResponse(): HTTPResponse {
        // A reply arrives in however many chunks the channel chooses.
        val accumulated = ByteArrayOutputStream()
        val chunk = ByteArray(16 * 1024)
        while (true) {
            when (val parsed = HTTPResponse.parse(accumulated.toByteArray())) {
                is HTTPResponse.ParseResult.Complete -> return parsed.response
                HTTPResponse.ParseResult.Incomplete -> {
                    val n = command.stdout.read(chunk)
                    if (n < 0) throw VsmException.Closed()
                    accumulated.write(chunk, 0, n)
                }
            }
        }
    }

    override fun close() = command.close()

    companion object {
        const val PATH = "/RPC2"

        /**
         * Runs `thinlinc-login <target>` over SSH, waits for its greeting on
         * stderr, and returns a client speaking XML-RPC over its stdout.
         * `vsmserver` refuses direct connections, so this is the only route.
         */
        suspend fun connect(
            tunnel: SshTunnel,
            target: String = "master",
            greetingTimeout: Duration = 15.seconds,
        ): Pair<VsmClient, ThinLincGreeting> {
            val command = tunnel.execute("thinlinc-login $target")
            val greeting = try {
                withTimeout(greetingTimeout) {
                    runInterruptible(Dispatchers.IO) { ThinLincGreetingReader.read(command.stderr) }
                }
            } catch (e: Throwable) {
                command.close()
                throw if (e is TimeoutCancellationException) ThinLincLoginException.GreetingTimedOut() else e
            }
            // Keep stderr drained: unread data would eventually fill the SSH
            // channel window and stall stdout with it.
            thread(isDaemon = true, name = "thinlinc-login stderr") {
                runCatching { command.stderr.copyTo(java.io.OutputStream.nullOutputStream()) }
            }
            return VsmClient(command) to greeting
        }
    }
}
