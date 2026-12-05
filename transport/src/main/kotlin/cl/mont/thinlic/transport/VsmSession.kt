package cl.mont.thinlic.transport

import cl.mont.thinlic.protocol.xmlrpc.XMLRPCRequest
import cl.mont.thinlic.protocol.xmlrpc.XMLRPCValue
import cl.mont.thinlic.protocol.xmlrpc.arrayValue
import cl.mont.thinlic.protocol.xmlrpc.doubleValue
import cl.mont.thinlic.protocol.xmlrpc.get
import cl.mont.thinlic.protocol.xmlrpc.intValue
import cl.mont.thinlic.protocol.xmlrpc.stringValue
import kotlin.time.Duration.Companion.seconds

sealed class VsmSessionException(message: String) : Exception(message) {
    class MissingField(val name: String) : VsmSessionException("The server described a session without '$name'.")
    class ServerError(val code: Int) : VsmSessionException("The server refused with error code $code.")
}

/**
 * A ThinLinc session as `get_user_sessions` describes it. Field names come
 * from a live 4.18 server; see docs/PROTOCOL.md.
 */
data class VsmSession(
    val display: Int,
    /** Where the session runs: `127.0.0.1` on a single machine, the agent on a farm. */
    val agentHost: String,
    val width: Int?,
    val height: Int?,
    val status: String?,
    /** `connected` or `disconnected`. */
    val connectionStatus: String?,
    val startedAt: Double?,
    val clientIp: String?,
    /**
     * The session exactly as the server described it. `reconnect_session`
     * takes it back untouched: the server finds the session from it.
     */
    val raw: XMLRPCValue,
) {
    val vncPort: Int get() = 5900 + display

    /**
     * Another client is attached right now. Taking this session throws it
     * off: ThinLinc's Xvnc replaces the attached viewer with each new one.
     * Ask before taking it.
     */
    val isConnectedElsewhere: Boolean get() = connectionStatus.equals("connected", ignoreCase = true)
    val isDisconnected: Boolean get() = connectionStatus.equals("disconnected", ignoreCase = true)

    val summary: String
        get() = buildList {
            add("display :$display")
            if (width != null && height != null) add("${width}x$height")
            connectionStatus?.let(::add)
        }.joinToString(", ")

    companion object {
        fun from(value: XMLRPCValue): VsmSession {
            val display = value["display"]?.intValue ?: throw VsmSessionException.MissingField("display")
            val agentHost = value["agenthost"]?.stringValue?.takeIf { it.isNotEmpty() }
                ?: throw VsmSessionException.MissingField("agenthost")
            return VsmSession(
                display = display,
                agentHost = agentHost,
                width = value["fbsize_x"]?.intValue,
                height = value["fbsize_y"]?.intValue,
                status = value["status"]?.stringValue,
                connectionStatus = value["connectionstatus"]?.stringValue,
                startedAt = value["sessionstart"]?.doubleValue,
                clientIp = value["client_ip"]?.stringValue,
                raw = value,
            )
        }
    }
}

/** The `{ errcode, result }` envelope of every vsmserver reply; 0 is success. */
internal fun XMLRPCValue.vsmResult(): XMLRPCValue {
    val code = this["errcode"]?.intValue ?: throw VsmSessionException.MissingField("errcode")
    if (code != 0) throw VsmSessionException.ServerError(code)
    return this["result"] ?: XMLRPCValue.Array(emptyList())
}

/** What `reconnect_session` hands back: how to reach the session's VNC server. */
data class VsmConnectInfo(
    val display: Int,
    val agentHost: String,
    /** From `serverports.vnc`, falling back to 5900 + display. */
    val vncPort: Int,
    /** Base64 of the obfuscated 8-byte VNC password. */
    val vncPasswordField: String,
    val width: Int?,
    val height: Int?,
) {
    override fun toString() = "VsmConnectInfo(display=$display, agentHost=$agentHost, vncPort=$vncPort)"

    companion object {
        fun from(value: XMLRPCValue): VsmConnectInfo {
            val display = value["display"]?.intValue ?: throw VsmSessionException.MissingField("display")
            val agentHost = value["agenthost"]?.stringValue?.takeIf { it.isNotEmpty() }
                ?: throw VsmSessionException.MissingField("agenthost")
            val password = value["vncpassword"]?.stringValue?.takeIf { it.isNotEmpty() }
                ?: throw VsmSessionException.MissingField("vncpassword")
            return VsmConnectInfo(
                display = display,
                agentHost = agentHost,
                vncPort = value["serverports"]?.get("vnc")?.intValue ?: (5900 + display),
                vncPasswordField = password,
                width = value["fbsize_x"]?.intValue,
                height = value["fbsize_y"]?.intValue,
            )
        }
    }
}

/**
 * The user's sessions. Entries without the fields needed to reach them are
 * skipped: one unusable entry should not hide the others.
 */
suspend fun VsmClient.sessions(username: String): List<VsmSession> {
    val reply = call(XMLRPCRequest("get_user_sessions", listOf(XMLRPCValue.String(username))))
    val entries = reply.vsmResult().arrayValue ?: emptyList()
    return entries.mapNotNull { runCatching { VsmSession.from(it) }.getOrNull() }
}

/**
 * Takes over an existing session. Arguments follow ThinLinc's own web client:
 * the session as returned, the client's parameters, and an empty auth struct
 * (the SSH login already proved who we are).
 */
suspend fun VsmClient.reconnect(session: VsmSession, clientVersion: String = "4.21.0"): VsmConnectInfo {
    val request = XMLRPCRequest(
        "reconnect_session",
        listOf(
            session.raw,
            XMLRPCValue.Struct(
                mapOf(
                    "capabilities" to XMLRPCValue.Struct(
                        mapOf(
                            "client_version" to XMLRPCValue.String(clientVersion),
                            "error_codes_v1" to XMLRPCValue.Int(1),
                        ),
                    ),
                ),
            ),
            XMLRPCValue.Struct(emptyMap()),
        ),
    )
    return VsmConnectInfo.from(call(request, timeout = 30.seconds).vsmResult())
}
