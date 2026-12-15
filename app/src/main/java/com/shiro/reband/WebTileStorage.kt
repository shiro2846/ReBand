package com.shiro.reband

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Pure-Kotlin RFC 8259 JSON parser and serializer used by Web Tiles so both Android runtime
 * and JVM unit tests execute identical code with zero external dependencies and preserved key order.
 */
internal object WebTileJson {

    fun parse(text: String): Any? {
        val parser = Parser(text)
        val value = parser.parseValue()
        parser.skipWhitespace()
        if (!parser.isAtEnd()) {
            throw IllegalArgumentException("Unexpected trailing JSON content at index ${parser.pos}")
        }
        return value
    }

    fun parseObject(text: String): Map<String, Any?> {
        val parsed = parse(text)
        @Suppress("UNCHECKED_CAST")
        return parsed as? Map<String, Any?>
            ?: throw IllegalArgumentException("Expected top-level JSON object")
    }

    fun stringify(value: Any?, indentSpaces: Int = 2): String {
        val sb = StringBuilder()
        writeValue(sb, value, indentSpaces, 0)
        return sb.toString()
    }

    private fun writeValue(sb: StringBuilder, value: Any?, indent: Int, depth: Int) {
        when (value) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (value) "true" else "false")
            is Int, is Long -> sb.append(value.toString())
            is Number -> sb.append(value.toString())
            is String -> writeString(sb, value)
            is Map<*, *> -> {
                if (value.isEmpty()) {
                    sb.append("{}")
                    return
                }
                sb.append("{")
                var first = true
                for ((k, v) in value) {
                    if (!first) sb.append(",")
                    first = false
                    if (indent > 0) {
                        sb.append('\n')
                        repeat((depth + 1) * indent) { sb.append(' ') }
                    }
                    writeString(sb, k.toString())
                    sb.append(if (indent > 0) ": " else ":")
                    writeValue(sb, v, indent, depth + 1)
                }
                if (indent > 0) {
                    sb.append('\n')
                    repeat(depth * indent) { sb.append(' ') }
                }
                sb.append("}")
            }
            is List<*> -> {
                if (value.isEmpty()) {
                    sb.append("[]")
                    return
                }
                sb.append("[")
                value.forEachIndexed { idx, elem ->
                    if (idx > 0) sb.append(",")
                    if (indent > 0) {
                        sb.append('\n')
                        repeat((depth + 1) * indent) { sb.append(' ') }
                    }
                    writeValue(sb, elem, indent, depth + 1)
                }
                if (indent > 0) {
                    sb.append('\n')
                    repeat(depth * indent) { sb.append(' ') }
                }
                sb.append("]")
            }
            else -> writeString(sb, value.toString())
        }
    }

    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c.code < 0x20) {
                    sb.append("\\u%04x".format(c.code))
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
    }

    private class Parser(private val s: String) {
        var pos: Int = 0
        fun isAtEnd(): Boolean = pos >= s.length

        fun skipWhitespace() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= s.length) throw IllegalArgumentException("Unexpected end of JSON")
            return when (val c = s[pos]) {
                '{' -> parseObjectInternal()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected character '$c' at index $pos")
            }
        }

        private fun parseObjectInternal(): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (pos < s.length && s[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (pos >= s.length || s[pos] != '"') {
                    throw IllegalArgumentException("Expected string key at index $pos")
                }
                val key = parseString()
                skipWhitespace()
                if (pos >= s.length || s[pos] != ':') {
                    throw IllegalArgumentException("Expected ':' after key '$key' at index $pos")
                }
                pos++
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                if (pos >= s.length) throw IllegalArgumentException("Unterminated JSON object")
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at index $pos")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (pos < s.length && s[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                if (pos >= s.length) throw IllegalArgumentException("Unterminated JSON array")
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at index $pos")
                }
            }
        }

        private fun parseString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= s.length) throw IllegalArgumentException("Unterminated string escape")
                        when (val esc = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) throw IllegalArgumentException("Incomplete unicode escape")
                                val hex = s.substring(pos, pos + 4)
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun parseLiteral(expected: String, value: Any?): Any? {
            if (!s.startsWith(expected, pos)) {
                throw IllegalArgumentException("Expected '$expected' at index $pos")
            }
            pos += expected.length
            return value
        }

        private fun parseNumber(): Number {
            val start = pos
            if (s[pos] == '-') pos++
            while (pos < s.length && s[pos].isDigit()) pos++
            var isFloat = false
            if (pos < s.length && s[pos] == '.') {
                isFloat = true
                pos++
                while (pos < s.length && s[pos].isDigit()) pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                while (pos < s.length && s[pos].isDigit()) pos++
            }
            val token = s.substring(start, pos)
            return if (isFloat) {
                token.toDoubleOrNull() ?: throw IllegalArgumentException("Invalid number '$token'")
            } else {
                token.toLongOrNull() ?: token.toDoubleOrNull()
                    ?: throw IllegalArgumentException("Invalid number '$token'")
            }
        }
    }
}

