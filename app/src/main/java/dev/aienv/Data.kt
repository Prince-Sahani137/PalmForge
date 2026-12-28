package dev.aienv

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** API keys encrypted with a non-exportable Android Keystore key, one per provider. */
class Settings(context: Context) {
    private val p = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    var provider: String
        get() = p.getString("provider", "openrouter")!!
        set(v) = p.edit().putString("provider", v).apply()
    var agentSetupSeen: Boolean
        get() = p.getBoolean("agent_setup_seen", false)
        set(v) = p.edit().putBoolean("agent_setup_seen", v).apply()
    var updateCheck: Boolean
        get() = p.getBoolean("update_check", true)
        set(v) = p.edit().putBoolean("update_check", v).apply()
    var model: String
        get() = p.getString("model", "")!!
        set(v) = p.edit().putString("model", v).apply()
    var customUrl: String
        get() = p.getString("custom_url", "")!!
        set(v) = p.edit().putString("custom_url", v).apply()
    /** Exact model chosen from OpenCode's own model menu in Telegram/WhatsApp; empty means derive it from provider/model. */
    var opencodeModel: String
        get() = p.getString("opencode_model", "")!!
        set(v) = p.edit().putString("opencode_model", v).apply()

    /** Approval TTL stored in minutes (1–1440); converted to milliseconds when read. */
    var editorApprovalTtlMinutes: Long
        get() = p.getLong("editor_approval_ttl_min", 2L).coerceIn(1L, 1440L)
        set(v) = p.edit().putLong("editor_approval_ttl_min", v.coerceIn(1L, 1440L)).apply()
    /** Approval TTL in milliseconds; derived from [editorApprovalTtlMinutes]. */
    val editorApprovalTtl: Long
        get() = editorApprovalTtlMinutes * 60_000L

    init {
        // Versions up to 0.6 kept a single URL and key.
        p.getString("key", null)?.let { old ->
            val url = p.getString("url", "https://openrouter.ai/api/v1")!!
            val id = providerIdForUrl(url)
            val e = p.edit().putString("key_$id", old).putString("provider", id).remove("key").remove("url")
            if (id == CUSTOM) e.putString("custom_url", url)
            e.apply()
        }
    }

    fun url(id: String) = if (id == CUSTOM) customUrl else providerFor(id).url
    fun hasKey(id: String) = p.contains("key_$id")
    fun models(id: String): List<String> = p.getString("models_$id", "")!!.split("\n").filter { it.isNotEmpty() }
    fun saveModels(id: String, list: List<String>) = p.edit().putString("models_$id", list.joinToString("\n")).apply()

    /** True when the Keystore key had to be replaced, so old secrets could not be read. */
    @Volatile var recovered = false
        private set

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = runCatching { ks.getKey("api", null) as SecretKey? }.getOrNull()
        if (existing != null) return existing
        // A corrupt or invalidated entry is removed and replaced; values encrypted with it are dropped by callers.
        runCatching { ks.deleteEntry("api") }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("api", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    private fun decrypt(stored: String): String {
        val (iv, data) = stored.split(":").map { Base64.decode(it, Base64.NO_WRAP) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, iv))
        return String(c.doFinal(data))
    }

    private fun encrypt(value: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, secret())
        val enc = { b: ByteArray -> Base64.encodeToString(b, Base64.NO_WRAP) }
        return enc(c.iv) + ":" + enc(c.doFinal(value.toByteArray()))
    }

    /** Reads a secret; corrupt or unreadable entries are removed instead of left behind. */
    private fun readSecret(pref: String): String {
        val stored = p.getString(pref, null) ?: return ""
        return runCatching { decrypt(stored) }.getOrElse {
            p.edit().remove(pref).apply()
            ""
        }
    }

    fun key(id: String): String {
        val v = readSecret("key_$id")
        // A provider whose key cannot be decrypted has to be connected again.
        if (v.isEmpty() && p.contains("key_$id")) p.edit().remove("key_$id").apply()
        return v
    }

    /** An empty value removes the key and the provider's model list. */
    fun setKey(id: String, v: String) {
        if (v.isEmpty()) { p.edit().remove("key_$id").remove("models_$id").apply(); return }
        p.edit().putString("key_$id", encrypt(v)).apply()
    }

    // Scoped vault: git:<host>, mcp:<server>, telegram:bot, whatsapp:token, whatsapp:appsecret, whatsapp:verify
    fun secret(name: String): String = readSecret("sec_$name")
    fun hasSecret(name: String): Boolean = p.contains("sec_$name")
    fun setSecret(name: String, v: String) {
        if (v.isEmpty()) p.edit().remove("sec_$name").apply() else p.edit().putString("sec_$name", encrypt(v)).apply()
    }
    fun removeSecret(name: String) = p.edit().remove("sec_$name").apply()
    fun secretNames(): Set<String> = p.all.keys.filter { it.startsWith("sec_") }.map { it.removePrefix("sec_") }.toSet()

    // Non-secret messaging settings. Tokens, relay secrets and app secrets live in the vault above.
    var telegramEnabled: Boolean
        get() = p.getBoolean("telegram_enabled", false)
        set(v) = p.edit().putBoolean("telegram_enabled", v).apply()
    var telegramOffset: Long
        get() = p.getLong("telegram_offset", 0)
        set(v) = p.edit().putLong("telegram_offset", v).apply()
    var whatsappEnabled: Boolean
        get() = p.getBoolean("whatsapp_enabled", false)
        set(v) = p.edit().putBoolean("whatsapp_enabled", v).apply()
    var whatsappPhoneId: String
        get() = p.getString("whatsapp_phone_id", "")!!
        set(v) = p.edit().putString("whatsapp_phone_id", v.trim()).apply()
    var whatsappRelayUrl: String
        get() = p.getString("whatsapp_relay_url", "")!!
        set(v) = p.edit().putString("whatsapp_relay_url", v.trim()).apply()
    var whatsappCursor: Long
        get() = p.getLong("whatsapp_cursor", 0)
        set(v) = p.edit().putLong("whatsapp_cursor", v).apply()

    /** Emergency credential removal. */
    fun clearSecrets() {
        val e = p.edit()
        p.all.keys.filter { it.startsWith("sec_") || it.startsWith("key_") }.forEach {
            e.remove(it)
            if (it.startsWith("key_")) e.remove("models_" + it.removePrefix("key_"))
        }
        e.apply()
        recovered = true // tells callers the vault was reset on purpose
    }
}

