package cl.mont.thinlic.transport

import cl.mont.thinlic.protocol.rfb.RFBByteStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration

sealed class ByteStreamException(message: String) : IOException(message) {
    class Closed : ByteStreamException("The connection closed.")
    class TimedOut : ByteStreamException("The connection stopped sending data.")
}

/**
 * An SSH channel's blocking streams as an [RFBByteStream].
 *
 * RFB is length-prefixed, so almost every step is "exactly N bytes". Reads
 * block the calling thread, which must therefore be an IO thread; the message
 * loop runs on one. A read with no [timeout] can be unblocked by closing the
 * channel, which is how a session is torn down.
 *
 * Writes come from two places at once — the loop's update requests and the
 * user's input — so each message is written whole under a lock: interleaving
 * two messages' bytes would desynchronise the server.
 */
class ChannelByteStream(
    input: InputStream,
    private val output: OutputStream,
    /** Applied to every read. Null for none: an idle desktop sends nothing for minutes. */
    private val timeout: Duration? = null,
) : RFBByteStream {
    private val input = BufferedInputStream(input, 256 * 1024)
    private val writeLock = Any()

    /** Total bytes read, for measuring bandwidth. */
    val bytesRead = AtomicLong()

    override suspend fun read(count: Int): ByteArray =
        if (timeout == null) readExact(count) else readWithin(timeout, count)

    /**
     * A read with a deadline. The deadline interrupts the blocked thread, and
     * sshj reports that as an InterruptedIOException rather than a timeout, so
     * both are mapped to [ByteStreamException.TimedOut]. A timed-out stream is
     * left mid-message: callers must treat it as dead.
     */
    private suspend fun readWithin(limit: Duration, count: Int): ByteArray = try {
        withTimeout(limit) { runInterruptible(Dispatchers.IO) { readExact(count) } }
    } catch (_: TimeoutCancellationException) {
        throw ByteStreamException.TimedOut()
    } catch (_: InterruptedIOException) {
        throw ByteStreamException.TimedOut()
    }

    private fun readExact(count: Int): ByteArray {
        val bytes = input.readNBytes(count)
        if (bytes.size < count) throw ByteStreamException.Closed()
        bytesRead.addAndGet(count.toLong())
        return bytes
    }

    override suspend fun write(bytes: ByteArray) {
        synchronized(writeLock) {
            output.write(bytes)
            output.flush()
        }
    }

    /** The same stream with a different read deadline; shares buffer and counters. */
    fun withTimeout(timeout: Duration?): RFBByteStream = object : RFBByteStream {
        override suspend fun read(count: Int): ByteArray =
            if (timeout == null) readExact(count) else readWithin(timeout, count)

        override suspend fun write(bytes: ByteArray) = this@ChannelByteStream.write(bytes)
    }
}
