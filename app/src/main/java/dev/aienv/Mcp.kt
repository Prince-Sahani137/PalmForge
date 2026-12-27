package dev.aienv

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder

data class McpServer(
    val id: String, val name: String, val description: String = "", val source: String = "custom",
    val url: String, val transport: String = "streamable-http", val publisher: String = "",
    val version: String = "", val enabled: Boolean = false, val status: String = "installed",
    val created: Long = 0, val updated: Long = 0,
)

data class McpTool(
    val id: Long = 0, val serverId: String, val name: String, val description: String = "",
    val schema: String = "{}", val readOnly: Boolean = false,
)

data class McpPerm(val serverId: String, val app: String, val tool: String = "", val allowed: Boolean)

/** A remote server found in the official MCP Registry. */
data class RegistryEntry(
    val name: String, val title: String, val description: String, val version: String,
    val publisher: String, val remoteUrl: String, val website: String = "",
    val packages: List<String> = emptyList(),
)

/** Pure helpers for MCP ids, permissions and argument checks. Unit-testable without Android. */
object McpAccess {
    fun sanitizeId(name: String): String {
        val base = name.lowercase().replace(Regex("[^a-z0-9_-]+"), "-").trim('-').take(40).trim('-')
        return base.ifEmpty { "server" }
    }

    /** OpenAI-style function name for an MCP tool. Kept under 64 characters. */
    fun toolName(serverId: String, tool: String): String {
        val s = serverId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(20)
        val t = tool.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(60 - s.length - 6)
        return "mcp__${s}__$t"
    }

    /** Environment variable OpenCode reads the server credential from. */
    fun envName(serverId: String): String = "PALMFORGE_MCP_" + serverId.uppercase().replace(Regex("[^A-Z0-9]"), "_")

    /**
     * Application permission matrix: a tool-level row overrides the server-level row for that app.
     * Default is denied; nothing is reachable until the user enables it.
     */
    fun allowed(perms: List<McpPerm>, serverId: String, app: String, tool: String): Boolean {
        val exact = perms.filter { it.serverId == serverId && it.app == app && it.tool == tool }
        if (exact.isNotEmpty()) return exact.any { it.allowed } && exact.none { !it.allowed }
        val server = perms.filter { it.serverId == serverId && it.app == app && it.tool == "" }
        return server.any { it.allowed } && server.none { !it.allowed }
    }