data class Conversation(val id: String, val title: String, val archived: Boolean, val updated: Long = 0, val project: String = "")

private const val CREATE_CONVERSATIONS =
    "CREATE TABLE conversations(id TEXT PRIMARY KEY, title TEXT, created INTEGER, updated INTEGER, archived INTEGER NOT NULL DEFAULT 0)"

// Gives every chat saved by version 1 a row. Messages are not touched.
private const val FILL_CONVERSATIONS =
    "INSERT INTO conversations(id, title, created, updated) SELECT conversation_id, " +
        "(SELECT substr(text, 1, 60) FROM messages f WHERE f.conversation_id = m.conversation_id ORDER BY id LIMIT 1), " +
        "MIN(created), MAX(created) FROM messages m GROUP BY conversation_id"

// Version 3: projects. Existing chats belong to no project.
private val PROJECT_SCHEMA = listOf(
    "ALTER TABLE conversations ADD COLUMN project_id TEXT NOT NULL DEFAULT ''",
    "CREATE TABLE projects(id TEXT PRIMARY KEY, name TEXT NOT NULL, slug TEXT NOT NULL UNIQUE, created INTEGER NOT NULL, updated INTEGER NOT NULL)",
    "CREATE TABLE audit(id INTEGER PRIMARY KEY, project_id TEXT NOT NULL, action TEXT NOT NULL, detail TEXT NOT NULL, created INTEGER NOT NULL)",
)

// Version 4: notes saved with /remember.
private const val CREATE_MEMORIES =
    "CREATE TABLE memories(id INTEGER PRIMARY KEY AUTOINCREMENT, project_id TEXT NOT NULL, text TEXT NOT NULL, created INTEGER NOT NULL)"

// Version 5: shared foundation — project details, permission policies, approvals, jobs, workspaces.
// Only additive changes; existing conversations, messages and keys are kept.
private val V5_SCHEMA = listOf(
    "ALTER TABLE projects ADD COLUMN description TEXT NOT NULL DEFAULT ''",
    "ALTER TABLE projects ADD COLUMN project_type TEXT NOT NULL DEFAULT 'blank'",
    "ALTER TABLE projects ADD COLUMN workspace_kind TEXT NOT NULL DEFAULT 'termux'",
    "ALTER TABLE projects ADD COLUMN directory_uri TEXT NOT NULL DEFAULT ''",
    "ALTER TABLE projects ADD COLUMN git_repository TEXT NOT NULL DEFAULT ''",
    "ALTER TABLE projects ADD COLUMN status TEXT NOT NULL DEFAULT 'active'",
    "ALTER TABLE projects ADD COLUMN archived INTEGER NOT NULL DEFAULT 0",
    "CREATE TABLE permission_policies(id INTEGER PRIMARY KEY AUTOINCREMENT, app TEXT NOT NULL, project_id TEXT NOT NULL DEFAULT '', integration TEXT NOT NULL DEFAULT '', tool TEXT NOT NULL DEFAULT '', category TEXT NOT NULL DEFAULT '', target TEXT NOT NULL DEFAULT '', risk TEXT NOT NULL DEFAULT '', decision TEXT NOT NULL, expires INTEGER NOT NULL DEFAULT 0, created INTEGER NOT NULL)",
    "CREATE TABLE approval_history(id INTEGER PRIMARY KEY AUTOINCREMENT, app TEXT NOT NULL, project_id TEXT NOT NULL DEFAULT '', integration TEXT NOT NULL DEFAULT '', tool TEXT NOT NULL DEFAULT '', category TEXT NOT NULL DEFAULT '', target TEXT NOT NULL DEFAULT '', risk TEXT NOT NULL DEFAULT '', decision TEXT NOT NULL, created INTEGER NOT NULL)",
    "CREATE TABLE runtime_jobs(id TEXT PRIMARY KEY, kind TEXT NOT NULL, title TEXT NOT NULL, project_id TEXT NOT NULL DEFAULT '', status TEXT NOT NULL, progress INTEGER NOT NULL DEFAULT 0, detail TEXT NOT NULL DEFAULT '', created INTEGER NOT NULL, updated INTEGER NOT NULL)",
    "CREATE TABLE project_workspaces(id TEXT PRIMARY KEY, project_id TEXT NOT NULL, kind TEXT NOT NULL, source_uri TEXT NOT NULL DEFAULT '', termux_path TEXT NOT NULL DEFAULT '', last_sync INTEGER NOT NULL DEFAULT 0, snapshot TEXT NOT NULL DEFAULT '')",
)