/**
 * Persists Web Tiles natively as `.webtile`-compatible directories (`manifest.json` + PNG icons)
 * alongside ReBand-local `meta.json` runtime state (excluded from exported `.webtile` ZIPs).
 */
class WebTileStorage(private val rootDir: File) {

    fun listAll(): List<WebTileRecord> {
        if (!rootDir.exists() || !rootDir.isDirectory) return emptyList()
        val dirs = rootDir.listFiles { f -> f.isDirectory } ?: return emptyList()
        return dirs.mapNotNull { dir ->
            val tileId = try {
                UUID.fromString(dir.name)
            } catch (_: IllegalArgumentException) {
                return@mapNotNull null
            }
            load(tileId)
        }.sortedBy { it.manifest.name.lowercase() }
    }

    fun load(tileId: UUID): WebTileRecord? {
        val dir = tileDir(tileId)
        val manifestFile = File(dir, MANIFEST_FILE)
        if (!manifestFile.exists()) return null
        return try {
            val manifest = parseManifestJson(manifestFile.readText(Charsets.UTF_8))
            val metaFile = File(dir, META_FILE)
            val meta = if (metaFile.exists()) {
                parseMetaJson(metaFile.readText(Charsets.UTF_8), tileId)
            } else {
                WebTileMeta(tileId = tileId)
            }
            WebTileRecord(manifest = manifest, meta = meta, directory = dir)
        } catch (_: Exception) {
            null
        }
    }

    fun save(
        manifest: WebTileManifest,
        meta: WebTileMeta,
        iconFiles: Map<String, ByteArray> = emptyMap()
    ): WebTileRecord {
        val dir = tileDir(meta.tileId)
        if (!dir.exists()) dir.mkdirs()

        val normalizedManifest = manifest.copy(
            refreshIntervalMinutes = manifest.clampedRefreshMinutes()
        )
        File(dir, MANIFEST_FILE).writeText(serializeManifestJson(normalizedManifest), Charsets.UTF_8)
        File(dir, META_FILE).writeText(serializeMetaJson(meta), Charsets.UTF_8)

        for ((rawPath, bytes) in iconFiles) {
            val safePath = sanitizeRelativePath(rawPath)
            val target = File(dir, safePath)
            val canonicalDir = dir.canonicalFile
            val canonicalTarget = target.canonicalFile
            require(canonicalTarget.path.startsWith(canonicalDir.path + File.separator)) {
                "Icon asset path escapes tile directory: $rawPath"
            }
            canonicalTarget.parentFile?.mkdirs()
            canonicalTarget.writeBytes(bytes)
        }

        return WebTileRecord(manifest = normalizedManifest, meta = meta, directory = dir)
    }

    fun saveMeta(meta: WebTileMeta) {
        val dir = tileDir(meta.tileId)
        if (!dir.exists()) return
        File(dir, META_FILE).writeText(serializeMetaJson(meta), Charsets.UTF_8)
    }

    fun delete(tileId: UUID): Boolean {
        val dir = tileDir(tileId)
        return if (dir.exists()) dir.deleteRecursively() else false
    }

