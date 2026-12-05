package cl.mont.thinlic.transport

import cl.mont.thinlic.protocol.rfb.RFBHandshake
import cl.mont.thinlic.protocol.rfb.ServerInit
import cl.mont.thinlic.protocol.rfb.VNCAuth
import java.io.Closeable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * An RFB connection to a session's VNC server, handshake done. Rides a
 * `direct-tcpip` forward through the same SSH tunnel that negotiated the
 * session.
 */
class RfbConnection private constructor(
    private val forward: ForwardedStream,
    /** For the message loop: no read deadline, an idle desktop is silent. */
    val stream: ChannelByteStream,
    val serverInit: ServerInit,
) : Closeable {
    val isOpen: Boolean get() = forward.isOpen

    override fun close() = forward.close()

    companion object {
        /**
         * Opens the forward and runs the handshake. Every handshake read has a
         * deadline: a VNC server that accepts and then says nothing would
         * otherwise hang the connection screen.
         */
        suspend fun open(
            tunnel: SshTunnel,
            info: VsmConnectInfo,
            shared: Boolean = true,
            handshakeTimeout: Duration = 15.seconds,
        ): RfbConnection {
            val password = VNCAuth.sessionPassword(info.vncPasswordField)
            val forward = tunnel.openForward(info.agentHost, info.vncPort)
            try {
                val stream = ChannelByteStream(forward.input, forward.output)
                val serverInit = RFBHandshake.perform(stream.withTimeout(handshakeTimeout), password, shared)
                return RfbConnection(forward, stream, serverInit)
            } catch (e: Throwable) {
                forward.close()
                throw e
            }
        }
    }
}
