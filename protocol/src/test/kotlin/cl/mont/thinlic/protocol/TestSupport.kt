package cl.mont.thinlic.protocol

import cl.mont.thinlic.protocol.rfb.RFBByteStream
import cl.mont.thinlic.protocol.wire.WireException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/**
 * Runs a suspending block to completion on the calling thread, without
 * kotlinx-coroutines-test. Fails loudly if the block never resumes.
 */
fun <T> runSuspend(block: suspend () -> T): T {
    val done = CountDownLatch(1)
    var outcome: Result<T>? = null
    block.startCoroutine(
        Continuation(EmptyCoroutineContext) {
            outcome = it
            done.countDown()
        },
    )
    check(done.await(10, TimeUnit.SECONDS)) { "suspending block never completed" }
    return outcome!!.getOrThrow()
}

/** Bytes from unsigned values, so tests can write `0xFF` without `.toByte()`. */
fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

/** Bytes 0 through count - 1. */
fun sequence(count: Int): ByteArray = ByteArray(count) { it.toByte() }

/** Bytes from a hex string. */
fun hex(text: String): ByteArray = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

/** Serves scripted server bytes and records what the client writes. */
class ScriptedStream(incoming: ByteArray) : RFBByteStream {
    private var incoming: ByteArray = incoming
    var written: ByteArray = ByteArray(0)
        private set

    val remaining: Int get() = incoming.size

    override suspend fun read(count: Int): ByteArray {
        if (incoming.size < count) throw WireException.Malformed("script ran out")
        val head = incoming.copyOfRange(0, count)
        incoming = incoming.copyOfRange(count, incoming.size)
        return head
    }

    override suspend fun write(bytes: ByteArray) {
        written += bytes
    }

    fun clearWritten() {
        written = ByteArray(0)
    }
}