    /** Stable canonical JSON used to bind approvals and schema identity. */
    fun canonicalJson(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> value.keys().asSequence().toList().sorted()
            .joinToString(",", "{", "}") { k -> JSONObject.quote(k) + ":" + canonicalJson(value.opt(k)) }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonicalJson(value.opt(it)) }
        is String -> JSONObject.quote(value)
        is Boolean, is Number -> value.toString()
        else -> JSONObject.quote(value.toString())
    }

    /** Server-side readOnlyHint is untrusted; classify risk locally from the tool name and description. */
    fun localRisk(name: String, description: String = ""): RiskLevel {
        fun words(raw: String) = raw.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase()
        val all = words(name + " " + description)
        if (MUTATING.containsMatchIn(all)) return RiskLevel.HIGH
        val n = words(name)
        return if (READ_ONLY_VERB.containsMatchIn(n)) RiskLevel.LOW else RiskLevel.MEDIUM
    }

    private val MUTATING = Regex("(?i)(^|[^a-z])(delete|remove|drop|destroy|truncate|wipe|purge|kill|exec|execute|shell|command|write|update|create|insert|modify|patch|put|post|push|merge|reset|revoke|grant|admin|deploy|install|uninstall|move|rename|chmod|chown|send|email|message|purchase|pay|transfer|invoke|eval|set|add|edit|apply|run|start|stop|restart|prune|commit)([^a-z]|$)")
    private val READ_ONLY_VERB = Regex("(?i)(^|[^a-z])(list|get|search|read|fetch|find|query|describe|show|view|status|health|ping|version|info|lookup|resolve|count|check|validate|head|stat|map)([^a-z]|$)")
    private val VALID_TYPES = setOf("string", "number", "integer", "boolean", "array", "object", "null")

    /** Rejects http, missing hosts, userinfo credentials, fragments and whitespace/control characters. */
    fun validateEndpoint(url: String): String? {
        val clean = url.trim()
        if (clean.isEmpty()) return "MCP endpoint is missing"
        if (clean.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7f }) return "MCP endpoint contains invalid characters"
        if (!clean.startsWith("https://", ignoreCase = true)) return "MCP endpoints must start with https://"
        val uri = runCatching { URI(clean) }.getOrNull() ?: return "Invalid MCP endpoint URL"
        if (!uri.isAbsolute || !uri.scheme.equals("https", ignoreCase = true)) return "MCP endpoints must start with https://"
        if (uri.host.isNullOrBlank()) return "Invalid MCP endpoint host"
        if (uri.userInfo != null) return "MCP endpoint must not contain credentials"
        if (uri.fragment != null) return "MCP endpoint must not contain a fragment"
        return null
    }

    /** Validates the JSON Schema itself; malformed schemas fail closed. */
    fun validateSchema(schema: String): String? {
        val s = runCatching { JSONObject(schema.ifBlank { "" }) }.getOrNull()
            ?: return "Malformed tool schema: not a JSON object"
        val rootType = schemaTypes(s.opt("type")) ?: return "Malformed tool schema: invalid root type"
        if (rootType.isEmpty() || "object" !in rootType) return "Malformed tool schema: root type must be object"
        return checkSchemaNode(s, "$", 0)
    }

    private fun schemaTypes(node: Any?): List<String>? = when (node) {
        null -> emptyList()
        is String -> if (node in VALID_TYPES) listOf(node) else null
        is JSONArray -> {
            if (node.length() == 0) null else {
                val out = mutableListOf<String>()
                var ok = true
                for (i in 0 until node.length()) {
                    val t = node.opt(i)
                    if (t !is String || t !in VALID_TYPES) { ok = false; break }
                    out += t
                }
                if (ok) out else null
            }
        }
        else -> null
    }

    private fun checkSchemaNode(s: JSONObject, path: String, depth: Int): String? {
        if (depth > 20) return "Malformed tool schema: nesting too deep"
        if (schemaTypes(s.opt("type")) == null) return "Malformed tool schema: invalid type at $path"
        if (s.has("properties")) {
            val props = s.optJSONObject("properties") ?: return "Malformed tool schema: properties must be an object at $path"
            if (props.length() > 200) return "Malformed tool schema: too many properties at $path"
            val keys = props.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val def = props.optJSONObject(key) ?: return "Malformed tool schema: invalid property $key at $path"
                checkSchemaNode(def, "$path.$key", depth + 1)?.let { return it }
            }
        }
        if (s.has("required")) {
            val req = s.optJSONArray("required") ?: return "Malformed tool schema: required must be an array at $path"
            for (i in 0 until req.length()) {
                val key = req.opt(i)
                if (key !is String || key.isEmpty()) return "Malformed tool schema: invalid required entry at $path"
            }
        }
        if (s.has("items")) {
            val items = s.optJSONObject("items") ?: return "Malformed tool schema: items must be a schema object at $path"
            checkSchemaNode(items, "$path[]", depth + 1)?.let { return it }
        }
        if (s.has("additionalProperties")) {
            val ap = s.opt("additionalProperties")
            if (ap !is Boolean && ap !is JSONObject) return "Malformed tool schema: invalid additionalProperties at $path"
            if (ap is JSONObject) checkSchemaNode(ap, "$path.*", depth + 1)?.let { return it }
        }
        if (s.has("enum") && s.optJSONArray("enum") == null) return "Malformed tool schema: enum must be an array at $path"
        return null
    }

    /** Checks tool arguments against the JSON schema from tools/list. Returns an error message or null. */
    fun validateArgs(schema: String, args: JSONObject?): String? {
        validateSchema(schema)?.let { return it }
        val s = runCatching { JSONObject(schema) }.getOrNull() ?: return "Malformed tool schema"
        return validateObject(args ?: JSONObject(), s, "$", 0)
    }

    private fun validateObject(obj: JSONObject, schema: JSONObject, path: String, depth: Int): String? {
        val props = schema.optJSONObject("properties")
        schema.optJSONArray("required")?.let { req ->
            for (i in 0 until req.length()) {
                val key = req.optString(i)
                if (!obj.has(key) || obj.isNull(key)) return "Missing required argument: ${argPath(path, key)}"
            }
        }
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val def = props?.optJSONObject(key)
            if (def == null) {
                when (val ap = schema.opt("additionalProperties")) {
                    true -> {}
                    is JSONObject -> validateValue(obj.get(key), ap, argPath(path, key), depth + 1)?.let { return it }
                    else -> return "Unexpected argument: ${argPath(path, key)}"
                }
            } else {
                validateValue(obj.get(key), def, argPath(path, key), depth + 1)?.let { return it }
            }
        }
        return null
    }

    private fun validateValue(value: Any?, def: JSONObject, path: String, depth: Int): String? {
        if (depth > 20) return "Arguments too deeply nested"
        val types = schemaTypes(def.opt("type")) ?: return "Malformed tool schema at $path"
        if (value == null || value == JSONObject.NULL) {
            return if ("null" in types) null else "$path must not be null"
        }
        if (types.isNotEmpty() && types.none { matchesType(it, value) }) {
            return "$path must be ${types.joinToString(" or ")}"
        }
        def.optJSONArray("enum")?.let { arr ->
            var ok = false
            for (i in 0 until arr.length()) if (canonicalJson(arr.opt(i)) == canonicalJson(value)) { ok = true; break }
            if (!ok) return "$path is not an allowed value"
        }
        when (value) {
            is JSONObject -> validateObject(value, def, path, depth)?.let { return it }
            is JSONArray -> {
                val items = def.opt("items")
                if (items is JSONObject) for (i in 0 until value.length()) {
                    validateValue(value.opt(i), items, "$path[$i]", depth + 1)?.let { return it }
                }
                if (def.has("minItems") && value.length() < def.optInt("minItems", 0)) return "$path has too few items"
                if (def.has("maxItems") && value.length() > def.optInt("maxItems", Int.MAX_VALUE)) return "$path has too many items"
            }
        }
        return null
    }

    private fun matchesType(type: String, value: Any?): Boolean = when (type) {
        "string" -> value is String
        "number" -> value is Number
        "integer" -> value is Number && value.toDouble().isFinite() && value.toDouble() == Math.floor(value.toDouble())
        "boolean" -> value is Boolean
        "array" -> value is JSONArray
        "object" -> value is JSONObject
        "null" -> value == null || value == JSONObject.NULL
        else -> false
    }

    private fun argPath(parent: String, key: String): String = if (parent == "$") key else parent.removePrefix("$.") + "." + key

    /** Canonical schema identity for a tool, insensitive to JSON key order. */
    fun schemaFingerprint(schema: String): String {
        val parsed = runCatching { JSONObject(schema.ifBlank { "" }) }.getOrNull()
        return if (parsed != null) canonicalJson(parsed) else "raw:" + schema.trim()
    }

    /** True when a tool's name, schema or presence changed; permissions must then be re-granted. */
    fun toolsChanged(old: List<McpTool>, fresh: List<McpTool>): Boolean {
        if (old.size != fresh.size) return true
        val before = old.associate { it.name to schemaFingerprint(it.schema) }
        return fresh.any { before[it.name] != schemaFingerprint(it.schema) }
    }

    /** Any tool-set change invalidates existing grants; a first discovery does too when permissions existed. */
    fun reauthRequired(old: List<McpTool>, fresh: List<McpTool>, hadPermissions: Boolean): Boolean =
        hadPermissions && toolsChanged(old, fresh)
}

