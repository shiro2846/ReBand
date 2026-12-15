package com.shiro.reband

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import javax.xml.parsers.DocumentBuilderFactory

enum class WebTileContentFormat {
    JSON,
    XML
}

data class WebTileDataTreeNode(
    val label: String,
    val sampleValue: String?,
    val expression: String,
    val isItemScope: Boolean,
    val children: List<WebTileDataTreeNode> = emptyList()
)

data class WebTileFetchResult(
    val format: WebTileContentFormat,
    val rawBody: String,
    val feedItemCount: Int,
    val tree: List<WebTileDataTreeNode>,
    val suggestedVariables: Map<String, String>
)

data class RenderedWebTilePage(
    val pageId: UUID,
    val layout: WebTileLayout,
    val layoutIndex: Int,
    val elements: List<BandTileInstaller.PageElement>,
    val previewTexts: Map<Int, String>,
    val previewIcons: Map<Int, String>,
    val templateIndex: Int = 0
)

data class RenderedWebTileNotification(
    val title: String,
    val body: String,
    val fingerprint: String
)

data class WebTileRenderOutput(
    val pages: List<RenderedWebTilePage>,
    val contentHash: String,
    val newlyTriggeredNotifications: List<RenderedWebTileNotification>,
    val updatedFingerprints: List<String>,
    val seededBaseline: Boolean
)

/**
 * Pure Kotlin/Java stdlib engine for fetching, inspecting, evaluating, and rendering
 * Microsoft Band Web Tile v1 resources (RSS 2.0, Atom 1.0, XML, JSON) and conditional rules.
 */
object WebTileEngine {

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_REDIRECTS = 5
    private const val MAX_RESPONSE_BYTES = 1024 * 1024 // 1 MB
    private const val MAX_FINGERPRINTS = 32
    private const val USER_AGENT = "ReBand-WebTile/1.0"
    const val MAX_TEXT_ELEMENT_CHARS = 160
    const val MAX_WRAPPED_TEXT_ELEMENT_CHARS = 512

    private val HTML_TAG_REGEX = Regex("<[^>]+>")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val TEMPLATE_VAR_REGEX = Regex("\\{\\{\\s*([^}]+?)\\s*\\}\\}")
    private val NUMERIC_ENTITY_DEC = Regex("&#(\\d+);")
    private val NUMERIC_ENTITY_HEX = Regex("&#[xX]([0-9a-fA-F]+);")