    fun readAsset(tileId: UUID, relativePath: String): ByteArray? {
        val dir = tileDir(tileId)
        val safePath = try {
            sanitizeRelativePath(relativePath)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val file = File(dir, safePath)
        if (!file.exists() || !file.isFile) return null
        val canonicalDir = dir.canonicalFile
        val canonicalTarget = file.canonicalFile
        if (!canonicalTarget.path.startsWith(canonicalDir.path + File.separator)) return null
        return canonicalTarget.readBytes()
    }

    /**
     * Exports a standard Microsoft Band `.webtile` ZIP archive containing `manifest.json`
     * and all referenced icon assets. Never includes local `meta.json` or credentials.
     */
    fun exportZip(tileId: UUID, output: OutputStream) {
        val record = load(tileId) ?: throw IllegalArgumentException("Web tile $tileId not found")
        val dir = record.directory
        ZipOutputStream(output).use { zos ->
            zos.putNextEntry(ZipEntry(MANIFEST_FILE))
            zos.write(serializeManifestJson(record.manifest).toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            val referencedPaths = LinkedHashSet<String>()
            record.manifest.tileIcon.values.forEach { referencedPaths.add(it) }
            record.manifest.badgeIcon.values.forEach { referencedPaths.add(it) }
            record.manifest.icons.values.forEach { referencedPaths.add(it) }

            for (path in referencedPaths) {
                val safePath = try {
                    sanitizeRelativePath(path)
                } catch (_: IllegalArgumentException) {
                    continue
                }
                val file = File(dir, safePath)
                if (file.exists() && file.isFile) {
                    zos.putNextEntry(ZipEntry(safePath))
                    zos.write(file.readBytes())
                    zos.closeEntry()
                }
            }
        }
    }

    private fun tileDir(tileId: UUID): File = File(rootDir, tileId.toString())

    companion object {
        const val MANIFEST_FILE = "manifest.json"
        const val META_FILE = "meta.json"
        const val MAX_ZIP_ENTRIES = 64
        const val MAX_MANIFEST_BYTES = 256 * 1024
        const val MAX_TOTAL_UNZIPPED_BYTES = 5 * 1024 * 1024

        fun sanitizeRelativePath(raw: String): String {
            val normalized = raw.replace('\\', '/').trim().removePrefix("./")
            require(normalized.isNotEmpty()) { "Empty archive path" }
            require(!normalized.startsWith("/")) { "Absolute path rejected: $raw" }
            val segments = normalized.split('/')
            require(segments.none { it.isEmpty() || it == "." || it == ".." }) {
                "Path traversal rejected: $raw"
            }
            return segments.joinToString("/")
        }

        fun importZip(input: InputStream): WebTileImportResult {
            val extracted = LinkedHashMap<String, ByteArray>()
            var entryCount = 0
            var totalBytes = 0L

            ZipInputStream(input).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    entryCount++
                    require(entryCount <= MAX_ZIP_ENTRIES) {
                        "Archive exceeds maximum of $MAX_ZIP_ENTRIES entries"
                    }
                    if (!entry.isDirectory) {
                        val safePath = sanitizeRelativePath(entry.name)
                        val bos = ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        while (true) {
                            val read = zis.read(buf)
                            if (read <= 0) break
                            totalBytes += read
                            require(totalBytes <= MAX_TOTAL_UNZIPPED_BYTES) {
                                "Archive exceeds maximum uncompressed size of ${MAX_TOTAL_UNZIPPED_BYTES / (1024 * 1024)} MB"
                            }
                            if (safePath.equals(MANIFEST_FILE, ignoreCase = true)) {
                                require(bos.size() + read <= MAX_MANIFEST_BYTES) {
                                    "manifest.json exceeds ${MAX_MANIFEST_BYTES / 1024} KB limit"
                                }
                            }
                            bos.write(buf, 0, read)
                        }
                        extracted[safePath] = bos.toByteArray()
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            val manifestEntry = extracted.entries.firstOrNull {
                it.key.equals(MANIFEST_FILE, ignoreCase = true)
            } ?: throw IllegalArgumentException("Archive is missing $MANIFEST_FILE")

            val manifest = parseManifestJson(manifestEntry.value.toString(Charsets.UTF_8))
            val filesWithoutManifest = LinkedHashMap<String, ByteArray>()
            for ((k, v) in extracted) {
                if (!k.equals(MANIFEST_FILE, ignoreCase = true) && !k.equals(META_FILE, ignoreCase = true)) {
                    filesWithoutManifest[k] = v
                }
            }

            val warnings = mutableListOf<String>()
            fun hasFile(path: String?): Boolean {
                if (path.isNullOrBlank()) return false
                val cleaned = try {
                    sanitizeRelativePath(path)
                } catch (_: IllegalArgumentException) {
                    return false
                }
                return filesWithoutManifest.keys.any { it.equals(cleaned, ignoreCase = true) }
            }

            val mainIconPath = manifest.primaryTileIconPath()
            if (mainIconPath == null || !hasFile(mainIconPath)) {
                warnings.add("Main tile icon ($mainIconPath) not found in archive — a default icon will be used.")
            }
            val badgePath = manifest.primaryBadgeIconPath()
            if (badgePath != null && !hasFile(badgePath)) {
                warnings.add("Badge icon ($badgePath) missing — main icon will be scaled automatically.")
            }
            for ((alias, path) in manifest.icons) {
                if (!hasFile(path)) {
                    warnings.add("Page icon '$alias' ($path) missing from archive.")
                }
            }
            if (manifest.resources.any { it.url.trim().startsWith("http://", ignoreCase = true) }) {
                warnings.add("Uses a legacy plain HTTP URL — you can update it to HTTPS in the builder.")
            }
            val unknownLayouts = manifest.pages.map { it.layout }.distinct()
                .filter { WebTileLayout.fromManifestName(it) == null }
            if (unknownLayouts.isNotEmpty()) {
                warnings.add("Unsupported layout(s): ${unknownLayouts.joinToString()}.")
            }

            return WebTileImportResult(
                manifest = manifest,
                extractedFiles = filesWithoutManifest,
                warnings = warnings
            )
        }

        fun serializeManifestJson(manifest: WebTileManifest): String {
            val root = LinkedHashMap<String, Any?>()
            root["manifestVersion"] = manifest.manifestVersion
            root["name"] = manifest.name
            if (manifest.description.isNotBlank()) root["description"] = manifest.description
            root["version"] = manifest.version
            root["versionString"] = manifest.versionString
            if (manifest.author.isNotBlank()) root["author"] = manifest.author
            if (manifest.organization.isNotBlank()) root["organization"] = manifest.organization
            if (manifest.contactEmail.isNotBlank()) root["contactEmail"] = manifest.contactEmail
            if (manifest.tileIcon.isNotEmpty()) root["tileIcon"] = LinkedHashMap(manifest.tileIcon)
            if (manifest.badgeIcon.isNotEmpty()) root["badgeIcon"] = LinkedHashMap(manifest.badgeIcon)
            if (manifest.icons.isNotEmpty()) root["icons"] = LinkedHashMap(manifest.icons)
            manifest.tileTheme?.let { t ->
                root["tileTheme"] = linkedMapOf(
                    "base" to t.base,
                    "highlight" to t.highlight,
                    "lowlight" to t.lowlight,
                    "secondary" to t.secondary,
                    "highContrast" to t.highContrast,
                    "muted" to t.muted
                )
            }
            root["refreshIntervalMinutes"] = manifest.clampedRefreshMinutes()
            root["resources"] = manifest.resources.map { res ->
                linkedMapOf(
                    "url" to res.url,
                    "style" to res.style.wireValue,
                    "content" to LinkedHashMap(res.content)
                )
            }
            root["pages"] = manifest.pages.map { page ->
                val pageMap = LinkedHashMap<String, Any?>()
                pageMap["layout"] = page.layout
                pageMap["condition"] = page.condition
                if (page.textBindings.isNotEmpty()) {
                    pageMap["textBindings"] = page.textBindings.map { b ->
                        linkedMapOf("elementId" to b.elementId.toString(), "value" to b.value)
                    }
                }
                if (page.iconBindings.isNotEmpty()) {
                    pageMap["iconBindings"] = page.iconBindings.map { ib ->
                        linkedMapOf(
                            "elementId" to ib.elementId.toString(),
                            "conditions" to ib.conditions.map { c ->
                                linkedMapOf("condition" to c.condition, "icon" to c.icon)
                            }
                        )
                    }
                }
                pageMap
            }
            if (manifest.notifications.isNotEmpty()) {
                root["notifications"] = manifest.notifications.map { n ->
                    linkedMapOf(
                        "condition" to n.condition,
                        "title" to n.title,
                        "body" to n.body
                    )
                }
            }
            return WebTileJson.stringify(root, indentSpaces = 2)
        }

        @Suppress("UNCHECKED_CAST")
        fun parseManifestJson(json: String): WebTileManifest {
            val root = WebTileJson.parseObject(json)
            val name = (root["name"] as? String)?.trim().orEmpty()
            require(name.isNotEmpty()) { "manifest.json is missing required 'name' field" }

            fun asStringMap(value: Any?): Map<String, String> {
                val map = value as? Map<String, Any?> ?: return emptyMap()
                val out = LinkedHashMap<String, String>()
                for ((k, v) in map) {
                    if (v != null) out[k] = v.toString()
                }
                return out
            }

            val tileTheme = (root["tileTheme"] as? Map<String, Any?>)?.let { tm ->
                WebTileTheme(
                    base = tm["base"]?.toString() ?: "#7842CF",
                    highlight = tm["highlight"]?.toString() ?: "#A869F9",
                    lowlight = tm["lowlight"]?.toString() ?: "#6638B0",
                    secondary = tm["secondary"]?.toString() ?: "#904BF2",
                    highContrast = tm["highContrast"]?.toString() ?: "#8A5FCE",
                    muted = tm["muted"]?.toString() ?: "#4B2984"
                )
            }

            val resources = (root["resources"] as? List<Any?>).orEmpty().mapNotNull { item ->
                val obj = item as? Map<String, Any?> ?: return@mapNotNull null
                val url = obj["url"]?.toString()?.trim().orEmpty()
                if (url.isEmpty()) return@mapNotNull null
                WebTileResource(
                    url = url,
                    style = WebTileResourceStyle.fromWireValue(obj["style"]?.toString()),
                    content = asStringMap(obj["content"])
                )
            }

            val pages = (root["pages"] as? List<Any?>).orEmpty().mapNotNull { item ->
                val obj = item as? Map<String, Any?> ?: return@mapNotNull null
                val layout = obj["layout"]?.toString()?.trim().orEmpty()
                if (layout.isEmpty()) return@mapNotNull null
                val condition = obj["condition"]?.toString()?.ifBlank { "true" } ?: "true"
                val textBindings = (obj["textBindings"] as? List<Any?>).orEmpty().mapNotNull { b ->
                    val bObj = b as? Map<String, Any?> ?: return@mapNotNull null
                    val elemId = parseIntFlexible(bObj["elementId"]) ?: return@mapNotNull null
                    WebTileTextBinding(elemId, bObj["value"]?.toString().orEmpty())
                }
                val iconBindings = (obj["iconBindings"] as? List<Any?>).orEmpty().mapNotNull { ib ->
                    val ibObj = ib as? Map<String, Any?> ?: return@mapNotNull null
                    val elemId = parseIntFlexible(ibObj["elementId"]) ?: return@mapNotNull null
                    val conds = (ibObj["conditions"] as? List<Any?>).orEmpty().mapNotNull { c ->
                        val cObj = c as? Map<String, Any?> ?: return@mapNotNull null
                        val icon = cObj["icon"]?.toString().orEmpty()
                        if (icon.isEmpty()) return@mapNotNull null
                        WebTileIconCondition(
                            condition = cObj["condition"]?.toString()?.ifBlank { "true" } ?: "true",
                            icon = icon
                        )
                    }
                    WebTileIconBinding(elemId, conds)
                }
                WebTilePage(
                    layout = layout,
                    condition = condition,
                    textBindings = textBindings,
                    iconBindings = iconBindings
                )
            }

            val notifications = (root["notifications"] as? List<Any?>).orEmpty().mapNotNull { item ->
                val obj = item as? Map<String, Any?> ?: return@mapNotNull null
                WebTileNotificationRule(
                    condition = obj["condition"]?.toString()?.ifBlank { "true" } ?: "true",
                    title = obj["title"]?.toString().orEmpty(),
                    body = obj["body"]?.toString().orEmpty()
                )
            }

            val refresh = parseIntFlexible(root["refreshIntervalMinutes"]) ?: WebTileManifest.DEFAULT_REFRESH_MINUTES

            return WebTileManifest(
                manifestVersion = parseIntFlexible(root["manifestVersion"]) ?: 1,
                name = name,
                description = root["description"]?.toString().orEmpty(),
                version = parseIntFlexible(root["version"]) ?: 1,
                versionString = root["versionString"]?.toString()?.ifBlank { "1.0" } ?: "1.0",
                author = root["author"]?.toString().orEmpty(),
                organization = root["organization"]?.toString().orEmpty(),
                contactEmail = root["contactEmail"]?.toString().orEmpty(),
                tileIcon = asStringMap(root["tileIcon"]),
                badgeIcon = asStringMap(root["badgeIcon"]),
                icons = asStringMap(root["icons"]),
                tileTheme = tileTheme,
                refreshIntervalMinutes = refresh.coerceIn(
                    WebTileManifest.MIN_REFRESH_MINUTES,
                    WebTileManifest.MAX_REFRESH_MINUTES
                ),
                resources = resources,
                pages = pages,
                notifications = notifications
            )
        }

        private fun serializeMetaJson(meta: WebTileMeta): String {
            val root = LinkedHashMap<String, Any?>()
            root["tileId"] = meta.tileId.toString()
            root["enabled"] = meta.enabled
            if (meta.resourceAuth.isNotEmpty()) {
                val authMap = LinkedHashMap<String, Any?>()
                for ((idx, auth) in meta.resourceAuth) {
                    if (!auth.isEmpty()) {
                        authMap[idx.toString()] = linkedMapOf(
                            "basicUser" to auth.basicUser,
                            "basicPassword" to auth.basicPassword,
                            "customHeaders" to LinkedHashMap(auth.customHeaders)
                        )
                    }
                }
                if (authMap.isNotEmpty()) root["resourceAuth"] = authMap
            }
            root["lastSyncMillis"] = meta.lastSyncMillis
            root["lastSyncSuccess"] = meta.lastSyncSuccess
            if (meta.lastError != null) root["lastError"] = meta.lastError
            if (meta.lastContentHash != null) root["lastContentHash"] = meta.lastContentHash
            root["lastPageCount"] = meta.lastPageCount
            root["notificationsBaselineSeeded"] = meta.notificationsBaselineSeeded
            root["lastNotifiedFingerprints"] = meta.lastNotifiedFingerprints.takeLast(32)
            return WebTileJson.stringify(root, indentSpaces = 2)
        }

        @Suppress("UNCHECKED_CAST")
        private fun parseMetaJson(json: String, fallbackTileId: UUID): WebTileMeta {
            val root = WebTileJson.parseObject(json)
            val id = (root["tileId"] as? String)?.let {
                try { UUID.fromString(it) } catch (_: Exception) { null }
            } ?: fallbackTileId

            val authOut = LinkedHashMap<Int, WebTileResourceAuth>()
            val authMap = root["resourceAuth"] as? Map<String, Any?>
            authMap?.forEach { (k, v) ->
                val idx = k.toIntOrNull() ?: return@forEach
                val obj = v as? Map<String, Any?> ?: return@forEach
                val headers = LinkedHashMap<String, String>()
                (obj["customHeaders"] as? Map<String, Any?>)?.forEach { (hk, hv) ->
                    if (hv != null) headers[hk] = hv.toString()
                }
                authOut[idx] = WebTileResourceAuth(
                    basicUser = obj["basicUser"]?.toString().orEmpty(),
                    basicPassword = obj["basicPassword"]?.toString().orEmpty(),
                    customHeaders = headers
                )
            }

            val fingerprints = (root["lastNotifiedFingerprints"] as? List<Any?>)
                .orEmpty()
                .mapNotNull { it?.toString() }
                .takeLast(32)

            return WebTileMeta(
                tileId = id,
                enabled = (root["enabled"] as? Boolean) ?: true,
                resourceAuth = authOut,
                lastSyncMillis = (root["lastSyncMillis"] as? Number)?.toLong() ?: 0L,
                lastSyncSuccess = (root["lastSyncSuccess"] as? Boolean) ?: false,
                lastError = root["lastError"]?.toString(),
                lastContentHash = root["lastContentHash"]?.toString(),
                lastPageCount = parseIntFlexible(root["lastPageCount"]) ?: 0,
                notificationsBaselineSeeded = (root["notificationsBaselineSeeded"] as? Boolean) ?: false,
                lastNotifiedFingerprints = fingerprints
            )
        }

        private fun parseIntFlexible(value: Any?): Int? = when (value) {
            is Number -> value.toInt()
            is String -> value.trim().toIntOrNull()
            else -> null
        }
    }
}