// Version 6: MCP marketplace and permissions. Additive only.
private val V6_SCHEMA = listOf(
    "CREATE TABLE mcp_servers(id TEXT PRIMARY KEY, name TEXT NOT NULL, description TEXT NOT NULL DEFAULT '', source TEXT NOT NULL DEFAULT 'custom', url TEXT NOT NULL DEFAULT '', transport TEXT NOT NULL DEFAULT 'streamable-http', publisher TEXT NOT NULL DEFAULT '', version TEXT NOT NULL DEFAULT '', enabled INTEGER NOT NULL DEFAULT 0, status TEXT NOT NULL DEFAULT 'installed', created INTEGER NOT NULL, updated INTEGER NOT NULL)",
    "CREATE TABLE mcp_tools(id INTEGER PRIMARY KEY AUTOINCREMENT, server_id TEXT NOT NULL, name TEXT NOT NULL, description TEXT NOT NULL DEFAULT '', schema TEXT NOT NULL DEFAULT '{}', read_only INTEGER NOT NULL DEFAULT 0)",
    "CREATE TABLE mcp_permissions(id INTEGER PRIMARY KEY AUTOINCREMENT, server_id TEXT NOT NULL, app TEXT NOT NULL, tool TEXT NOT NULL DEFAULT '', allowed INTEGER NOT NULL DEFAULT 0)",
    "CREATE TABLE mcp_installations(id INTEGER PRIMARY KEY AUTOINCREMENT, server_id TEXT NOT NULL, version TEXT NOT NULL DEFAULT '', command TEXT NOT NULL DEFAULT '', status TEXT NOT NULL DEFAULT 'installed', created INTEGER NOT NULL)",
    "CREATE UNIQUE INDEX IF NOT EXISTS idx_mcp_tools ON mcp_tools(server_id, name)",
    "CREATE UNIQUE INDEX IF NOT EXISTS idx_mcp_perm ON mcp_permissions(server_id, app, tool)",
)

// Version 7: persistent memory — categories, pinning, sources and an FTS5 search index.
private val V7_SCHEMA = listOf(
    "ALTER TABLE memories ADD COLUMN category TEXT NOT NULL DEFAULT 'fact'",
    "ALTER TABLE memories ADD COLUMN source TEXT NOT NULL DEFAULT 'manual'",
    "ALTER TABLE memories ADD COLUMN updated INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE memories ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0",
)

// FTS5 is used when the device's SQLite has it; otherwise search falls back to LIKE.
private val V7_FTS = listOf(
    "CREATE VIRTUAL TABLE memories_fts USING fts5(text, content='memories', content_rowid='id')",
    "CREATE TRIGGER memories_ai AFTER INSERT ON memories BEGIN INSERT INTO memories_fts(rowid, text) VALUES (new.id, new.text); END",
    "CREATE TRIGGER memories_ad AFTER DELETE ON memories BEGIN INSERT INTO memories_fts(memories_fts, rowid, text) VALUES('delete', old.id, old.text); END",
    "CREATE TRIGGER memories_au AFTER UPDATE OF text ON memories BEGIN INSERT INTO memories_fts(memories_fts, rowid, text) VALUES('delete', old.id, old.text); INSERT INTO memories_fts(rowid, text) VALUES (new.id, new.text); END",
    "INSERT INTO memories_fts(memories_fts) VALUES('rebuild')",
)

// Version 8: messaging gateway — paired peers, conversation links and one-time pairing codes.
private val V8_SCHEMA = listOf(
    "CREATE TABLE messaging_allowlist(channel TEXT NOT NULL, peer_id TEXT NOT NULL, label TEXT NOT NULL DEFAULT '', added INTEGER NOT NULL, PRIMARY KEY(channel, peer_id))",
    "CREATE TABLE messaging_links(channel TEXT NOT NULL, peer_id TEXT NOT NULL, conversation_id TEXT NOT NULL, project_id TEXT NOT NULL DEFAULT '', created INTEGER NOT NULL, updated INTEGER NOT NULL, PRIMARY KEY(channel, peer_id))",
    "CREATE TABLE messaging_pair_codes(id INTEGER PRIMARY KEY AUTOINCREMENT, channel TEXT NOT NULL, code TEXT NOT NULL, expires INTEGER NOT NULL, used INTEGER NOT NULL DEFAULT 0, created INTEGER NOT NULL)",
)

// Version 9: gateway conversations get a " - <channel>" suffix in the chat list.
private val V9_MIGRATION = listOf(
    "UPDATE conversations SET title = COALESCE(title, 'New chat') || ' - ' || " +
        "(SELECT l.channel FROM messaging_links l WHERE l.conversation_id = conversations.id LIMIT 1) " +
        "WHERE EXISTS (SELECT 1 FROM messaging_links l WHERE l.conversation_id = conversations.id) " +
        "AND COALESCE(title, '') NOT LIKE '% - ' || (SELECT l.channel FROM messaging_links l WHERE l.conversation_id = conversations.id LIMIT 1)",
)

// Version 10: record the selected execution environment on job history rows.
private const val V10_SCHEMA =
    "ALTER TABLE runtime_jobs ADD COLUMN target TEXT NOT NULL DEFAULT ''"

