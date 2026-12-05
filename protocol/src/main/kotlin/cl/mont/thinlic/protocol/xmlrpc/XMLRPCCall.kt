package cl.mont.thinlic.protocol.xmlrpc

/** An XML-RPC method call. */
data class XMLRPCRequest(val method: String, val parameters: List<XMLRPCValue> = emptyList()) {

    /** The `<methodCall>` document. */
    val xml: String
        get() {
            val params = parameters.joinToString("") { "<param>${it.xml}</param>" }
            return "<?xml version=\"1.0\"?>" +
                "<methodCall>" +
                "<methodName>${xmlEscape(method)}</methodName>" +
                "<params>$params</params>" +
                "</methodCall>"
        }

    /**
     * The full HTTP POST to write to the socket.
     *
     * XML-RPC rides on HTTP, and the official client's own error strings show
     * it reading a `Content-length` header before the body — so the framing
     * has to be exact. `Connection: keep-alive` matters because a session
     * makes several calls down the same tunnel.
     *
     * @param host value for the `Host` header. The call goes to the local end
     *   of the SSH tunnel, so this is normally `localhost`.
     * @param path the XML-RPC endpoint path.
     */
    fun httpRequest(host: String, path: String = "/"): ByteArray {
        val body = xml.encodeToByteArray()
        val header = listOf(
            "POST $path HTTP/1.1",
            "Host: $host",
            "User-Agent: thinlic-mobile",
            "Content-Type: text/xml",
            "Content-Length: ${body.size}",
            "Connection: keep-alive",
            "",
            "",
        ).joinToString("\r\n")
        return header.encodeToByteArray() + body
    }
}

/** The parsed result of an XML-RPC call. */
sealed class XMLRPCResponse {
    /** A `<methodResponse>` carrying one value. XML-RPC allows exactly one. */
    data class Value(val value: XMLRPCValue) : XMLRPCResponse()

    /** A `<methodResponse>` carrying a `<fault>`. */
    data class Fault(val code: Int, val message: String) : XMLRPCResponse()

    /** The value, or the fault thrown as an [XMLRPCException.Fault]. */
    fun get(): XMLRPCValue = when (this) {
        is Value -> value
        is Fault -> throw XMLRPCException.Fault(code, message)
    }

    companion object {
        /** Parses a `<methodResponse>` document. */
        fun parse(xml: String): XMLRPCResponse {
            val root = try {
                XMLElementParser.parse(xml)
            } catch (error: XMLException) {
                throw XMLRPCException.Malformed("unparseable XML: ${error.message}")
            }
            return fromRoot(root)
        }

        /** Parses an already-parsed `<methodResponse>` element. */
        fun fromRoot(root: XMLElement): XMLRPCResponse {
            if (root.name != "methodResponse") {
                throw XMLRPCException.Malformed("expected <methodResponse>, found <${root.name}>")
            }

            root.child("fault")?.let { fault ->
                val valueElement = fault.child("value")
                    ?: throw XMLRPCException.Malformed("<fault> without <value>")
                val value = XMLRPCValue.fromElement(valueElement)
                // A fault is a struct of faultCode and faultString.
                val code = value["faultCode"]?.intValue
                val message = value["faultString"]?.stringValue
                if (code == null || message == null) {
                    throw XMLRPCException.Malformed("<fault> is missing faultCode or faultString")
                }
                return Fault(code, message)
            }

            val params = root.child("params")
                ?: throw XMLRPCException.Malformed("<methodResponse> without <params> or <fault>")
            val paramList = params.allChildren("param")
            if (paramList.size != 1) {
                throw XMLRPCException.Malformed(
                    "<methodResponse> carries ${paramList.size} params, XML-RPC allows one",
                )
            }
            val valueElement = paramList[0].child("value")
                ?: throw XMLRPCException.Malformed("<param> without <value>")
            return Value(XMLRPCValue.fromElement(valueElement))
        }
    }
}

