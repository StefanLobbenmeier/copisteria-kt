package io.github.stefanlobbenmeier.copisteria

// ElementTree-compatible document serialization, adapted from MusicOCR. See NOTICE.
internal class MusicXmlElement(
    private val tag: String,
    private val text: Any? = null,
    attributes: Map<String, Any> = emptyMap(),
) {
    private val attributes = attributes.toMutableMap()
    private val children = mutableListOf<MusicXmlElement>()

    fun set(name: String, value: Any) {
        attributes[name] = value
    }

    fun sub(tag: String, text: Any? = null, vararg attributes: Pair<String, Any>): MusicXmlElement {
        val child = MusicXmlElement(tag, text, attributes.associate { (key, value) -> key.replace('_', '-') to value })
        children += child
        return child
    }

    fun document(): String = buildString {
        appendLine("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
        appendLine("<!DOCTYPE score-partwise PUBLIC \"-//Recordare//DTD MusicXML 4.0 Partwise//EN\" \"http://www.musicxml.org/dtds/partwise.dtd\">")
        serialize(this, 0)
    }

    private fun serialize(out: StringBuilder, depth: Int) {
        out.append('<').append(tag)
        for ((key, value) in attributes) {
            out.append(' ').append(key).append("=\"")
            escape(out, value.toString(), attribute = true)
            out.append('"')
        }
        val value = text?.toString().orEmpty()
        if (value.isEmpty() && children.isEmpty()) {
            out.append(" />")
            return
        }
        out.append('>')
        escape(out, value, attribute = false)
        for (child in children) {
            out.append('\n').append("  ".repeat(depth + 1))
            child.serialize(out, depth + 1)
        }
        if (children.isNotEmpty()) out.append('\n').append("  ".repeat(depth))
        out.append("</").append(tag).append('>')
    }

    private fun escape(out: StringBuilder, value: String, attribute: Boolean) {
        for (character in value) {
            when (character) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '"' -> if (attribute) out.append("&quot;") else out.append(character)
                '\r' -> if (attribute) out.append("&#13;") else out.append(character)
                '\n' -> if (attribute) out.append("&#10;") else out.append(character)
                '\t' -> if (attribute) out.append("&#09;") else out.append(character)
                else -> out.append(character)
            }
        }
    }
}