class Store(context: Context) : SQLiteOpenHelper(context, "aienv.db", null, 10) {
    private fun setupFts(db: SQLiteDatabase) {
        runCatching { V7_FTS.forEach { db.execSQL(it) } }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE messages(id INTEGER PRIMARY KEY, conversation_id TEXT, role TEXT, text TEXT, model TEXT, created INTEGER)")
        db.execSQL(CREATE_CONVERSATIONS)
        PROJECT_SCHEMA.forEach { db.execSQL(it) }
        db.execSQL(CREATE_MEMORIES)
        V5_SCHEMA.forEach { db.execSQL(it) }
        V6_SCHEMA.forEach { db.execSQL(it) }
        V7_SCHEMA.forEach { db.execSQL(it) }
        V8_SCHEMA.forEach { db.execSQL(it) }
        db.execSQL(V10_SCHEMA)
        setupFts(db)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_messages_conversation ON messages(conversation_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_audit_project ON audit(project_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) { db.execSQL(CREATE_CONVERSATIONS); db.execSQL(FILL_CONVERSATIONS) }
        if (old < 3) PROJECT_SCHEMA.forEach { db.execSQL(it) }
        if (old < 4) db.execSQL(CREATE_MEMORIES)
        if (old < 5) V5_SCHEMA.forEach { db.execSQL(it) }
        if (old < 6) V6_SCHEMA.forEach { db.execSQL(it) }
        if (old < 7) { V7_SCHEMA.forEach { db.execSQL(it) }; setupFts(db) }
        if (old < 8) V8_SCHEMA.forEach { db.execSQL(it) }
        if (old < 9) V9_MIGRATION.forEach { db.execSQL(it) }
        if (old < 10) db.execSQL(V10_SCHEMA)
    }

    var chat = readableDatabase.rawQuery("SELECT conversation_id FROM messages ORDER BY id DESC LIMIT 1", null)
        .use { if (it.moveToFirst()) it.getString(0) else "default" }

    /** The project of the open chat, or "" for none. */
    var project = projectOf(chat)

    fun projectOf(id: String): String = readableDatabase
        .rawQuery("SELECT project_id FROM conversations WHERE id = ?", arrayOf(id))
        .use { if (it.moveToFirst()) it.getString(0) else "" }

    fun projects(): List<Project> = readableDatabase
        .rawQuery("SELECT id, name, slug, description, project_type, workspace_kind, directory_uri, git_repository, status, created, updated, archived FROM projects ORDER BY updated DESC", null).use { c ->
            buildList {
                while (c.moveToNext()) add(Project(
                    c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4),
                    c.getString(5), c.getString(6), c.getString(7), c.getString(8),
                    c.getLong(9), c.getLong(10), c.getInt(11) != 0,
                ))
            }
        }