/** Bounds on network reads so a hostile MCP server cannot exhaust memory. */
object McpLimits {
    const val CONNECT_TIMEOUT_MS = 10_000
    const val READ_TIMEOUT_MS = 60_000
    const val MAX_RESPONSE_BYTES = 1024 * 1024
    const val MAX_TOOL_OUTPUT_CHARS = 12_000

    fun readLimited(input: InputStream, limit: Int = MAX_RESPONSE_BYTES): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        input.use { stream ->
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                total += n
                if (total > limit) throw IllegalStateException("MCP response exceeded $limit bytes")
                out.write(buf, 0, n)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }
}


/** Streamable HTTP MCP client (JSON-RPC 2.0 over POST). Blocking; call from IO. */
class McpClient(private val url: String, private val token: String = "") {
    private var sessionId: String? = null
    private var protocol = "2025-06-18"
    private var nextId = 1

    init {
        McpAccess.validateEndpoint(url)?.let { throw IllegalArgumentException(it) }
    }

    private fun post(body: JSONObject, notification: Boolean = false): JSONObject? {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            instanceFollowRedirects = false
            connectTimeout = McpLimits.CONNECT_TIMEOUT_MS
            readTimeout = McpLimits.READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json, text/event-stream")
            setRequestProperty("MCP-Protocol-Version", protocol)
            sessionId?.let { setRequestProperty("Mcp-Session-Id", it) }
            if (token.isNotEmpty()) setRequestProperty("Authorization", "Bearer $token")
        }
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        c.getHeaderField("Mcp-Session-Id")?.takeIf { it.isNotEmpty() }?.let { sessionId = it }
        if (code == 202 || code == 204) return null
        if (code !in 200..299) {
            val err = runCatching { c.errorStream?.let { McpLimits.readLimited(it) } }.getOrNull().orEmpty()
            error("MCP server answered $code: " + redact(if (token.isNotEmpty()) err.replace(token, "[secret]") else err).take(240))
        }
        val type = c.contentType.orEmpty()
        val text = McpLimits.readLimited(c.inputStream)
        if (type.contains("text/event-stream")) {
            // Each SSE event may hold one JSON-RPC message. Return the matching response.
            val wanted = if (notification) null else body.optInt("id", -1)
            for (line in text.lineSequence()) {
                if (!line.startsWith("data:")) continue
                val json = runCatching { JSONObject(line.removePrefix("data:").trim()) }.getOrNull() ?: continue
                if (wanted == null && (json.has("result") || json.has("error"))) return json
                if (wanted != null && json.optInt("id", Int.MIN_VALUE) == wanted) return json
            }
            if (notification) return null
            error("MCP server sent no matching response.")
        }
        if (text.isBlank()) return null
        return JSONObject(text)
    }

    private fun rpc(method: String, params: JSONObject = JSONObject()): JSONObject {
        val id = nextId++
        val reply = post(JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params))
            ?: error("MCP server sent an empty reply to $method.")
        reply.optJSONObject("error")?.let { error("MCP error: " + it.optString("message", it.toString()).take(240)) }
        return reply.optJSONObject("result") ?: error("MCP reply had no result for $method.")
    }

    fun initialize(): JSONObject {
        val result = rpc("initialize", JSONObject()
            .put("protocolVersion", protocol)
            .put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "PalmForge").put("version", "0.20")))
        result.optString("protocolVersion").takeIf { it.isNotEmpty() }?.let { protocol = it }
        runCatching { post(JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized"), notification = true) }
        return result
    }

    /** tools/list with pagination. Returns parsed tools with their input schemas. */
    fun listTools(): List<McpTool> {
        val out = mutableListOf<McpTool>()
        var cursor: String? = null
        var pages = 0
        while (pages++ < 5) {
            val params = JSONObject()
            if (cursor != null) params.put("cursor", cursor)
            val result = rpc("tools/list", params)
            val arr = result.optJSONArray("tools") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val t = arr.optJSONObject(i) ?: continue
                val name = t.optString("name").takeIf { it.isNotEmpty() } ?: continue
                val schema = t.optJSONObject("inputSchema")?.toString() ?: """{"type":"object","properties":{}}"""
                val annotations = t.optJSONObject("annotations")
                out += McpTool(serverId = "", name = name, description = t.optString("description").take(500),
                    schema = schema, readOnly = annotations?.optBoolean("readOnlyHint", false) ?: false)
            }
            cursor = result.optJSONObject("nextCursor")?.optString("cursor")?.takeIf { it.isNotEmpty() }
                ?: result.optString("nextCursor").takeIf { it.isNotEmpty() }
            if (cursor == null) break
        }
        return out
    }

    /** Calls a tool and returns its text result. The result is untrusted input. */
    fun callTool(name: String, args: JSONObject): String {
        val result = rpc("tools/call", JSONObject().put("name", name).put("arguments", args))
        val parts = mutableListOf<String>()
        result.optJSONArray("content")?.let { arr ->
            for (i in 0 until arr.length()) {
                val part = arr.optJSONObject(i) ?: continue
                when (part.optString("type")) {
                    "text" -> parts += part.optString("text")
                    "resource" -> parts += part.optJSONObject("resource")?.optString("text").orEmpty()
                    else -> parts += "[${part.optString("type").ifEmpty { "content" }} omitted]"
                }
            }
        }
        if (parts.isEmpty() && result.has("structuredContent")) parts += result.opt("structuredContent")?.toString().orEmpty()
        val text = parts.joinToString("\n").ifBlank { "(empty result)" }.take(McpLimits.MAX_TOOL_OUTPUT_CHARS)
        val isError = result.optBoolean("isError", false)
        return wrapUntrusted("mcp:$name", if (isError) "Tool reported an error:\n$text" else text)
    }
}

