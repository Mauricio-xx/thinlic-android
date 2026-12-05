package cl.mont.thinlic.protocol.xmlrpc

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class XMLElementParserTests {

    @Test
    fun testParsesNestedElements() {
        val root = XMLElementParser.parse("<a><b>text</b><c/></a>")
        assertEquals("a", root.name)
        assertEquals(2, root.children.size)
        assertEquals("text", root.child("b")?.text)
        assertEquals(0, root.child("c")?.children?.size)
    }

    @Test
    fun testSkipsDeclarationAndComments() {
        val root = XMLElementParser.parse("<?xml version=\"1.0\"?><!-- note --><a>1</a>")
        assertEquals("a", root.name)
        assertEquals("1", root.text)
    }

    @Test
    fun testIgnoresAttributes() {
        val root = XMLElementParser.parse("<a id=\"5\" name='x'>v</a>")
        assertEquals("a", root.name)
        assertEquals("v", root.text)
    }

    @Test
    fun testAttributeValuesMayContainAngleBrackets() {
        val root = XMLElementParser.parse("<a note=\"a > b\">v</a>")
        assertEquals("v", root.text)
    }

    @Test
    fun testDecodesEntities() {
        val root = XMLElementParser.parse("<a>&lt;tag&gt; &amp; &quot;q&quot; &apos;s&apos;</a>")
        assertEquals("<tag> & \"q\" 's'", root.text)
    }

    @Test
    fun testDecodesNumericEntities() {
        val decimal = XMLElementParser.parse("<a>&#241;</a>")
        assertEquals("\u00F1", decimal.text)
        val hex = XMLElementParser.parse("<a>&#x20AC;</a>")
        assertEquals("\u20AC", hex.text)
    }

    @Test
    fun testReadsCDATA() {
        val root = XMLElementParser.parse("<a><![CDATA[<raw> & stuff]]></a>")
        assertEquals("<raw> & stuff", root.text)
    }

    @Test
    fun testTextIsDroppedWhenAnElementHasChildren() {
        // Servers pretty-print, so without this every struct would carry
        // newlines and indentation as its text.
        val root = XMLElementParser.parse("<a>\n  <b>1</b>\n</a>")
        assertEquals("", root.text)
        assertEquals("1", root.child("b")?.text)
    }

    @Test
    fun testRejectsMismatchedClosingTag() {
        assertThrows<XMLException> { XMLElementParser.parse("<a></b>") }
    }

    @Test
    fun testRejectsUnterminatedElement() {
        assertThrows<XMLException> { XMLElementParser.parse("<a><b></b>") }
    }

    @Test
    fun testRejectsUnknownEntity() {
        assertThrows<XMLException> { XMLElementParser.parse("<a>&nope;</a>") }
    }
}

class XMLRPCValueTests {

    private fun roundTrip(value: XMLRPCValue): XMLRPCValue {
        val element = XMLElementParser.parse(value.xml)
        return XMLRPCValue.fromElement(element)
    }

    @Test
    fun testIntRoundTrip() {
        assertEquals(XMLRPCValue.Int(42), roundTrip(XMLRPCValue.Int(42)))
        assertEquals(XMLRPCValue.Int(-7), roundTrip(XMLRPCValue.Int(-7)))
    }

    @Test
    fun testBooleanUsesOneAndZero() {
        assertTrue(XMLRPCValue.Boolean(true).xml.contains("<boolean>1</boolean>"))
        assertTrue(XMLRPCValue.Boolean(false).xml.contains("<boolean>0</boolean>"))
        assertEquals(XMLRPCValue.Boolean(true), roundTrip(XMLRPCValue.Boolean(true)))
        assertEquals(XMLRPCValue.Boolean(false), roundTrip(XMLRPCValue.Boolean(false)))
    }

    @Test
    fun testStringRoundTripWithSpecialCharacters() {
        val value = XMLRPCValue.String("a <b> & \"c\"")
        assertEquals(value, roundTrip(value))
    }

