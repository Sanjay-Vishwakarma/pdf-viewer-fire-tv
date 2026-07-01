package com.ippo561.firetvpdfviewer.epub

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.StringReader
import java.net.URI
import java.util.Locale
import java.util.zip.ZipFile

internal data class EpubBook(
    val title: String,
    val text: String
)

internal object EpubParser {
    fun open(file: File): EpubBook {
        ZipFile(file).use { zip ->
            val packagePath = readPackagePath(zip)
            val packageXml = readEntry(zip, packagePath)
            val packageDir = packagePath.substringBeforeLast("/", "")
            val packageInfo = parsePackage(packageXml, packageDir)
            val sections = packageInfo.spinePaths.mapNotNull { path ->
                runCatching { extractText(readEntry(zip, path)) }.getOrNull()
            }.filter { it.isNotBlank() }
            return EpubBook(
                title = packageInfo.title.ifBlank { file.nameWithoutExtension },
                text = sections.joinToString("\n\n")
            )
        }
    }

    private fun readPackagePath(zip: ZipFile): String {
        val container = readEntry(zip, "META-INF/container.xml")
        val parser = parserFor(container)
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name.equals("rootfile", ignoreCase = true)) {
                return parser.getAttributeValue(null, "full-path") ?: error("EPUB package path missing")
            }
            event = parser.next()
        }
        error("EPUB package file not found")
    }

    private fun parsePackage(xml: String, packageDir: String): PackageInfo {
        val manifest = linkedMapOf<String, String>()
        val spineIds = mutableListOf<String>()
        val title = StringBuilder()
        var readingTitle = false

        val parser = parserFor(xml)
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            val name = parser.name?.lowercase(Locale.US)
            when (event) {
                XmlPullParser.START_TAG -> when (name) {
                    "item" -> {
                        val id = parser.getAttributeValue(null, "id")
                        val href = parser.getAttributeValue(null, "href")
                        if (!id.isNullOrBlank() && !href.isNullOrBlank()) {
                            manifest[id] = resolvePath(packageDir, href)
                        }
                    }
                    "itemref" -> parser.getAttributeValue(null, "idref")?.let { spineIds.add(it) }
                    "title" -> if (title.isBlank()) readingTitle = true
                }
                XmlPullParser.TEXT -> if (readingTitle) title.append(parser.text)
                XmlPullParser.END_TAG -> if (name == "title") readingTitle = false
            }
            event = parser.next()
        }

        return PackageInfo(
            title = title.toString().trim(),
            spinePaths = spineIds.mapNotNull { manifest[it] }
        )
    }

    private fun extractText(xml: String): String {
        return runCatching {
            val output = StringBuilder()
            val parser = parserFor(xml)
            var inBody = false
            var skipDepth = 0
            var event = parser.eventType

            while (event != XmlPullParser.END_DOCUMENT) {
                val name = parser.name?.lowercase(Locale.US)
                when (event) {
                    XmlPullParser.START_TAG -> {
                        if (name == "body") inBody = true
                        if (inBody && name in SKIP_TAGS) skipDepth++
                        if (inBody && skipDepth == 0) {
                            if (name in BLOCK_TAGS) appendBreak(output)
                            if (name == "li") appendText(output, "- ")
                            if (name == "br") appendBreak(output)
                        }
                    }
                    XmlPullParser.TEXT -> {
                        if (inBody && skipDepth == 0) appendText(output, parser.text)
                    }
                    XmlPullParser.END_TAG -> {
                        if (inBody && skipDepth == 0 && name in BLOCK_TAGS) appendBreak(output)
                        if (inBody && name in SKIP_TAGS && skipDepth > 0) skipDepth--
                        if (name == "body") inBody = false
                    }
                }
                event = parser.next()
            }

            output.toString()
        }.getOrElse {
            xml.replace(Regex("<(script|style)[\\s\\S]*?</\\1>", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("</(p|div|h[1-6]|li|section|article)>", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("<[^>]+>"), " ")
        }.replace(Regex("[ \\t\\x0B\\f\\r]+"), " ")
            .replace(Regex(" *\\n *"), "\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    private fun appendText(output: StringBuilder, text: String?) {
        val clean = text?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        if (clean.isBlank()) return
        if (output.isNotEmpty() && !output.last().isWhitespace()) output.append(' ')
        output.append(clean)
    }

    private fun appendBreak(output: StringBuilder) {
        if (output.isEmpty()) return
        while (output.isNotEmpty() && output.last() == ' ') output.deleteCharAt(output.lastIndex)
        if (!output.endsWith("\n\n")) output.append("\n\n")
    }

    private fun readEntry(zip: ZipFile, path: String): String {
        val entry = zip.getEntry(path) ?: error("Missing EPUB entry: $path")
        return zip.getInputStream(entry).use { input ->
            input.readBytes().toString(Charsets.UTF_8).removePrefix("\uFEFF")
        }
    }

    private fun parserFor(xml: String): XmlPullParser {
        return Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(StringReader(xml))
        }
    }

    private fun resolvePath(baseDir: String, href: String): String {
        val cleanHref = decodeHref(href)
        val combined = if (baseDir.isBlank()) cleanHref else "$baseDir/$cleanHref"
        val parts = mutableListOf<String>()
        combined.split('/').forEach { part ->
            when {
                part.isBlank() || part == "." -> Unit
                part == ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(part)
            }
        }
        return parts.joinToString("/")
    }

    private fun decodeHref(href: String): String {
        val cleanHref = href.substringBefore("#")
        return runCatching { URI(cleanHref).path ?: cleanHref }.getOrDefault(cleanHref)
    }

    private data class PackageInfo(
        val title: String,
        val spinePaths: List<String>
    )

    private val BLOCK_TAGS = setOf(
        "address", "article", "aside", "blockquote", "div", "figcaption", "figure",
        "footer", "h1", "h2", "h3", "h4", "h5", "h6", "header", "li", "nav",
        "p", "pre", "section", "table", "tr"
    )
    private val SKIP_TAGS = setOf("head", "script", "style", "svg")
}