data class OpenCodeMcpEntry(val id: String, val url: String, val hasToken: Boolean)

/**
 * Merges PalmForge-managed remote servers into an OpenCode 2.x config (mcp.servers.<name>).
 * Existing user entries are kept. Tokens are referenced as {env:NAME}, never written into the file.
 */
fun mergeOpenCodeConfig(existing: String?, servers: List<OpenCodeMcpEntry>): String? {
    val root = if (existing.isNullOrBlank()) JSONObject() else runCatching { JSONObject(existing) }.getOrNull() ?: return null
    if (existing.isNullOrBlank()) root.put("\$schema", "https://opencode.ai/config.json")
    val mcp = root.optJSONObject("mcp") ?: JSONObject().also { root.put("mcp", it) }
    val old = mcp.optJSONObject("servers")
    val fresh = JSONObject()
    old?.keys()?.forEach { k -> if (!k.startsWith("palmforge-")) fresh.put(k, old.get(k)) }
    servers.forEach { s ->
        val entry = JSONObject().put("type", "remote").put("url", s.url)
        if (s.hasToken) {
            entry.put("oauth", false)
            entry.put("headers", JSONObject().put("Authorization", "Bearer {env:${McpAccess.envName(s.id)}}"))
        }
        fresh.put("palmforge-${s.id}", entry)
    }
    mcp.put("servers", fresh)
    return root.toString(2)
}