/**
 * Splits an HTTP response into its status, headers and body.
 *
 * Only as much HTTP as XML-RPC over a tunnel needs. It exists as a value type
 * so the framing can be tested without a socket: a reply arrives in however
 * many chunks the network chooses, and [ParseResult.Incomplete] is how the
 * read loop knows to wait for more rather than failing.
 */
class HTTPResponse(
    val statusCode: Int,
    /** Header names lower-cased. */
    val headers: Map<String, String>,
    val body: ByteArray,
    /**
     * How many bytes of the input this response consumed, so a keep-alive
     * connection can carry the next reply in the same buffer.
     */
    val byteCount: Int,
) {
    /** The body decoded as UTF-8 text, or empty if it is not valid UTF-8. */
    val bodyText: String
        get() = try {
            body.decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            ""
        }

    override fun equals(other: Any?): Boolean =
        other is HTTPResponse && statusCode == other.statusCode && headers == other.headers &&
            body.contentEquals(other.body) && byteCount == other.byteCount

    override fun hashCode(): Int =
        ((statusCode * 31 + headers.hashCode()) * 31 + body.contentHashCode()) * 31 + byteCount

    override fun toString(): String =
        "HTTPResponse(statusCode=$statusCode, headers=$headers, body=${body.size} bytes, byteCount=$byteCount)"

    sealed class ParseResult {
        data class Complete(val response: HTTPResponse) : ParseResult()

        /** Not all of the response has arrived yet. */
        data object Incomplete : ParseResult()
    }

    companion object {
        private val SEPARATOR = "\r\n\r\n".encodeToByteArray()

        /** Parses one response from the front of [bytes]. */
        fun parse(bytes: ByteArray): ParseResult {
            // Find the blank line that ends the header block.
            val headerEnd = indexOf(bytes, SEPARATOR)
            if (headerEnd < 0) return ParseResult.Incomplete

            val headerText = try {
                bytes.decodeToString(0, headerEnd, throwOnInvalidSequence = true)
            } catch (_: CharacterCodingException) {
                throw XMLRPCException.Malformed("HTTP headers are not UTF-8")
            }

            val lines = headerText.split("\r\n").filter { it.isNotEmpty() }
            val statusLine = lines.firstOrNull() ?: throw XMLRPCException.Malformed("empty HTTP response")

            // "HTTP/1.1 200 OK"
            val statusParts = statusLine.split(' ', limit = 3).filter { it.isNotEmpty() }
            val code = statusParts.getOrNull(1)?.toIntOrNull()
            if (statusParts.size < 2 || code == null) {
                throw XMLRPCException.Malformed("unreadable HTTP status line: \"$statusLine\"")
            }

            val headers = LinkedHashMap<String, String>()
            for (line in lines.drop(1)) {
                val colon = line.indexOf(':')
                if (colon < 0) continue
                // Header names are case-insensitive, so normalise them once here
                // rather than guessing the server's capitalisation at each lookup.
                headers[line.substring(0, colon).lowercase()] = line.substring(colon + 1).trim()
            }

            val lengthText = headers["content-length"]
                ?: throw XMLRPCException.Malformed("HTTP response without Content-Length")
            val length = lengthText.toIntOrNull()
            if (length == null || length < 0) {
                throw XMLRPCException.Malformed("bad Content-Length: $lengthText")
            }

            val bodyStart = headerEnd + SEPARATOR.size
            if (bytes.size - bodyStart < length) return ParseResult.Incomplete
            val bodyEnd = bodyStart + length

            return ParseResult.Complete(
                HTTPResponse(
                    statusCode = code,
                    headers = headers,
                    body = bytes.copyOfRange(bodyStart, bodyEnd),
                    byteCount = bodyEnd,
                ),
            )
        }

        private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
            outer@ for (i in 0..haystack.size - needle.size) {
                for (j in needle.indices) {
                    if (haystack[i + j] != needle[j]) continue@outer
                }
                return i
            }
            return -1
        }
    }
}