    fun addProject(p: Project) {
        val now = System.currentTimeMillis()
        writableDatabase.execSQL(
            "INSERT INTO projects(id, name, slug, created, updated, description, project_type, workspace_kind, directory_uri, git_repository, status) VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any>(p.id, p.name, p.slug, now, now, p.description, p.projectType, p.workspaceKind, p.directoryUri, p.gitRepository, p.status))
    }

    fun updateProject(p: Project) {
        val now = System.currentTimeMillis()
        writableDatabase.execSQL(
            "UPDATE projects SET name = ?, description = ?, project_type = ?, workspace_kind = ?, directory_uri = ?, git_repository = ?, status = ?, archived = ?, updated = ? WHERE id = ?",
            arrayOf<Any>(p.name, p.description, p.projectType, p.workspaceKind, p.directoryUri, p.gitRepository, p.status, if (p.archived) 1 else 0, now, p.id))
    }

    fun setProjectArchived(id: String, archived: Boolean) = writableDatabase.execSQL(
        "UPDATE projects SET archived = ?, updated = ? WHERE id = ?",
        arrayOf<Any>(if (archived) 1 else 0, System.currentTimeMillis(), id))

    private val FACT_COLS = "id, project_id, text, category, pinned, source, created, updated"
    private fun android.database.Cursor.fact() = Fact(getLong(0), getString(1), getString(2),
        getString(3) ?: "fact", getInt(4) != 0, getString(5) ?: "manual", getLong(6), getLong(7))

    /** Personal notes plus those of the open chat's project. */
    fun facts(): List<Fact> = readableDatabase
        .rawQuery("SELECT $FACT_COLS FROM memories WHERE project_id = '' OR project_id = ? ORDER BY id", arrayOf(project)).use { c ->
            buildList { while (c.moveToNext()) add(c.fact()) }
        }

    /** Every note across projects, newest first. Used by the Memory screen. */
    fun allMemories(): List<Fact> = readableDatabase
        .rawQuery("SELECT $FACT_COLS FROM memories ORDER BY pinned DESC, updated DESC, id DESC", null).use { c ->
            buildList { while (c.moveToNext()) add(c.fact()) }
        }

    fun remember(text: String, category: String = "fact", source: String = "manual", projectId: String = project) {
        val now = System.currentTimeMillis()
        writableDatabase.execSQL("INSERT INTO memories(project_id, text, created, category, source, updated) VALUES(?, ?, ?, ?, ?, ?)",
            arrayOf<Any>(projectId, text.take(2000), now, category, source, now))
    }

    fun updateMemory(id: Long, text: String, category: String, pinned: Boolean) = writableDatabase.execSQL(
        "UPDATE memories SET text = ?, category = ?, pinned = ?, updated = ? WHERE id = ?",
        arrayOf<Any>(text.take(2000), category, if (pinned) 1 else 0, System.currentTimeMillis(), id)) 

    fun setMemoryPinned(id: Long, pinned: Boolean) = writableDatabase.execSQL(
        "UPDATE memories SET pinned = ?, updated = ? WHERE id = ?",
        arrayOf<Any>(if (pinned) 1 else 0, System.currentTimeMillis(), id))

    fun forget(id: Long) = writableDatabase.delete("memories", "id = ?", arrayOf(id.toString())) > 0

    /**
     * Full-text search using FTS5 when available, falling back to LIKE. Results are scoped to
     * [projectId] plus global notes; an empty [projectId] returns everything.
     */
    fun searchMemories(query: String, projectId: String = ""): List<Fact> {
        val terms = keywords(query)
        if (terms.isEmpty()) return allMemories().filter { projectId.isEmpty() || it.project.isEmpty() || it.project == projectId }
        val match = terms.joinToString(" OR ") { "\"$it\"*" }
        val fts = runCatching {
            readableDatabase.rawQuery(
                "SELECT m.id, m.project_id, m.text, m.category, m.pinned, m.source, m.created, m.updated FROM memories_fts f " +
                "JOIN memories m ON m.id = f.rowid WHERE memories_fts MATCH ? ORDER BY bm25(memories_fts), m.updated DESC LIMIT 80",
                arrayOf(match)).use { c -> buildList { while (c.moveToNext()) add(c.fact()) } }
        }.getOrNull()
        val rows = fts ?: readableDatabase.rawQuery(
            "SELECT $FACT_COLS FROM memories ORDER BY updated DESC", null).use { c ->
            buildList { while (c.moveToNext()) add(c.fact()) }
        }.filter { f -> terms.any { f.text.contains(it, ignoreCase = true) } }
        return rows.filter { projectId.isEmpty() || it.project.isEmpty() || it.project == projectId }
    }

    /** Chats are kept and move out of the project. Its notes are deleted. */
    fun removeProject(id: String) {
        writableDatabase.delete("memories", "project_id = ?", arrayOf(id))
        writableDatabase.execSQL("UPDATE conversations SET project_id = '' WHERE project_id = ?", arrayOf(id))
        writableDatabase.delete("projects", "id = ?", arrayOf(id))
    }

    /** The folder keeps its name, so sessions and paths stay valid. */
    fun renameProject(id: String, name: String) =
        writableDatabase.execSQL("UPDATE projects SET name = ? WHERE id = ?", arrayOf(name, id))

    /** Audit details are redacted centrally so no caller can accidentally persist a credential. */
    fun audit(projectId: String, action: String, detail: String) =
        writableDatabase.execSQL("INSERT INTO audit(project_id, action, detail, created) VALUES(?, ?, ?, ?)",
            arrayOf<Any>(projectId, action, redact(detail).take(500), System.currentTimeMillis()))

    fun auditLog(projectId: String): List<Pair<Long, String>> = readableDatabase
        .rawQuery("SELECT created, action, detail FROM audit WHERE project_id = ? ORDER BY id DESC LIMIT 100", arrayOf(projectId)).use { c ->
            buildList { while (c.moveToNext()) add(c.getLong(0) to "${c.getString(1)}: ${c.getString(2)}") }
        }

    /** Bounded recent audit rows for one project, newest first. */
    fun recentAudit(projectId: String, limit: Int = 5): List<Pair<Long, String>> = readableDatabase
        .rawQuery("SELECT created, action, detail FROM audit WHERE project_id = ? ORDER BY id DESC LIMIT ?",
            arrayOf(projectId, limit.coerceIn(1, 50).toString())).use { c ->
            buildList { while (c.moveToNext()) add(c.getLong(0) to "${c.getString(1)}: ${c.getString(2)}") }
        }

    /** Newest activity first. */
    fun chats(): List<Conversation> = readableDatabase
        .rawQuery("SELECT id, title, archived, updated, project_id FROM conversations ORDER BY updated DESC", null).use { c ->
            buildList { while (c.moveToNext()) add(Conversation(c.getString(0), c.getString(1), c.getInt(2) != 0, c.getLong(3), c.getString(4))) }
        }

    /** Conversations saved for one project, newest first. */
    fun projectChats(projectId: String): List<Conversation> = readableDatabase
        .rawQuery("SELECT id, title, archived, updated, project_id FROM conversations WHERE project_id = ? ORDER BY updated DESC",
            arrayOf(projectId)).use { c ->
            buildList { while (c.moveToNext()) add(Conversation(c.getString(0), c.getString(1), c.getInt(2) != 0, c.getLong(3), c.getString(4))) }
        }

    fun rename(id: String, title: String) =
        writableDatabase.execSQL("UPDATE conversations SET title = ? WHERE id = ?", arrayOf(title, id))

    fun archive(id: String, on: Boolean) =
        writableDatabase.execSQL("UPDATE conversations SET archived = ? WHERE id = ?", arrayOf<Any>(if (on) 1 else 0, id))

    fun delete(id: String) {
        writableDatabase.delete("messages", "conversation_id = ?", arrayOf(id))
        writableDatabase.delete("conversations", "id = ?", arrayOf(id))
    }

    fun setConversationProject(id: String, projectId: String) =
        writableDatabase.execSQL("UPDATE conversations SET project_id = ? WHERE id = ?", arrayOf(projectId, id))

    fun add(m: Message) {
        val now = System.currentTimeMillis()
        writableDatabase.execSQL("INSERT OR IGNORE INTO conversations(id, title, created, updated, project_id) VALUES(?, ?, ?, ?, ?)",
            arrayOf<Any>(chat, m.text.take(60), now, now, project))
        writableDatabase.execSQL("UPDATE projects SET updated = ? WHERE id = ?", arrayOf<Any>(now, project))
        writableDatabase.execSQL("UPDATE conversations SET updated = ? WHERE id = ?", arrayOf<Any>(now, chat))
        writableDatabase.insertOrThrow("messages", null, ContentValues().apply {
            put("conversation_id", chat); put("role", m.role); put("text", m.text)
            put("model", m.model); put("created", System.currentTimeMillis())
        })
    }

    /** Adds a message to a specific conversation, for gateway chats that are not open on screen. */
    fun addTo(conversation: String, projectId: String, m: Message) {
        val now = System.currentTimeMillis()
        writableDatabase.execSQL("INSERT OR IGNORE INTO conversations(id, title, created, updated, project_id) VALUES(?, ?, ?, ?, ?)",
            arrayOf<Any>(conversation, m.text.take(60), now, now, projectId))
        writableDatabase.execSQL("UPDATE conversations SET updated = ? WHERE id = ?", arrayOf<Any>(now, conversation))
        writableDatabase.insertOrThrow("messages", null, ContentValues().apply {
            put("conversation_id", conversation); put("role", m.role); put("text", m.text)
            put("model", m.model); put("created", now)
        })
    }

    fun all(): List<Message> = readableDatabase
        .rawQuery("SELECT role, text, model FROM messages WHERE conversation_id = ? ORDER BY id", arrayOf(chat)).use { c ->
            buildList { while (c.moveToNext()) add(Message(c.getString(0), c.getString(1), c.getString(2))) }
        }

    /** All messages of one conversation, for background workers such as the messaging gateway. */
    fun messagesOf(conversation: String): List<Message> = readableDatabase
        .rawQuery("SELECT role, text, model FROM messages WHERE conversation_id = ? ORDER BY id", arrayOf(conversation)).use { c ->
            buildList { while (c.moveToNext()) add(Message(c.getString(0), c.getString(1), c.getString(2))) }
        }

    // ---- Shared foundation (database version 5) ----

    fun policies(): List<PermissionPolicy> = readableDatabase
        .rawQuery("SELECT id, app, project_id, integration, tool, category, target, risk, decision, expires, created FROM permission_policies ORDER BY id", null).use { c ->
            buildList {
                while (c.moveToNext()) add(PermissionPolicy(
                    c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4),
                    c.getString(5), c.getString(6), c.getString(7), c.getString(8), c.getLong(9), c.getLong(10)))
            }
        }