    @Test
    fun testDoubleRoundTrip() {
        assertEquals(XMLRPCValue.Double(1.5), roundTrip(XMLRPCValue.Double(1.5)))
    }

    @Test
    fun testBase64RoundTrip() {
        val data = byteArrayOf(0x00, 0xFF.toByte(), 0x10)
        val parsed = roundTrip(XMLRPCValue.Base64(data))
        assertEquals(XMLRPCValue.Base64(data), parsed)
        assertArrayEquals(data, (parsed as XMLRPCValue.Base64).data)
    }

    @Test
    fun testArrayRoundTrip() {
        val value = XMLRPCValue.Array(
            listOf(XMLRPCValue.Int(1), XMLRPCValue.String("two"), XMLRPCValue.Boolean(true)),
        )
        assertEquals(value, roundTrip(value))
    }

    @Test
    fun testStructRoundTrip() {
        val value = XMLRPCValue.Struct(
            mapOf(
                "display" to XMLRPCValue.Int(10),
                "host" to XMLRPCValue.String("tl1.example.com"),
            ),
        )
        assertEquals(value, roundTrip(value))
    }

    @Test
    fun testNestedStructuresRoundTrip() {
        val value = XMLRPCValue.Struct(
            mapOf(
                "sessions" to XMLRPCValue.Array(
                    listOf(
                        XMLRPCValue.Struct(mapOf("display" to XMLRPCValue.Int(1), "name" to XMLRPCValue.String("a"))),
                        XMLRPCValue.Struct(mapOf("display" to XMLRPCValue.Int(2), "name" to XMLRPCValue.String("b"))),
                    ),
                ),
            ),
        )
        assertEquals(value, roundTrip(value))
    }

    @Test
    fun testStructEncodingIsDeterministic() {
        // Members sort by name, so the output is stable enough to assert on.
        val value = XMLRPCValue.Struct(mapOf("b" to XMLRPCValue.Int(2), "a" to XMLRPCValue.Int(1)))
        val a = value.xml.indexOf("<name>a</name>")
        assertTrue(a >= 0 && a < value.xml.indexOf("<name>b</name>"))
    }

    @Test
    fun testValueWithoutATypeChildIsAString() {
        // The XML-RPC spec says an untyped <value> is a string.
        val element = XMLElementParser.parse("<value>plain</value>")
        assertEquals(XMLRPCValue.String("plain"), XMLRPCValue.fromElement(element))
    }

    @Test
    fun testI4IsAcceptedAsInt() {
        val element = XMLElementParser.parse("<value><i4>8</i4></value>")
        assertEquals(XMLRPCValue.Int(8), XMLRPCValue.fromElement(element))
    }

    @Test
    fun testScalarTextIsTrimmed() {
        // Pretty-printed servers pad scalar text with newlines.
        val element = XMLElementParser.parse("<value><int>\n  12\n</int></value>")
        assertEquals(XMLRPCValue.Int(12), XMLRPCValue.fromElement(element))
    }

    @Test
    fun testRejectsUnknownType() {
        val element = XMLElementParser.parse("<value><weird>1</weird></value>")
        assertThrows<XMLRPCException> { XMLRPCValue.fromElement(element) }
    }

    @Test
    fun testRejectsBadBoolean() {
        val element = XMLElementParser.parse("<value><boolean>2</boolean></value>")
        assertThrows<XMLRPCException> { XMLRPCValue.fromElement(element) }
    }

    @Test
    fun testSubscriptReachesStructMembers() {
        val value = XMLRPCValue.Struct(mapOf("n" to XMLRPCValue.Int(3)))
        assertEquals(3, value["n"]?.intValue)
        assertNull(value["missing"])
    }
}

class XMLRPCRequestTests {

    @Test
    fun testMethodCallShape() {
        val request = XMLRPCRequest("get_user_sessions", listOf(XMLRPCValue.String("mont")))
        val xml = request.xml
        assertTrue(xml.contains("<methodName>get_user_sessions</methodName>"))
        assertTrue(xml.contains("<param><value><string>mont</string></value></param>"))
    }

