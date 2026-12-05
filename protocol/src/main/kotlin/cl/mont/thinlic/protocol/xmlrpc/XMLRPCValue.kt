package cl.mont.thinlic.protocol.xmlrpc

import kotlin.io.encoding.Base64

/**
 * An XML-RPC value.
 *
 * ThinLinc's session negotiation runs over XML-RPC to `vsmserver`, tunnelled
 * through SSH. The official client uses XMLRPC++ 0.7 for this; the calls seen
 * in its binary are `get_capabilities`, `get_user_sessions` and the session
 * start. See docs/PROTOCOL.md.
 *
 * The cases are named after the XML-RPC types, so inside this class body
 * `Int`, `String` and friends mean the cases; the Kotlin types are spelled
 * out with `kotlin.`. Everything else lives in extensions below.
 */
sealed class XMLRPCValue {
    data class Int(val value: kotlin.Int) : XMLRPCValue()

    data class Boolean(val value: kotlin.Boolean) : XMLRPCValue()

    data class String(val value: kotlin.String) : XMLRPCValue()

    data class Double(val value: kotlin.Double) : XMLRPCValue()

    /**
     * Kept as the raw ISO 8601 text. The protocol's `dateTime.iso8601` has no
     * timezone field, so interpreting it here would be guessing.
     */
    data class DateTime(val value: kotlin.String) : XMLRPCValue()

    /** Compared by content, unlike a bare `ByteArray`. */
    class Base64(val data: ByteArray) : XMLRPCValue() {
        override fun equals(other: Any?): kotlin.Boolean = other is Base64 && data.contentEquals(other.data)
        override fun hashCode(): kotlin.Int = data.contentHashCode()
        override fun toString(): kotlin.String = "Base64(${data.size} bytes)"
    }

    data class Array(val items: List<XMLRPCValue>) : XMLRPCValue()

    data class Struct(val members: Map<kotlin.String, XMLRPCValue>) : XMLRPCValue()

    companion object
}

// Convenience accessors

val XMLRPCValue.intValue: Int? get() = (this as? XMLRPCValue.Int)?.value
val XMLRPCValue.stringValue: String? get() = (this as? XMLRPCValue.String)?.value
val XMLRPCValue.boolValue: Boolean? get() = (this as? XMLRPCValue.Boolean)?.value
val XMLRPCValue.doubleValue: Double? get() = (this as? XMLRPCValue.Double)?.value
val XMLRPCValue.arrayValue: List<XMLRPCValue>? get() = (this as? XMLRPCValue.Array)?.items
val XMLRPCValue.structValue: Map<String, XMLRPCValue>? get() = (this as? XMLRPCValue.Struct)?.members

/** A member of a struct value. */
operator fun XMLRPCValue.get(key: String): XMLRPCValue? = structValue?.get(key)

// Encoding

/** This value as an XML `<value>` element. */
val XMLRPCValue.xml: String
    get() = when (this) {
        is XMLRPCValue.Int -> "<value><int>$value</int></value>"
        is XMLRPCValue.Boolean -> "<value><boolean>${if (value) 1 else 0}</boolean></value>"
        is XMLRPCValue.String -> "<value><string>${xmlEscape(value)}</string></value>"
        is XMLRPCValue.Double -> "<value><double>$value</double></value>"
        is XMLRPCValue.DateTime -> "<value><dateTime.iso8601>${xmlEscape(value)}</dateTime.iso8601></value>"
        is XMLRPCValue.Base64 -> "<value><base64>${Base64.encode(data)}</base64></value>"
        is XMLRPCValue.Array -> "<value><array><data>${items.joinToString("") { it.xml }}</data></array></value>"
        is XMLRPCValue.Struct -> {
            // Sorted so the output is deterministic and therefore testable.
            val inner = members.entries.sortedBy { it.key }
                .joinToString("") { "<member><name>${xmlEscape(it.key)}</name>${it.value.xml}</member>" }
            "<value><struct>$inner</struct></value>"
        }
    }

// Decoding

/**
 * Reads a value from a parsed `<value>` element.
 *
 * A `<value>` with no type child is a string, per the XML-RPC spec.
 */