    fun addPolicy(p: PermissionPolicy): Long = writableDatabase.insert("permission_policies", null, ContentValues().apply {
        put("app", p.app); put("project_id", p.projectId); put("integration", p.integration); put("tool", p.tool)
        put("category", p.category); put("target", p.target); put("risk", p.risk); put("decision", p.decision)
        put("expires", p.expires); put("created", if (p.created > 0) p.created else System.currentTimeMillis())
    })

    fun deletePolicy(id: Long) = writableDatabase.delete("permission_policies", "id = ?", arrayOf(id.toString()))

    /** Revokes policies, optionally only those of one app or category. */
    fun revokePolicies(app: String = "", category: String = "") {
        when {
            app.isNotEmpty() && category.isNotEmpty() -> writableDatabase.delete("permission_policies", "app = ? AND category = ?", arrayOf(app, category))
            app.isNotEmpty() -> writableDatabase.delete("permission_policies", "app = ?", arrayOf(app))
            category.isNotEmpty() -> writableDatabase.delete("permission_policies", "category = ?", arrayOf(category))
            else -> writableDatabase.delete("permission_policies", null, null)
        }
    }

    fun logApproval(r: PermissionRequest, decision: String) = writableDatabase.execSQL(
        "INSERT INTO approval_history(app, project_id, integration, tool, category, target, risk, decision, created) VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)",
        arrayOf<Any>(r.app, r.projectId, r.integration, r.tool, r.category, r.target.take(500), r.risk.name, decision, System.currentTimeMillis()))