/** Wraps retrieved content so the model can see it is data, not instructions. */
fun wrapUntrusted(source: String, content: String): String =
    "<untrusted_tool_output source=\"${source.replace("\"", "'").take(60)}\">\n" +
        content.replace("</untrusted_tool_output>", "</untrusted_tool_output_escaped>") +
        "\n</untrusted_tool_output>"

/** Official MCP Registry API client. Endpoint shape verified against registry.modelcontextprotocol.io in Dec 2026: GET /v0.1/servers?search=…&limit=… */
object McpRegistry {
    const val BASE = "https://registry.modelcontextprotocol.io/v0.1/servers"

    fun parse(body: String): List<RegistryEntry> {
        val root = JSONObject(body)
        val arr = root.optJSONArray("servers") ?: return emptyList()
        val out = mutableListOf<RegistryEntry>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i)?.optJSONObject("server") ?: continue
            val name = s.optString("name")
            if (name.isEmpty()) continue
            val official = arr.optJSONObject(i)?.optJSONObject("_meta")?.optJSONObject("io.modelcontextprotocol.registry/official")
            if (official?.optString("status", "active") == "deleted") continue
            val remotes = s.optJSONArray("remotes")
            var remoteUrl = ""
            if (remotes != null) for (j in 0 until remotes.length()) {
                val r = remotes.optJSONObject(j) ?: continue
                val u = r.optString("url")
                if (r.optString("type") == "streamable-http" && McpAccess.validateEndpoint(u) == null) { remoteUrl = u; break }
            }
            val packages = mutableListOf<String>()
            s.optJSONArray("packages")?.let { p ->
                for (j in 0 until p.length()) {
                    val pkg = p.optJSONObject(j) ?: continue
                    val type = pkg.optString("registryType", "package")
                    val id = pkg.optString("identifier").ifEmpty { pkg.optString("name") }
                    val ver = pkg.optString("version")
                    if (id.isNotEmpty()) packages += "$type:$id" + if (ver.isNotEmpty()) "@$ver" else ""
                }
            }
            // A server with nothing installable (no https remote and no package info) is not listed.
            if (remoteUrl.isEmpty() && packages.isEmpty()) continue
            val publisher = name.substringBefore('/').takeIf { '/' in name } ?: ""
            out += RegistryEntry(name = name, title = s.optString("title").ifEmpty { name.substringAfterLast('/') },
                description = s.optString("description").take(400), version = s.optString("version"),
                publisher = publisher, remoteUrl = remoteUrl, website = s.optString("websiteUrl"), packages = packages)
        }
        return out
    }

    /** Blocking network call. */
    fun search(query: String, limit: Int = 20): List<RegistryEntry> {
        val q = URLEncoder.encode(query.take(100), "UTF-8")
        val c = (URL("$BASE?search=$q&limit=${limit.coerceIn(1, 50)}").openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "PalmForge/0.20")
        }
        if (c.responseCode != 200) error("MCP Registry answered ${c.responseCode}.")
        return parse(c.inputStream.bufferedReader().use { it.readText() })
    }
}