fun XMLRPCValue.Companion.fromElement(element: XMLElement): XMLRPCValue {
    if (element.name != "value") {
        throw XMLRPCException.Malformed("expected <value>, found <${element.name}>")
    }
    val typed = element.onlyChild
    if (typed == null) {
        // Bare text, or an empty element, is a string.
        if (element.children.isNotEmpty()) {
            throw XMLRPCException.Malformed("<value> holds ${element.children.size} type children")
        }
        return XMLRPCValue.String(element.text)
    }

    return when (typed.name) {
        "int", "i4" -> XMLRPCValue.Int(
            typed.text.trim().toIntOrNull()
                ?: throw XMLRPCException.Malformed("bad int: ${typed.text.quoted()}"),
        )

        "boolean" -> when (typed.text.trim()) {
            "1" -> XMLRPCValue.Boolean(true)
            "0" -> XMLRPCValue.Boolean(false)
            else -> throw XMLRPCException.Malformed("bad boolean: ${typed.text.quoted()}")
        }

        "string" -> XMLRPCValue.String(typed.text)

        "double" -> XMLRPCValue.Double(
            typed.text.trim().toDoubleOrNull()
                ?: throw XMLRPCException.Malformed("bad double: ${typed.text.quoted()}"),
        )

        "dateTime.iso8601" -> XMLRPCValue.DateTime(typed.text.trim())

        "base64" -> {
            val cleaned = typed.text.filterNot { it.isWhitespace() }
            val data = try {
                Base64.decode(cleaned)
            } catch (_: IllegalArgumentException) {
                throw XMLRPCException.Malformed("bad base64 payload")
            }
            XMLRPCValue.Base64(data)
        }

        "array" -> {
            val data = typed.child("data") ?: throw XMLRPCException.Malformed("<array> without <data>")
            XMLRPCValue.Array(data.allChildren("value").map { XMLRPCValue.fromElement(it) })
        }

        "struct" -> {
            val members = LinkedHashMap<String, XMLRPCValue>()
            for (member in typed.allChildren("member")) {
                val nameElement = member.child("name")
                    ?: throw XMLRPCException.Malformed("<member> without <name>")
                val valueElement = member.child("value")
                    ?: throw XMLRPCException.Malformed("<member> without <value>")
                members[nameElement.text.trim()] = XMLRPCValue.fromElement(valueElement)
            }
            XMLRPCValue.Struct(members)
        }

        else -> throw XMLRPCException.Malformed("unknown value type <${typed.name}>")
    }
}

private fun String.quoted() = "\"" + this + "\""

/** A failure in an XML-RPC exchange. */
sealed class XMLRPCException(message: String) : Exception(message) {
    /** The response did not match the XML-RPC shape. */
    data class Malformed(override val message: String) : XMLRPCException(message)

    /** The server answered with a `<fault>`. */
    data class Fault(val code: Int, override val message: String) : XMLRPCException(message)
}

/**
 * A readable rendering of a value, for showing a response whose shape is
 * not yet known.
 *
 * ThinLinc does not document what its XML-RPC methods return, so the way
 * to find out is to call one and look. This exists to make that legible
 * on a phone screen rather than modelling a structure before knowing
 * there is one.
 */
fun XMLRPCValue.prettyPrinted(indent: Int = 0): String {
    val pad = "  ".repeat(indent)
    return when (this) {
        is XMLRPCValue.Int -> "$value"
        is XMLRPCValue.Boolean -> if (value) "true" else "false"
        is XMLRPCValue.String -> value.ifEmpty { "\"\"" }
        is XMLRPCValue.Double -> "$value"
        is XMLRPCValue.DateTime -> value
        is XMLRPCValue.Base64 -> "<${data.size} bytes>"

        is XMLRPCValue.Array -> {
            if (items.isEmpty()) return "[]"
            "\n" + items.withIndex().joinToString("\n") { (index, item) ->
                "$pad  [$index] ${item.prettyPrinted(indent + 1)}"
            }
        }

        is XMLRPCValue.Struct -> {
            if (members.isEmpty()) return "{}"
            // Sorted so repeated calls render identically and can be compared.
            "\n" + members.entries.sortedBy { it.key }.joinToString("\n") { (key, value) ->
                "$pad  $key: ${value.prettyPrinted(indent + 1)}"
            }
        }
    }
}