    @Test
    fun testParameterlessCall() {
        val request = XMLRPCRequest("get_capabilities")
        assertTrue(request.xml.contains("<params></params>"))
    }

    @Test
    fun testHTTPRequestContentLengthMatchesTheBody() {
        val request = XMLRPCRequest("get_capabilities")
        val bytes = request.httpRequest(host = "localhost")
        val text = bytes.decodeToString()

        val parts = text.split("\r\n\r\n")
        assertEquals(2, parts.size)
        val body = parts[1]
        assertTrue(text.contains("Content-Length: ${body.encodeToByteArray().size}"))
        assertTrue(text.startsWith("POST / HTTP/1.1\r\n"))
        assertTrue(text.contains("Host: localhost"))
        assertEquals(request.xml, body)
    }
}

class XMLRPCResponseTests {

    @Test
    fun testParsesAValue() {
        val response = XMLRPCResponse.parse(
            """
            <?xml version="1.0"?>
            <methodResponse><params><param>
              <value><int>17</int></value>
            </param></params></methodResponse>
            """.trimIndent(),
        )
        assertEquals(XMLRPCResponse.Value(XMLRPCValue.Int(17)), response)
        assertEquals(17, response.get().intValue)
    }

    @Test
    fun testParsesASessionListLikeThinLincReturns() {
        val response = XMLRPCResponse.parse(
            """
            <methodResponse><params><param><value><array><data>
              <value><struct>
                <member><name>display</name><value><int>10</int></value></member>
                <member><name>agent</name><value><string>tl1</string></value></member>
              </struct></value>
            </data></array></value></param></params></methodResponse>
            """.trimIndent(),
        )
        val sessions = response.get().arrayValue
        assertEquals(1, sessions?.size)
        assertEquals(10, sessions?.get(0)?.get("display")?.intValue)
        assertEquals("tl1", sessions?.get(0)?.get("agent")?.stringValue)
    }

    @Test
    fun testFaultBecomesAnError() {
        val response = XMLRPCResponse.parse(
            """
            <methodResponse><fault><value><struct>
              <member><name>faultCode</name><value><int>42</int></value></member>
              <member><name>faultString</name><value><string>no such user</string></value></member>
            </struct></value></fault></methodResponse>
            """.trimIndent(),
        )
        assertEquals(XMLRPCResponse.Fault(code = 42, message = "no such user"), response)
        val error = assertThrows<XMLRPCException> { response.get() }
        assertEquals(XMLRPCException.Fault(code = 42, message = "no such user"), error)
    }

    @Test
    fun testRejectsWrongRootElement() {
        assertThrows<XMLRPCException> { XMLRPCResponse.parse("<methodCall></methodCall>") }
    }

    @Test
    fun testRejectsMultipleParams() {
        assertThrows<XMLRPCException> {
            XMLRPCResponse.parse(
                """
                <methodResponse><params>
                  <param><value><int>1</int></value></param>
                  <param><value><int>2</int></value></param>
                </params></methodResponse>
                """.trimIndent(),
            )
        }
    }

    @Test
    fun testRejectsFaultWithoutItsMembers() {
        assertThrows<XMLRPCException> {
            XMLRPCResponse.parse("<methodResponse><fault><value><struct></struct></value></fault></methodResponse>")
        }
    }
}

class HTTPResponseTests {

    private fun bytes(text: String): ByteArray = text.encodeToByteArray()

    private fun complete(result: HTTPResponse.ParseResult): HTTPResponse =
        assertInstanceOf(HTTPResponse.ParseResult.Complete::class.java, result, "expected a complete response").response

    @Test
    fun testParsesStatusHeadersAndBody() {
        val raw = bytes("HTTP/1.1 200 OK\r\nContent-Type: text/xml\r\nContent-Length: 5\r\n\r\nhello")
        val response = complete(HTTPResponse.parse(raw))
        assertEquals(200, response.statusCode)
        assertEquals("text/xml", response.headers["content-type"])
        assertEquals("hello", response.bodyText)
        assertEquals(raw.size, response.byteCount)
    }