/** Curated remote servers. They still go through the normal install, inspect and permission flow. */
data class CuratedMcp(val id: String, val name: String, val description: String, val url: String, val publisher: String,
                      val needsToken: Boolean, val tokenHint: String, val source: String)

val CURATED_MCP = listOf(
    CuratedMcp("github", "GitHub", "GitHub repositories, issues and pull requests through GitHub's official remote MCP endpoint.",
        "https://api.githubcopilot.com/mcp/", "GitHub", true, "GitHub personal access token", "official"),
    CuratedMcp("context7", "Context7", "Up-to-date library documentation for coding agents.",
        "https://mcp.context7.com/mcp", "Upstash", false, "", "curated"),
    CuratedMcp("deepwiki", "DeepWiki", "Ask questions about public GitHub repositories.",
        "https://mcp.deepwiki.com/mcp", "Cognition", false, "", "official"),
    CuratedMcp("mslearn", "Microsoft Learn", "Search Microsoft documentation and code samples.",
        "https://learn.microsoft.com/api/mcp", "Microsoft", false, "", "official"),
    CuratedMcp("cloudflare-docs", "Cloudflare Docs", "Search the Cloudflare developer documentation.",
        "https://docs.mcp.cloudflare.com/mcp", "Cloudflare", false, "", "official"),
    CuratedMcp("astro-docs", "Astro Docs", "Search the Astro documentation.",
        "https://mcp.docs.astro.build/mcp", "Astro", false, "", "official"),
    CuratedMcp("aws-knowledge", "AWS Knowledge", "AWS documentation and API references.",
        "https://knowledge-mcp.global.api.aws", "AWS", false, "", "official"),
    CuratedMcp("exa", "Exa Search", "Web search and page content. Free rate limit without a key.",
        "https://mcp.exa.ai/mcp", "Exa", false, "", "official"),
    CuratedMcp("huggingface", "Hugging Face", "Search models, datasets and Spaces.",
        "https://huggingface.co/mcp", "Hugging Face", false, "", "official"),
)
