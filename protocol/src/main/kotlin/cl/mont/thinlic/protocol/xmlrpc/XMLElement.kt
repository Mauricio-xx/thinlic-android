package cl.mont.thinlic.protocol.xmlrpc

/**
 * A parsed XML element: a name, child elements, and text.
 *
 * Deliberately minimal. XML-RPC uses a rigid subset — no namespaces, no
 * attributes we care about, no DTDs — so a small strict parser is safer here
 * than a general one, and it keeps this module free of `javax.xml` and
 * Android's `XmlPullParser`, which differ between the JVM and Android.
 */
data class XMLElement(
    val name: String,
    val children: List<XMLElement> = emptyList(),
    /** Character data directly inside this element, with entities decoded. */
    val text: String = "",
) {
    /** The first child with this name. */
    fun child(name: String): XMLElement? = children.firstOrNull { it.name == name }

    /** Every child with this name. */
    fun allChildren(name: String): List<XMLElement> = children.filter { it.name == name }

    /** The only child, when an element is expected to wrap exactly one. */
    val onlyChild: XMLElement? get() = children.singleOrNull()
}

/** A failure while parsing XML. */
sealed class XMLException(message: String) : Exception(message) {
    data object UnexpectedEnd : XMLException("unexpected end of XML")

    data class Malformed(override val message: String) : XMLException(message)
}

/** A small recursive-descent XML parser for the XML-RPC subset. */
class XMLElementParser(private val text: String) {
    private var index = 0

    companion object {
        /** Parses a document and returns its root element. */
        fun parse(text: String): XMLElement {
            val parser = XMLElementParser(text)
            parser.skipProlog()
            val root = parser.parseElement()
            parser.skipWhitespace()
            parser.skipProlog()
            return root
        }
    }

    // Cursor

    private val isAtEnd: Boolean get() = index >= text.length

    private fun peek(offset: Int = 0): Char? = text.getOrNull(index + offset)

    private fun advance(): Char? {
        if (isAtEnd) return null
        return text[index++]
    }

    private fun matches(literal: String): Boolean = text.startsWith(literal, index)

    private fun skipWhitespace() {
        while (peek()?.isWhitespace() == true) index++
    }

    /** Skips declarations, comments and doctypes, in any number. */
    private fun skipProlog() {
        while (true) {
            skipWhitespace()
            val terminator = when {
                matches("<?") -> "?>"
                matches("<!--") -> "-->"
                matches("<!") -> ">"
                else -> return
            }
            try {
                skipUntil(terminator)
            } catch (_: XMLException) {
                // Swallowed: an unterminated prolog ends here, and whatever
                // follows fails to parse as an element on its own terms.
            }
        }
    }

    private fun skipUntil(terminator: String) {
        val found = text.indexOf(terminator, index)
        if (found < 0) {
            index = text.length
            throw XMLException.UnexpectedEnd
        }
        index = found + terminator.length
    }

    // Elements

    private fun parseName(): String {
        val start = index
        while (true) {
            val c = peek() ?: break
            if (c.isLetter() || c.isDigit() || c == '_' || c == '-' || c == '.' || c == ':') index++ else break
        }
        if (index == start) throw XMLException.Malformed("expected an element name at offset $index")
        return text.substring(start, index)
    }

    /** Skips an element's attributes. XML-RPC defines none that matter. */
    private fun skipAttributes() {
        while (true) {
            skipWhitespace()
            val c = peek() ?: throw XMLException.UnexpectedEnd
            if (c == '>' || (c == '/' && peek(1) == '>')) return
            // Step over name="value" or name='value'.
            if (c == '"' || c == '\'') {
                index++
                while (true) {
                    val q = advance() ?: break
                    if (q == c) break
                }
            } else {
                index++
            }
        }
    }

    private fun parseElement(): XMLElement {
        if (peek() != '<') throw XMLException.Malformed("expected '<' at offset $index")
        index++
        val name = parseName()
        skipAttributes()

        // Self-closing element.
        if (peek() == '/') {
            if (peek(1) != '>') throw XMLException.Malformed("malformed self-closing tag <$name")
            index += 2
            return XMLElement(name)
        }
        if (peek() != '>') throw XMLException.Malformed("unterminated opening tag <$name")
        index++

        val children = ArrayList<XMLElement>()
        val text = StringBuilder()

        while (true) {
            val c = peek() ?: throw XMLException.UnexpectedEnd

            if (c == '<') {
                if (matches("</")) {
                    index += 2
                    val closing = parseName()
                    skipWhitespace()
                    if (peek() != '>') throw XMLException.Malformed("unterminated closing tag </$closing")
                    index++
                    if (closing != name) throw XMLException.Malformed("</$closing> closes <$name>")
                    // Text only counts when the element has no children, which
                    // keeps indentation out of struct and array elements.
                    return XMLElement(name, children, if (children.isEmpty()) text.toString() else "")
                }
                if (matches("<!--")) {
                    skipUntil("-->")
                    continue
                }
                if (matches("<![CDATA[")) {
                    index += 9
                    val start = index
                    skipUntil("]]>")
                    text.append(this.text, start, index - 3)
                    continue
                }
                children.add(parseElement())
                continue
            }

            if (c == '&') {
                text.append(parseEntity())
                continue
            }

            text.append(c)
            index++
        }
    }

    private fun parseEntity(): String {
        index++ // past '&'
        val name = StringBuilder()
        while (true) {
            val c = peek() ?: break
            if (c == ';' || name.length > 10) break
            name.append(c)
            index++
        }
        if (peek() != ';') throw XMLException.Malformed("unterminated entity &$name")
        index++

        return when (val entity = name.toString()) {
            "lt" -> "<"
            "gt" -> ">"
            "amp" -> "&"
            "quot" -> "\""
            "apos" -> "'"
            else -> {
                // Numeric: &#1234; or &#x4D2;
                if (!entity.startsWith("#")) throw XMLException.Malformed("unknown entity &$entity;")
                val digits = entity.substring(1)
                val value = if (digits.startsWith("x") || digits.startsWith("X")) {
                    digits.substring(1).toUIntOrNull(16)
                } else {
                    digits.toUIntOrNull()
                }
                // A Unicode scalar: in range and not a surrogate.
                if (value == null || value > 0x10FFFFu || value in 0xD800u..0xDFFFu) {
                    throw XMLException.Malformed("invalid numeric entity &$entity;")
                }
                StringBuilder().appendCodePoint(value.toInt()).toString()
            }
        }
    }
}

/** Escapes text for inclusion in XML character data. */
fun xmlEscape(text: String): String {
    val out = StringBuilder(text.length)
    for (c in text) {
        when (c) {
            '&' -> out.append("&amp;")
            '<' -> out.append("&lt;")
            '>' -> out.append("&gt;")
            '"' -> out.append("&quot;")
            '\'' -> out.append("&apos;")
            else -> out.append(c)
        }
    }
    return out.toString()
}