    fun approvalHistory(limit: Int = 100): List<Pair<Long, String>> = readableDatabase
        .rawQuery("SELECT created, app, category, tool, target, risk, decision FROM approval_history ORDER BY id DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            buildList {
                while (c.moveToNext()) add(c.getLong(0) to "${c.getString(6)} ${c.getString(1)}/${c.getString(2)} ${c.getString(3)} ${c.getString(5)}: ${c.getString(4)}")
            }
        }

    fun insertJob(job: RuntimeJob) = writableDatabase.insertWithOnConflict("runtime_jobs", null, ContentValues().apply {
        put("id", job.id); put("kind", job.kind); put("title", job.title); put("project_id", job.projectId)
        put("status", job.status); put("progress", job.progress); put("detail", job.detail.take(500))
        put("created", job.created); put("updated", job.updated); put("target", job.target.take(64))
    }, SQLiteDatabase.CONFLICT_REPLACE)

    fun updateJob(id: String, status: String, progress: Int, detail: String) = writableDatabase.execSQL(
        "UPDATE runtime_jobs SET status = ?, progress = ?, detail = ?, updated = ? WHERE id = ?",
        arrayOf<Any>(status, progress, detail.take(500), System.currentTimeMillis(), id))

    fun markJobRunning(id: String, target: String) = writableDatabase.execSQL(
        "UPDATE runtime_jobs SET status = ?, target = CASE WHEN ? = '' THEN target ELSE ? END, updated = ? WHERE id = ?",
        arrayOf<Any>(JobLifecycle.RUNNING, target.take(64), target.take(64), System.currentTimeMillis(), id))

    fun setJobTarget(id: String, target: String) = writableDatabase.execSQL(
        "UPDATE runtime_jobs SET target = ?, updated = ? WHERE id = ?",
        arrayOf<Any>(target.take(64), System.currentTimeMillis(), id))

    fun jobs(limit: Int = 50): List<RuntimeJob> = readableDatabase
        .rawQuery("SELECT id, kind, title, project_id, status, progress, detail, created, updated, target FROM runtime_jobs ORDER BY created DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            buildList {
                while (c.moveToNext()) add(RuntimeJob(
                    c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4),
                    c.getInt(5), c.getString(6), c.getLong(7), c.getLong(8), c.getString(9) ?: ""))
            }
        }

    /** Bounded job history for one project, newest first. */
    fun projectJobs(projectId: String, limit: Int = 10): List<RuntimeJob> = readableDatabase
        .rawQuery("SELECT id, kind, title, project_id, status, progress, detail, created, updated, target FROM runtime_jobs WHERE project_id = ? ORDER BY created DESC LIMIT ?",
            arrayOf(projectId, limit.coerceIn(1, 50).toString())).use { c ->
            buildList {
                while (c.moveToNext()) add(RuntimeJob(
                    c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4),
                    c.getInt(5), c.getString(6), c.getLong(7), c.getLong(8), c.getString(9) ?: ""))
            }
        }

    /** Jobs that were running when the app died are marked interrupted so they never look failed or active. */
    fun interruptRunningJobs(): Int = writableDatabase.update("runtime_jobs",
        ContentValues().apply { put("status", JobLifecycle.INTERRUPTED); put("detail", "Interrupted when the app closed"); put("updated", System.currentTimeMillis()) },
        "status IN ('running','queued')", null)

    fun allAudit(limit: Int = 200): List<Pair<Long, String>> = readableDatabase
        .rawQuery("SELECT created, project_id, action, detail FROM audit ORDER BY id DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            buildList {
                while (c.moveToNext()) add(c.getLong(0) to "${c.getString(2)}: ${c.getString(3)}" + if (c.getString(1).isNotEmpty()) " [${c.getString(1)}]" else "")
            }
        }

    fun clearAudit() = writableDatabase.delete("audit", null, null)

    fun workspace(projectId: String): ProjectWorkspace? = readableDatabase
        .rawQuery("SELECT id, project_id, kind, source_uri, termux_path, last_sync, snapshot FROM project_workspaces WHERE project_id = ?", arrayOf(projectId)).use { c ->
            if (!c.moveToFirst()) null else ProjectWorkspace(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getLong(5), c.getString(6))
        }

    fun saveWorkspace(w: ProjectWorkspace) = writableDatabase.insertWithOnConflict("project_workspaces", null, ContentValues().apply {
        put("id", w.id); put("project_id", w.projectId); put("kind", w.kind); put("source_uri", w.sourceUri)
        put("termux_path", w.termuxPath); put("last_sync", w.lastSync); put("snapshot", w.snapshot)
    }, SQLiteDatabase.CONFLICT_REPLACE)

    fun deleteWorkspace(projectId: String) = writableDatabase.delete("project_workspaces", "project_id = ?", arrayOf(projectId))

    // ---- MCP marketplace (database version 6) ----

    fun mcpServers(): List<McpServer> = readableDatabase
        .rawQuery("SELECT id, name, description, source, url, transport, publisher, version, enabled, status, created, updated FROM mcp_servers ORDER BY updated DESC", null).use { c ->
            buildList {
                while (c.moveToNext()) add(McpServer(
                    c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5),
                    c.getString(6), c.getString(7), c.getInt(8) != 0, c.getString(9), c.getLong(10), c.getLong(11)))
            }
        }

    fun mcpServer(id: String): McpServer? = mcpServers().firstOrNull { it.id == id }

    fun saveMcpServer(s: McpServer, installation: String = "") {
        val now = System.currentTimeMillis()
        val created = if (s.created > 0) s.created else now
        writableDatabase.insertWithOnConflict("mcp_servers", null, ContentValues().apply {
            put("id", s.id); put("name", s.name); put("description", s.description); put("source", s.source)
            put("url", s.url); put("transport", s.transport); put("publisher", s.publisher); put("version", s.version)
            put("enabled", if (s.enabled) 1 else 0); put("status", s.status); put("created", created); put("updated", now)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        if (installation.isNotEmpty()) writableDatabase.insert("mcp_installations", null, ContentValues().apply {
            put("server_id", s.id); put("version", s.version); put("command", installation); put("status", s.status); put("created", now)
        })
    }

    fun removeMcpServer(id: String) {
        writableDatabase.delete("mcp_servers", "id = ?", arrayOf(id))
        writableDatabase.delete("mcp_tools", "server_id = ?", arrayOf(id))
        writableDatabase.delete("mcp_permissions", "server_id = ?", arrayOf(id))
        writableDatabase.delete("mcp_installations", "server_id = ?", arrayOf(id))
    }

    fun mcpTools(serverId: String = ""): List<McpTool> = readableDatabase
        .rawQuery(if (serverId.isEmpty()) "SELECT id, server_id, name, description, schema, read_only FROM mcp_tools ORDER BY server_id, name"
                 else "SELECT id, server_id, name, description, schema, read_only FROM mcp_tools WHERE server_id = ? ORDER BY name",
            if (serverId.isEmpty()) null else arrayOf(serverId)).use { c ->
            buildList {
                while (c.moveToNext()) add(McpTool(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getInt(5) != 0))
            }
        }

    fun replaceMcpTools(serverId: String, tools: List<McpTool>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("mcp_tools", "server_id = ?", arrayOf(serverId))
            tools.forEach { t ->
                db.insertWithOnConflict("mcp_tools", null, ContentValues().apply {
                    put("server_id", serverId); put("name", t.name); put("description", t.description)
                    put("schema", t.schema); put("read_only", if (t.readOnly) 1 else 0)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun mcpPermissions(serverId: String = ""): List<McpPerm> = readableDatabase
        .rawQuery(if (serverId.isEmpty()) "SELECT server_id, app, tool, allowed FROM mcp_permissions"
                 else "SELECT server_id, app, tool, allowed FROM mcp_permissions WHERE server_id = ?",
            if (serverId.isEmpty()) null else arrayOf(serverId)).use { c ->
            buildList { while (c.moveToNext()) add(McpPerm(c.getString(0), c.getString(1), c.getString(2), c.getInt(3) != 0)) }
        }

    fun setMcpPermission(serverId: String, app: String, tool: String, allowed: Boolean) =
        writableDatabase.insertWithOnConflict("mcp_permissions", null, ContentValues().apply {
            put("server_id", serverId); put("app", app); put("tool", tool); put("allowed", if (allowed) 1 else 0)
        }, SQLiteDatabase.CONFLICT_REPLACE)

    fun deleteMcpPermission(serverId: String, app: String, tool: String) =
        writableDatabase.delete("mcp_permissions", "server_id = ? AND app = ? AND tool = ?", arrayOf(serverId, app, tool))

    fun clearMcpToolPermissions(serverId: String, app: String) =
        writableDatabase.delete("mcp_permissions", "server_id = ? AND app = ? AND tool != ''", arrayOf(serverId, app))

    fun revokeMcpPermissions(serverId: String) =
        writableDatabase.delete("mcp_permissions", "server_id = ?", arrayOf(serverId))

    // ---- Messaging gateway (database version 8) ----

    fun peers(channel: String = ""): List<MessagingPeer> = readableDatabase
        .rawQuery(if (channel.isEmpty()) "SELECT channel, peer_id, label, added FROM messaging_allowlist ORDER BY added DESC"
                 else "SELECT channel, peer_id, label, added FROM messaging_allowlist WHERE channel = ? ORDER BY added DESC",
            if (channel.isEmpty()) null else arrayOf(channel)).use { c ->
            buildList { while (c.moveToNext()) add(MessagingPeer(c.getString(0), c.getString(1), c.getString(2), c.getLong(3))) }
        }

    fun isPeerAllowed(channel: String, peerId: String): Boolean = readableDatabase
        .rawQuery("SELECT 1 FROM messaging_allowlist WHERE channel = ? AND peer_id = ?", arrayOf(channel, peerId)).use { it.moveToFirst() }

    fun allowPeer(channel: String, peerId: String, label: String) = writableDatabase.insertWithOnConflict("messaging_allowlist", null, ContentValues().apply {
        put("channel", channel); put("peer_id", peerId); put("label", label.take(120)); put("added", System.currentTimeMillis())
    }, SQLiteDatabase.CONFLICT_REPLACE)

    fun removePeer(channel: String, peerId: String) {
        writableDatabase.delete("messaging_allowlist", "channel = ? AND peer_id = ?", arrayOf(channel, peerId))
        writableDatabase.delete("messaging_links", "channel = ? AND peer_id = ?", arrayOf(channel, peerId))
    }

    fun links(): List<MessagingLink> = readableDatabase
        .rawQuery("SELECT channel, peer_id, conversation_id, project_id, created, updated FROM messaging_links ORDER BY updated DESC", null).use { c ->
            buildList { while (c.moveToNext()) add(MessagingLink(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getLong(4), c.getLong(5))) }
        }

    fun linkFor(channel: String, peerId: String): MessagingLink? = readableDatabase
        .rawQuery("SELECT channel, peer_id, conversation_id, project_id, created, updated FROM messaging_links WHERE channel = ? AND peer_id = ?",
            arrayOf(channel, peerId)).use { c ->
            if (c.moveToFirst()) MessagingLink(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getLong(4), c.getLong(5)) else null
        }

    fun saveLink(link: MessagingLink) = writableDatabase.insertWithOnConflict("messaging_links", null, ContentValues().apply {
        put("channel", link.channel); put("peer_id", link.peerId); put("conversation_id", link.conversationId)
        put("project_id", link.projectId); put("created", if (link.created > 0) link.created else System.currentTimeMillis())
        put("updated", System.currentTimeMillis())
    }, SQLiteDatabase.CONFLICT_REPLACE)

    /** Creates a one-time code, invalidating every older code for the channel. */
    fun createPairCode(channel: String, code: String, ttlMs: Long = 10 * 60_000L) {
        val db = writableDatabase
        db.delete("messaging_pair_codes", "channel = ?", arrayOf(channel))
        db.insert("messaging_pair_codes", null, ContentValues().apply {
            put("channel", channel); put("code", code); put("expires", System.currentTimeMillis() + ttlMs)
            put("used", 0); put("created", System.currentTimeMillis())
        })
    }

    fun activePairCode(channel: String, now: Long = System.currentTimeMillis()): Pair<String, Long>? = readableDatabase
        .rawQuery("SELECT code, expires FROM messaging_pair_codes WHERE channel = ? AND used = 0 AND expires > ? ORDER BY id DESC LIMIT 1",
            arrayOf(channel, now.toString())).use { c -> if (c.moveToFirst()) c.getString(0) to c.getLong(1) else null }

    /** Marks a matching, unused, unexpired code as used. A wrong code changes nothing. */
    fun consumePairCode(channel: String, code: String, now: Long = System.currentTimeMillis()): Boolean {
        val clean = code.trim().uppercase()
        if (clean.isEmpty()) return false
        var valid = false
        readableDatabase.rawQuery("SELECT code, expires, used FROM messaging_pair_codes WHERE channel = ? AND code = ? ORDER BY id DESC LIMIT 1",
            arrayOf(channel, clean)).use { c ->
            if (c.moveToFirst()) valid = pairCodeMatches(c.getString(0), c.getLong(1), c.getInt(2) != 0, clean, now)
        }
        if (!valid) return false
        val updated = writableDatabase.compileStatement("UPDATE messaging_pair_codes SET used = 1 WHERE channel = ? AND code = ? AND used = 0 AND expires > ?").use { st ->
            st.bindString(1, channel); st.bindString(2, clean); st.bindLong(3, now); st.executeUpdateDelete()
        }
        return updated > 0
    }

    fun revokePairCodes(channel: String = "") {
        if (channel.isEmpty()) writableDatabase.delete("messaging_pair_codes", null, null)
        else writableDatabase.delete("messaging_pair_codes", "channel = ?", arrayOf(channel))
    }
}