    fun fetchResource(url: String, auth: WebTileResourceAuth? = null): String {
        val trimmed = url.trim()
        require(trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            "URL must start with http:// or https://"
        }
        var currentUrl = trimmed
        for (redirect in 0..MAX_REDIRECTS) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/rss+xml, application/atom+xml, application/xml, application/json, text/xml, */*;q=0.8")
                if (auth != null) {
                    if (auth.basicUser.isNotEmpty() || auth.basicPassword.isNotEmpty()) {
                        val creds = "${auth.basicUser}:${auth.basicPassword}".toByteArray(Charsets.UTF_8)
                        val encoded = Base64.getEncoder().encodeToString(creds)
                        setRequestProperty("Authorization", "Basic $encoded")
                    }
                    for ((k, v) in auth.customHeaders) {
                        if (k.isNotBlank()) setRequestProperty(k.trim(), v)
                    }
                }
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")
                        ?: throw IllegalStateException("HTTP $code redirect without Location header")
                    if (redirect == MAX_REDIRECTS) {
                        throw IllegalStateException("Too many redirects (> $MAX_REDIRECTS)")
                    }
                    currentUrl = URL(URL(currentUrl), location).toString()
                    continue
                }
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code ${conn.responseMessage.orEmpty()}".trim())
                }
                val bos = ByteArrayOutputStream()
                conn.inputStream.use { input ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        if (bos.size() + read > MAX_RESPONSE_BYTES) {
                            throw IllegalStateException("Response exceeded 1 MB limit")
                        }
                        bos.write(buf, 0, read)
                    }
                }
                return bos.toString(Charsets.UTF_8.name())
            } finally {
                conn.disconnect()
            }
        }
        throw IllegalStateException("Unable to fetch resource")
    }

    fun detectFormat(rawBody: String): WebTileContentFormat {
        val trimmed = rawBody.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        return if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            WebTileContentFormat.JSON
        } else {
            WebTileContentFormat.XML
        }
    }

    fun inspectBody(rawBody: String, style: WebTileResourceStyle): WebTileFetchResult {
        val format = detectFormat(rawBody)
        return when (format) {
            WebTileContentFormat.JSON -> inspectJson(rawBody, style)
            WebTileContentFormat.XML -> inspectXml(rawBody, style)
        }
    }

    private fun inspectJson(rawBody: String, style: WebTileResourceStyle): WebTileFetchResult {
        val parsed = WebTileJson.parse(rawBody)
        val feedItems = if (style == WebTileResourceStyle.FEED) extractJsonFeedItems(parsed) else emptyList()
        val tree = mutableListOf<WebTileDataTreeNode>()
        val suggested = LinkedHashMap<String, String>()

        if (style == WebTileResourceStyle.FEED && feedItems.isNotEmpty()) {
            if (parsed is Map<*, *>) {
                buildJsonTree(parsed, "$", isItemScope = false, depth = 0)?.let { tree.add(it) }
            }
            val firstItem = feedItems.first()
            buildJsonTree(firstItem, "", isItemScope = true, depth = 0, rootLabel = "item")?.let { tree.add(it) }
            if (firstItem is Map<*, *>) {
                firstItem.keys.take(3).forEachIndexed { idx, k ->
                    val key = k.toString()
                    suggested["field_${idx + 1}"] = key
                }
            }
        } else {
            buildJsonTree(parsed, "$", isItemScope = false, depth = 0)?.let { tree.add(it) }
        }

        return WebTileFetchResult(
            format = WebTileContentFormat.JSON,
            rawBody = rawBody,
            feedItemCount = feedItems.size,
            tree = tree,
            suggestedVariables = suggested
        )
    }

    private fun inspectXml(rawBody: String, style: WebTileResourceStyle): WebTileFetchResult {
        val doc = parseXmlSecure(rawBody)
        val root = doc.documentElement
        val feedItems = if (style == WebTileResourceStyle.FEED) extractXmlFeedItems(doc) else emptyList()
        val tree = mutableListOf<WebTileDataTreeNode>()
        val suggested = LinkedHashMap<String, String>()

        if (style == WebTileResourceStyle.FEED && feedItems.isNotEmpty()) {
            val rootLocal = localNameOf(root)
            val isAtom = rootLocal.equals("feed", ignoreCase = true)
            val headerNode = if (isAtom) root else findFirstChild(root, "channel") ?: root
            val headerPrefix = if (isAtom) "/feed" else "/rss/channel"
            tree.add(buildXmlTree(headerNode, headerPrefix, isItemScope = false, skipChildren = setOf("item", "entry"), depth = 0))
            tree.add(buildXmlTree(feedItems.first(), "", isItemScope = true, skipChildren = emptySet(), depth = 0))

            suggested["feedTitle"] = "$headerPrefix/title"
            suggested["itemTitle"] = "title"
            suggested["itemBody"] = if (isAtom) {
                if (findFirstChild(feedItems.first(), "summary") != null) "summary" else "content"
            } else {
                "description"
            }
        } else {
            tree.add(buildXmlTree(root, "/${localNameOf(root)}", isItemScope = false, skipChildren = emptySet(), depth = 0))
        }

        return WebTileFetchResult(
            format = WebTileContentFormat.XML,
            rawBody = rawBody,
            feedItemCount = feedItems.size,
            tree = tree,
            suggestedVariables = suggested
        )
    }

    private fun buildJsonTree(
        value: Any?,
        path: String,
        isItemScope: Boolean,
        depth: Int,
        rootLabel: String = "root"
    ): WebTileDataTreeNode? {
        if (depth > 5) return null
        return when (value) {
            is Map<*, *> -> {
                val children = mutableListOf<WebTileDataTreeNode>()
                for ((k, v) in value.entries.take(40)) {
                    val key = k.toString()
                    val childPath = if (path.isEmpty()) formatJsonSegment(key, isFirst = true)
                    else path + formatJsonSegment(key, isFirst = false)
                    val child = buildJsonTree(v, childPath, isItemScope, depth + 1, rootLabel = key)
                    if (child != null) children.add(child)
                }
                WebTileDataTreeNode(
                    label = rootLabel,
                    sampleValue = null,
                    expression = path.ifEmpty { "$" },
                    isItemScope = isItemScope,
                    children = children
                )
            }
            is List<*> -> {
                val children = value.take(3).mapIndexedNotNull { idx, elem ->
                    val childPath = "$path[$idx]"
                    buildJsonTree(elem, childPath, isItemScope, depth + 1, rootLabel = "[$idx]")
                }
                WebTileDataTreeNode(
                    label = "$rootLabel (${value.size})",
                    sampleValue = if (children.isEmpty()) "[]" else null,
                    expression = path.ifEmpty { "$" },
                    isItemScope = isItemScope,
                    children = children
                )
            }
            else -> {
                val sample = value?.toString()?.let(::stripHtmlAndDecodeEntities)?.take(80) ?: ""
                WebTileDataTreeNode(
                    label = rootLabel,
                    sampleValue = sample,
                    expression = path,
                    isItemScope = isItemScope
                )
            }
        }
    }

    private fun formatJsonSegment(key: String, isFirst: Boolean): String {
        val simple = key.all { it.isLetterOrDigit() || it == '_' }
        return if (simple) {
            if (isFirst) key else ".$key"
        } else {
            val escaped = key.replace("'", "\\'")
            "['$escaped']"
        }
    }

    private fun buildXmlTree(
        element: Element,
        basePath: String,
        isItemScope: Boolean,
        skipChildren: Set<String>,
        depth: Int
    ): WebTileDataTreeNode {
        val children = mutableListOf<WebTileDataTreeNode>()
        val attrs = element.attributes
        for (i in 0 until attrs.length) {
            val attr = attrs.item(i)
            val attrName = localNameOf(attr)
            if (attrName == "xmlns" || attr.nodeName.startsWith("xmlns:")) continue
            val expr = if (basePath.isEmpty()) "@$attrName" else "$basePath/@$attrName"
            children.add(
                WebTileDataTreeNode(
                    label = "@$attrName",
                    sampleValue = stripHtmlAndDecodeEntities(attr.nodeValue.orEmpty()).take(80),
                    expression = expr,
                    isItemScope = isItemScope
                )
            )
        }

        val childElements = directChildElements(element).filterNot {
            localNameOf(it).lowercase() in skipChildren
        }
        val countsByName = childElements.groupingBy { localNameOf(it) }.eachCount()
        val seenByName = mutableMapOf<String, Int>()

        if (depth < 4) {
            for (child in childElements.take(30)) {
                val local = localNameOf(child)
                val ordinal = (seenByName[local] ?: 0) + 1
                seenByName[local] = ordinal
                val segment = if ((countsByName[local] ?: 1) > 1) "$local[$ordinal]" else local
                val childPath = if (basePath.isEmpty()) segment else "$basePath/$segment"
                children.add(buildXmlTree(child, childPath, isItemScope, skipChildren, depth + 1))
            }
        }

        val directText = if (childElements.isEmpty()) {
            stripHtmlAndDecodeEntities(element.textContent.orEmpty()).take(80)
        } else {
            null
        }
        return WebTileDataTreeNode(
            label = localNameOf(element),
            sampleValue = directText,
            expression = basePath.ifEmpty { localNameOf(element) },
            isItemScope = isItemScope,
            children = children
        )
    }

    fun parseXmlSecure(rawXml: String): Document {
        val cleaned = rawXml.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        // Inspect only the XML prolog (before the root element's start tag) so legitimate RSS/Atom
        // posts mentioning `<!DOCTYPE html>` inside `<description><![CDATA[...]]></description>` pass.
        val prolog = extractXmlProlog(cleaned)
        if (prolog.contains("<!DOCTYPE", ignoreCase = true) || prolog.contains("<!ENTITY", ignoreCase = true)) {
            throw IllegalArgumentException("XML DOCTYPE/ENTITY declarations are blocked for security")
        }
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            runCatching { isXIncludeAware = false }
        }
        return try {
            val builder = factory.newDocumentBuilder()
            builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
            builder.parse(InputSource(StringReader(cleaned)))
        } catch (e: Exception) {
            throw IllegalArgumentException("Failed to parse XML: ${e.message}", e)
        }
    }

    private fun extractXmlProlog(xml: String): String {
        var i = 0
        while (i < xml.length) {
            while (i < xml.length && xml[i].isWhitespace()) i++
            if (i >= xml.length) break
            if (xml.startsWith("<?", i)) {
                val end = xml.indexOf("?>", i + 2)
                if (end < 0) return xml
                i = end + 2
            } else if (xml.startsWith("<!--", i)) {
                val end = xml.indexOf("-->", i + 4)
                if (end < 0) return xml
                i = end + 3
            } else if (xml.startsWith("<!", i)) {
                // DOCTYPE or declaration inside prolog — return slice including it so caller rejects
                val end = xml.indexOf('>', i + 2)
                return if (end < 0) xml else xml.substring(0, end + 1)
            } else {
                // Reached root element start tag
                return xml.substring(0, i)
            }
        }
        return xml
    }

    fun extractXmlFeedItems(doc: Document): List<Element> {
        val root = doc.documentElement ?: return emptyList()
        val rootLocal = localNameOf(root)
        if (rootLocal.equals("feed", ignoreCase = true)) {
            return directChildElements(root).filter { localNameOf(it).equals("entry", ignoreCase = true) }
        }
        val channel = findFirstChild(root, "channel")
        if (channel != null) {
            return directChildElements(channel).filter { localNameOf(it).equals("item", ignoreCase = true) }
        }
        val items = findDescendants(root, "item")
        return if (items.isNotEmpty()) items else findDescendants(root, "entry")
    }

    private fun extractJsonFeedItems(root: Any?): List<Any?> {
        if (root is List<*>) return root
        if (root is Map<*, *>) {
            val preferred = listOf("items", "entries", "articles", "results", "data", "posts")
            for (key in preferred) {
                val match = root.entries.firstOrNull { it.key.toString().equals(key, ignoreCase = true) }?.value
                if (match is List<*>) return match
            }
            val firstList = root.values.firstOrNull { it is List<*> } as? List<*>
            if (firstList != null) return firstList
        }
        return emptyList()
    }

    fun evaluateJsonPath(root: Any?, expression: String): String {
        val raw = expression.trim()
        if (raw.isEmpty() || root == null) return ""
        val tokens = tokenizeJsonPath(raw)
        var current: Any? = root
        for (token in tokens) {
            current = when (token) {
                is JsonToken.Key -> (current as? Map<*, *>)?.get(token.name)
                is JsonToken.Index -> (current as? List<*>)?.getOrNull(token.index)
            } ?: return ""
        }
        return formatScalarValue(current)
    }

    private sealed class JsonToken {
        data class Key(val name: String) : JsonToken()
        data class Index(val index: Int) : JsonToken()
    }

    private fun tokenizeJsonPath(expr: String): List<JsonToken> {
        val s = expr.trim().removePrefix("$").removePrefix(".")
        if (s.isEmpty()) return emptyList()
        val out = mutableListOf<JsonToken>()
        var i = 0
        while (i < s.length) {
            when (s[i]) {
                '.' -> i++
                '[' -> {
                    i++
                    while (i < s.length && s[i].isWhitespace()) i++
                    if (i < s.length && (s[i] == '\'' || s[i] == '"')) {
                        val quote = s[i++]
                        val sb = StringBuilder()
                        while (i < s.length && s[i] != quote) {
                            if (s[i] == '\\' && i + 1 < s.length) i++
                            sb.append(s[i++])
                        }
                        if (i < s.length && s[i] == quote) i++
                        while (i < s.length && s[i] != ']') i++
                        if (i < s.length && s[i] == ']') i++
                        out.add(JsonToken.Key(sb.toString()))
                    } else {
                        val start = i
                        while (i < s.length && s[i] != ']') i++
                        val idx = s.substring(start, i).trim().toIntOrNull()
                        if (i < s.length && s[i] == ']') i++
                        if (idx != null) out.add(JsonToken.Index(idx))
                    }
                }
                else -> {
                    val start = i
                    while (i < s.length && s[i] != '.' && s[i] != '[') i++
                    val key = s.substring(start, i).trim()
                    if (key.isNotEmpty()) out.add(JsonToken.Key(key))
                }
            }
        }
        return out
    }

    fun evaluateXPath(contextNode: Node, expression: String, docRoot: Document): String {
        var expr = expression.trim()
        if (expr.isEmpty()) return ""

        // Strip trailing /text() if present
        if (expr.endsWith("/text()")) {
            expr = expr.removeSuffix("/text()")
        }

        val isDescendantStart = expr.startsWith("//")
        val isAbsolute = !isDescendantStart && expr.startsWith("/")

        var currentNodes: List<Node> = when {
            isAbsolute -> listOf(docRoot)
            isDescendantStart -> listOf(docRoot)
            else -> listOf(contextNode)
        }

        val cleaned = when {
            isDescendantStart -> expr.removePrefix("//")
            isAbsolute -> expr.removePrefix("/")
            else -> expr
        }
        val segments = cleaned.split('/').filter { it.isNotEmpty() }

        for ((segIdx, seg) in segments.withIndex()) {
            if (currentNodes.isEmpty()) return ""
            if (seg == ".") continue
            if (seg == "..") {
                currentNodes = currentNodes.mapNotNull { it.parentNode }
                continue
            }
            if (seg.startsWith("@")) {
                val attrName = seg.removePrefix("@").substringAfter(':')
                for (node in currentNodes) {
                    val attrs = node.attributes ?: continue
                    for (i in 0 until attrs.length) {
                        val a = attrs.item(i)
                        if (localNameOf(a).equals(attrName, ignoreCase = true) ||
                            a.nodeName.equals(seg.removePrefix("@"), ignoreCase = true)
                        ) {
                            return stripHtmlAndDecodeEntities(a.nodeValue.orEmpty())
                        }
                    }
                }
                return ""
            }

            val bracketIdx = seg.indexOf('[')
            val rawName = if (bracketIdx >= 0) seg.substring(0, bracketIdx) else seg
            val predicate = if (bracketIdx >= 0 && seg.endsWith("]")) {
                seg.substring(bracketIdx + 1, seg.length - 1).trim()
            } else {
                null
            }
            val targetLocal = rawName.substringAfter(':')
            val nextNodes = mutableListOf<Node>()
            val useDescendant = isDescendantStart && segIdx == 0

            for (node in currentNodes) {
                val candidates: List<Element> = when {
                    useDescendant -> {
                        val base = (node as? Document)?.documentElement ?: (node as? Element)
                        if (base == null) emptyList()
                        else buildList {
                            if (matchesElementName(base, rawName, targetLocal)) add(base)
                            addAll(findDescendants(base, targetLocal, rawName))
                        }
                    }
                    node is Document -> {
                        val rootEl = node.documentElement
                        if (rootEl != null && matchesElementName(rootEl, rawName, targetLocal)) listOf(rootEl)
                        else emptyList()
                    }
                    node is Element -> directChildElements(node).filter { matchesElementName(it, rawName, targetLocal) }
                    else -> emptyList()
                }
                val filtered = applyXmlPredicate(candidates, predicate)
                nextNodes.addAll(filtered)
            }
            currentNodes = nextNodes
        }

        val first = currentNodes.firstOrNull() ?: return ""
        return stripHtmlAndDecodeEntities(first.textContent.orEmpty())
    }

    private fun applyXmlPredicate(candidates: List<Element>, predicate: String?): List<Element> {
        if (predicate.isNullOrBlank()) return candidates
        val oneBased = predicate.toIntOrNull()
        if (oneBased != null) {
            return candidates.getOrNull(oneBased - 1)?.let(::listOf) ?: emptyList()
        }
        // Simple attribute equality predicate e.g. @rel='alternate'
        val eqIdx = predicate.indexOf('=')
        if (predicate.startsWith("@") && eqIdx > 1) {
            val attrName = predicate.substring(1, eqIdx).trim()
            val expected = predicate.substring(eqIdx + 1).trim().trim('\'', '"')
            return candidates.filter { el ->
                val attrs = el.attributes
                var matched = false
                for (i in 0 until attrs.length) {
                    val a = attrs.item(i)
                    if (localNameOf(a).equals(attrName, ignoreCase = true) &&
                        a.nodeValue.equals(expected, ignoreCase = true)
                    ) {
                        matched = true
                        break
                    }
                }
                matched
            }
        }
        return candidates
    }

    private fun matchesElementName(el: Element, rawName: String, targetLocal: String): Boolean {
        if (rawName == "*") return true
        return localNameOf(el).equals(targetLocal, ignoreCase = true) ||
            el.nodeName.equals(rawName, ignoreCase = true)
    }

    fun interpolate(template: String, variables: Map<String, String>): String {
        if (!template.contains("{{")) return template
        return TEMPLATE_VAR_REGEX.replace(template) { match ->
            val key = match.groupValues[1]
            variables[key] ?: ""
        }
    }

    fun evaluateCondition(condition: String, variables: Map<String, String>): Boolean {
        val trimmed = condition.trim()
        if (trimmed.isEmpty() || trimmed.equals("true", ignoreCase = true)) return true
        if (trimmed.equals("false", ignoreCase = true)) return false
        return try {
            ConditionParser(trimmed, variables).parseExpression()
        } catch (_: Exception) {
            false
        }
    }

    fun stripHtmlAndDecodeEntities(raw: String): String {
        if (raw.isEmpty()) return ""
        var text = HTML_TAG_REGEX.replace(raw, " ")
        text = text
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&rsquo;", "'")
            .replace("&lsquo;", "'")
            .replace("&rdquo;", "\"")
            .replace("&ldquo;", "\"")
            .replace("&mdash;", "-")
            .replace("&ndash;", "-")
            .replace("&hellip;", "...")
        text = NUMERIC_ENTITY_DEC.replace(text) { m ->
            m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: ""
        }
        text = NUMERIC_ENTITY_HEX.replace(text) { m ->
            m.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: ""
        }
        return WHITESPACE_REGEX.replace(text, " ").trim()
    }

    fun renderManifest(
        manifest: WebTileManifest,
        fetchedBodies: List<String>,
        tileId: UUID,
        iconAliasToSlot: Map<String, Int>,
        previousFingerprints: List<String>,
        baselineSeeded: Boolean
    ): WebTileRenderOutput {
        val layoutsInUse = manifest.pages.mapNotNull { WebTileLayout.fromManifestName(it.layout) }
        val layoutSlots = if (layoutsInUse.isNotEmpty()) WebTileLayout.assignLayoutSlots(layoutsInUse) else emptyMap()

        // 1. Evaluate global (Simple + Feed header) variables and extract repeating feed items
        val globalVars = LinkedHashMap<String, String>()
        val feedItemVarMaps = mutableListOf<Map<String, String>>()

        manifest.resources.forEachIndexed { idx, res ->
            val body = fetchedBodies.getOrNull(idx)
            if (body.isNullOrBlank()) return@forEachIndexed
            val format = detectFormat(body)
            when (format) {
                WebTileContentFormat.JSON -> {
                    val root = WebTileJson.parse(body)
                    if (res.style == WebTileResourceStyle.FEED) {
                        val items = extractJsonFeedItems(root).take(WebTileManifest.MAX_PAGES)
                        if (items.isEmpty()) {
                            for ((varName, expr) in res.content) {
                                globalVars[varName] = evaluateJsonPath(root, expr)
                            }
                        } else {
                            items.forEachIndexed { itemIdx, item ->
                                val itemMap = LinkedHashMap<String, String>()
                                for ((varName, expr) in res.content) {
                                    val resolved = if (expr.trim().startsWith("$")) {
                                        evaluateJsonPath(root, expr)
                                    } else {
                                        val fromItem = evaluateJsonPath(item, expr)
                                        fromItem.ifEmpty { evaluateJsonPath(root, expr) }
                                    }
                                    itemMap[varName] = resolved
                                    if (itemIdx == 0 && varName !in globalVars) globalVars[varName] = resolved
                                }
                                feedItemVarMaps.add(itemMap)
                            }
                        }
                    } else {
                        for ((varName, expr) in res.content) {
                            globalVars[varName] = evaluateJsonPath(root, expr)
                        }
                    }
                }
                WebTileContentFormat.XML -> {
                    val doc = parseXmlSecure(body)
                    if (res.style == WebTileResourceStyle.FEED) {
                        val items = extractXmlFeedItems(doc).take(WebTileManifest.MAX_PAGES)
                        if (items.isEmpty()) {
                            for ((varName, expr) in res.content) {
                                globalVars[varName] = evaluateXPath(doc.documentElement, expr, doc)
                            }
                        } else {
                            items.forEachIndexed { itemIdx, itemEl ->
                                val itemMap = LinkedHashMap<String, String>()
                                for ((varName, expr) in res.content) {
                                    val resolved = evaluateXPath(itemEl, expr, doc)
                                    itemMap[varName] = resolved
                                    if (itemIdx == 0 && varName !in globalVars) globalVars[varName] = resolved
                                }
                                feedItemVarMaps.add(itemMap)
                            }
                        }
                    } else {
                        val rootEl = doc.documentElement
                        if (rootEl != null) {
                            for ((varName, expr) in res.content) {
                                globalVars[varName] = evaluateXPath(rootEl, expr, doc)
                            }
                        }
                    }
                }
            }
        }

        // 2. Render pages (Feed style iterates items across templates; Simple style evaluates page templates once)
        val renderedPages = mutableListOf<RenderedWebTilePage>()
        val evaluationScopes = if (feedItemVarMaps.isNotEmpty()) {
            feedItemVarMaps.map { itemVars -> globalVars + itemVars }
        } else {
            listOf(globalVars)
        }

        for (scopeVars in evaluationScopes) {
            manifest.pages.forEachIndexed { templateIdx, pageDef ->
                if (renderedPages.size >= WebTileManifest.MAX_PAGES) return@forEachIndexed
                val layout = WebTileLayout.fromManifestName(pageDef.layout) ?: return@forEachIndexed
                if (!evaluateCondition(pageDef.condition, scopeVars)) return@forEachIndexed
                val layoutIndex = layoutSlots[layout] ?: return@forEachIndexed

                val elements = mutableListOf<BandTileInstaller.PageElement>()
                val previewTexts = LinkedHashMap<Int, String>()
                val previewIcons = LinkedHashMap<Int, String>()

                for (tb in pageDef.textBindings) {
                    val slot = layout.slotForElementId(tb.elementId) ?: continue
                    val rawValue = interpolate(tb.value, scopeVars).trim()
                    if (rawValue.isEmpty()) continue
                    val maxLen = if (slot.kind == WebTileSlotKind.WRAPPED_TEXT) {
                        MAX_WRAPPED_TEXT_ELEMENT_CHARS
                    } else {
                        MAX_TEXT_ELEMENT_CHARS
                    }
                    val value = if (rawValue.length > maxLen) {
                        rawValue.take(maxLen - 1).trimEnd() + "…"
                    } else {
                        rawValue
                    }
                    previewTexts[tb.elementId] = value
                    when (slot.kind) {
                        WebTileSlotKind.WRAPPED_TEXT ->
                            elements.add(BandTileInstaller.PageElement.WrappedText(tb.elementId.toShort(), value))
                        WebTileSlotKind.TEXT ->
                            elements.add(BandTileInstaller.PageElement.Text(tb.elementId.toShort(), value))
                        WebTileSlotKind.ICON -> Unit
                    }
                }

                // Auto-populate divider "|" (element 13) on SingleMetricWithSecondary when both 11 & 12 are present
                if (layout == WebTileLayout.SINGLE_METRIC_WITH_SECONDARY &&
                    !previewTexts.containsKey(13) &&
                    !previewTexts[11].isNullOrBlank() &&
                    !previewTexts[12].isNullOrBlank()
                ) {
                    previewTexts[13] = "|"
                    elements.add(BandTileInstaller.PageElement.Text(13.toShort(), "|"))
                }

                for (ib in pageDef.iconBindings) {
                    val slot = layout.slotForElementId(ib.elementId)
                    if (slot?.kind != WebTileSlotKind.ICON) continue
                    val matchedIcon = ib.conditions.firstOrNull { evaluateCondition(it.condition, scopeVars) }?.icon
                        ?: continue
                    previewIcons[ib.elementId] = matchedIcon
                    val slotIdx = iconAliasToSlot[matchedIcon] ?: 0
                    elements.add(BandTileInstaller.PageElement.Icon(ib.elementId.toShort(), slotIdx.toShort()))
                }

                val pageIdx = renderedPages.size
                val pageId = UUID.nameUUIDFromBytes("$tileId:page:$pageIdx".toByteArray(Charsets.UTF_8))
                renderedPages.add(
                    RenderedWebTilePage(
                        pageId = pageId,
                        layout = layout,
                        layoutIndex = layoutIndex,
                        elements = elements,
                        previewTexts = previewTexts,
                        previewIcons = previewIcons,
                        templateIndex = templateIdx
                    )
                )
            }
            if (renderedPages.size >= WebTileManifest.MAX_PAGES) break
        }

        // 3. Always evaluate conditional notifications (independent of page content hash)
        val knownFingerprints = LinkedHashSet(previousFingerprints)
        val triggered = mutableListOf<RenderedWebTileNotification>()

        for (scopeVars in evaluationScopes) {
            for (rule in manifest.notifications) {
                if (!evaluateCondition(rule.condition, scopeVars)) continue
                val title = interpolate(rule.title, scopeVars).trim()
                val body = interpolate(rule.body, scopeVars).trim()
                if (title.isEmpty() && body.isEmpty()) continue
                val fp = sha256Hex("$title\n$body")
                if (fp !in knownFingerprints) {
                    knownFingerprints.add(fp)
                    if (baselineSeeded) {
                        triggered.add(RenderedWebTileNotification(title = title, body = body, fingerprint = fp))
                    }
                }
            }
        }

        // 4. Compute deterministic page content hash
        val hashInput = buildString {
            renderedPages.forEach { p ->
                append(p.layout.manifestName).append('|').append(p.layoutIndex).append('|')
                p.previewTexts.entries.sortedBy { it.key }.forEach { (k, v) ->
                    append(k).append('=').append(v).append(';')
                }
                p.previewIcons.entries.sortedBy { it.key }.forEach { (k, v) ->
                    append('i').append(k).append('=').append(v).append(';')
                }
                append('\n')
            }
        }

        return WebTileRenderOutput(
            pages = renderedPages,
            contentHash = sha256Hex(hashInput),
            newlyTriggeredNotifications = triggered,
            updatedFingerprints = knownFingerprints.toList().takeLast(MAX_FINGERPRINTS),
            seededBaseline = true
        )
    }

    private fun formatScalarValue(value: Any?): String = when (value) {
        null -> ""
        is Double -> {
            if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
        }
        is String -> stripHtmlAndDecodeEntities(value)
        else -> value.toString()
    }

    private fun localNameOf(node: Node): String =
        node.localName ?: node.nodeName.substringAfter(':')

    private fun directChildElements(parent: Node): List<Element> {
        val out = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child is Element) out.add(child)
        }
        return out
    }

    private fun findFirstChild(parent: Node, localName: String): Element? =
        directChildElements(parent).firstOrNull { localNameOf(it).equals(localName, ignoreCase = true) }

    private fun findDescendants(root: Element, targetLocal: String, rawName: String = targetLocal): List<Element> {
        val out = mutableListOf<Element>()
        fun walk(el: Element) {
            for (child in directChildElements(el)) {
                if (matchesElementName(child, rawName, targetLocal)) out.add(child)
                walk(child)
            }
        }
        walk(root)
        return out
    }

    private fun sha256Hex(text: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /**
     * Recursive-descent condition evaluator supporting:
     *   true / false, ==, !=, <, <=, >, >=, contains, !contains, &&, ||, !, ( ... )
     */
    private class ConditionParser(
        private val input: String,
        private val variables: Map<String, String>
    ) {
        private var pos = 0

        fun parseExpression(): Boolean = parseOr()

        private fun skipWs() {
            while (pos < input.length && input[pos].isWhitespace()) pos++
        }

        private fun parseOr(): Boolean {
            var left = parseAnd()
            while (true) {
                skipWs()
                if (input.startsWith("||", pos)) {
                    pos += 2
                    val right = parseAnd()
                    left = left || right
                } else {
                    return left
                }
            }
        }

        private fun parseAnd(): Boolean {
            var left = parseUnary()
            while (true) {
                skipWs()
                if (input.startsWith("&&", pos)) {
                    pos += 2
                    val right = parseUnary()
                    left = left && right
                } else {
                    return left
                }
            }
        }

        private fun parseUnary(): Boolean {
            skipWs()
            if (pos < input.length && input[pos] == '!' && !input.startsWith("!=", pos) && !input.startsWith("!contains", pos, ignoreCase = true)) {
                pos++
                return !parseUnary()
            }
            return parsePrimary()
        }

        private fun parsePrimary(): Boolean {
            skipWs()
            if (pos < input.length && input[pos] == '(') {
                pos++
                val value = parseOr()
                skipWs()
                if (pos < input.length && input[pos] == ')') pos++
                return value
            }

            val left = readOperand()
            skipWs()
            val op = readOperator() ?: return when {
                left.equals("true", ignoreCase = true) -> true
                left.equals("false", ignoreCase = true) -> false
                else -> left.isNotEmpty()
            }
            val right = readOperand()
            return compare(left, op, right)
        }

        private fun readOperator(): String? {
            skipWs()
            val ops = listOf("==", "!=", "<=", ">=", "<", ">", "!contains", "contains")
            for (op in ops) {
                if (input.startsWith(op, pos, ignoreCase = true)) {
                    // For word operators ensure word boundary after
                    if (op.last().isLetter()) {
                        val after = pos + op.length
                        if (after < input.length && input[after].isLetterOrDigit()) continue
                    }
                    pos += op.length
                    return op.lowercase()
                }
            }
            return null
        }

        private fun readOperand(): String {
            skipWs()
            if (pos >= input.length) return ""
            val c = input[pos]
            if (c == '"' || c == '\'') {
                val quote = input[pos++]
                val sb = StringBuilder()
                while (pos < input.length && input[pos] != quote) {
                    if (input[pos] == '\\' && pos + 1 < input.length) pos++
                    sb.append(input[pos++])
                }
                if (pos < input.length && input[pos] == quote) pos++
                return interpolate(sb.toString(), variables)
            }
            if (input.startsWith("{{", pos)) {
                val end = input.indexOf("}}", pos + 2)
                if (end >= 0) {
                    val token = input.substring(pos, end + 2)
                    pos = end + 2
                    return interpolate(token, variables)
                }
            }
            val start = pos
            while (pos < input.length && !input[pos].isWhitespace() &&
                input[pos] !in charArrayOf(')', '(', '=', '!', '<', '>', '&', '|')
            ) {
                pos++
            }
            return interpolate(input.substring(start, pos), variables)
        }

        private fun compare(left: String, op: String, right: String): Boolean {
            val lNum = left.trim().toDoubleOrNull()
            val rNum = right.trim().toDoubleOrNull()
            return when (op) {
                "==" -> if (lNum != null && rNum != null) lNum == rNum else left.equals(right, ignoreCase = true)
                "!=" -> if (lNum != null && rNum != null) lNum != rNum else !left.equals(right, ignoreCase = true)
                "<" -> if (lNum != null && rNum != null) lNum < rNum else left.compareTo(right, ignoreCase = true) < 0
                "<=" -> if (lNum != null && rNum != null) lNum <= rNum else left.compareTo(right, ignoreCase = true) <= 0
                ">" -> if (lNum != null && rNum != null) lNum > rNum else left.compareTo(right, ignoreCase = true) > 0
                ">=" -> if (lNum != null && rNum != null) lNum >= rNum else left.compareTo(right, ignoreCase = true) >= 0
                "contains" -> left.contains(right, ignoreCase = true)
                "!contains" -> !left.contains(right, ignoreCase = true)
                else -> false
            }
        }
    }
}