    @Test
    fun testHeaderNamesAreCaseInsensitive() {
        val raw = bytes("HTTP/1.1 200 OK\r\nCONTENT-LENGTH: 2\r\n\r\nhi")
        val response = complete(HTTPResponse.parse(raw))
        assertEquals("hi", response.bodyText)
    }

    @Test
    fun testIncompleteHeadersWaitForMore() {
        val raw = bytes("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n")
        assertEquals(HTTPResponse.ParseResult.Incomplete, HTTPResponse.parse(raw))
    }

    @Test
    fun testIncompleteBodyWaitsForMore() {
        // A reply split across reads must not be treated as an error: this is
        // how the read loop knows to keep going.
        val raw = bytes("HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nshort")
        assertEquals(HTTPResponse.ParseResult.Incomplete, HTTPResponse.parse(raw))
    }

    @Test
    fun testEmptyBody() {
        val raw = bytes("HTTP/1.1 204 No Content\r\nContent-Length: 0\r\n\r\n")
        val response = complete(HTTPResponse.parse(raw))
        assertEquals(204, response.statusCode)
        assertArrayEquals(ByteArray(0), response.body)
    }

    @Test
    fun testByteCountLetsKeepAliveFindTheNextReply() {
        val first = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nhi"
        val raw = bytes(first + "HTTP/1.1 200 OK\r\nContent-Length: 3\r\n\r\nbye")
        val response = complete(HTTPResponse.parse(raw))
        assertEquals(first.encodeToByteArray().size, response.byteCount)

        // The remainder parses as the second reply.
        val rest = raw.copyOfRange(response.byteCount, raw.size)
        val second = complete(HTTPResponse.parse(rest))
        assertEquals("bye", second.bodyText)
    }

    @Test
    fun testRejectsResponseWithoutContentLength() {
        val raw = bytes("HTTP/1.1 200 OK\r\nContent-Type: text/xml\r\n\r\nbody")
        assertThrows<XMLRPCException> { HTTPResponse.parse(raw) }
    }

    @Test
    fun testRejectsUnreadableStatusLine() {
        val raw = bytes("GARBAGE\r\nContent-Length: 0\r\n\r\n")
        assertThrows<XMLRPCException> { HTTPResponse.parse(raw) }
    }
}

class XMLRPCPrettyPrintTests {

    @Test
    fun testScalars() {
        assertEquals("7", XMLRPCValue.Int(7).prettyPrinted())
        assertEquals("true", XMLRPCValue.Boolean(true).prettyPrinted())
        assertEquals("hi", XMLRPCValue.String("hi").prettyPrinted())
        assertEquals("\"\"", XMLRPCValue.String("").prettyPrinted())
    }

    @Test
    fun testBase64ShowsASizeRatherThanItsContents() {
        // A blob dumped raw would fill the screen and tell the reader nothing.
        assertEquals("<3 bytes>", XMLRPCValue.Base64(byteArrayOf(1, 2, 3)).prettyPrinted())
    }

    @Test
    fun testEmptyContainers() {
        assertEquals("[]", XMLRPCValue.Array(emptyList()).prettyPrinted())
        assertEquals("{}", XMLRPCValue.Struct(emptyMap()).prettyPrinted())
    }

    @Test
    fun testStructMembersAreSortedSoOutputIsComparable() {
        val value = XMLRPCValue.Struct(mapOf("b" to XMLRPCValue.Int(2), "a" to XMLRPCValue.Int(1)))
        val text = value.prettyPrinted()
        val a = text.indexOf("a:")
        assertTrue(a >= 0 && a < text.indexOf("b:"))
    }

    @Test
    fun testNestedStructureIsIndented() {
        val value = XMLRPCValue.Struct(
            mapOf("sessions" to XMLRPCValue.Array(listOf(XMLRPCValue.Struct(mapOf("display" to XMLRPCValue.Int(10)))))),
        )
        val text = value.prettyPrinted()
        assertTrue(text.contains("sessions:"))
        assertTrue(text.contains("[0]"))
        assertTrue(text.contains("display: 10"))
    }
}
