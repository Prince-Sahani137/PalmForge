package dev.aienv

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/** Editor limits. Files above these limits are refused or shown without highlighting instead of freezing the UI. */
const val MAX_EDIT_FILE_BYTES = 512 * 1024
const val MAX_HIGHLIGHT_CHARS = 200_000
const val MAX_EDITOR_TABS = 12
const val MAX_UNDO_STEPS = 60

enum class EditorLanguage(val label: String) {
    KOTLIN("Kotlin"), JAVA("Java"), JAVASCRIPT("JavaScript"), TYPESCRIPT("TypeScript"),
    PYTHON("Python"), HTML("HTML"), CSS("CSS"), JSON("JSON"), XML("XML"), YAML("YAML"),
    MARKDOWN("Markdown"), RUST("Rust"), GO("Go"), SHELL("Shell"), PLAIN("Plain text"),
}

/** File-name based language detection. Content is only consulted for extensionless scripts. */
fun detectLanguage(path: String, content: String? = null): EditorLanguage {
    val name = path.substringAfterLast('/').lowercase(Locale.ROOT)
    val ext = name.substringAfterLast('.', "")
    fun byExt() = when (ext) {
        "kt", "kts" -> EditorLanguage.KOTLIN
        "java" -> EditorLanguage.JAVA
        "js", "mjs", "cjs", "jsx" -> EditorLanguage.JAVASCRIPT
        "ts", "tsx", "mts", "cts" -> EditorLanguage.TYPESCRIPT
        "py", "pyw" -> EditorLanguage.PYTHON
        "html", "htm", "xhtml" -> EditorLanguage.HTML
        "css", "scss", "less" -> EditorLanguage.CSS
        "json", "jsonc", "geojson" -> EditorLanguage.JSON
        "xml", "svg", "plist", "xhtml" -> EditorLanguage.XML
        "yaml", "yml" -> EditorLanguage.YAML
        "md", "markdown", "mdown", "mkd" -> EditorLanguage.MARKDOWN
        "rs" -> EditorLanguage.RUST
        "go" -> EditorLanguage.GO
        "sh", "bash", "zsh", "ksh", "fish" -> EditorLanguage.SHELL
        else -> null
    }
    byExt()?.let { return it }
    if ('.' in name) return EditorLanguage.PLAIN
    val shebang = content?.lineSequence()?.firstOrNull()?.takeIf { it.startsWith("#!") }.orEmpty().lowercase(Locale.ROOT)
    return when {
        shebang.contains("python") -> EditorLanguage.PYTHON
        shebang.contains("node") -> EditorLanguage.JAVASCRIPT
        shebang.contains("bash") || shebang.contains("sh") || shebang.contains("zsh") -> EditorLanguage.SHELL
        else -> when (name) {
            "makefile", "dockerfile" -> EditorLanguage.PLAIN
            else -> EditorLanguage.PLAIN
        }
    }
}

enum class TokenType {
    PLAIN, KEYWORD, STRING, COMMENT, NUMBER, TYPE, FUNCTION, TAG, ATTRIBUTE, PROPERTY, CONSTANT, OPERATOR,
    HEADING, LINK, CODE, LIST,
}

data class TokenSpan(val start: Int, val end: Int, val type: TokenType)

/** Pure text helpers shared by the SAF and Termux editor paths. */
object EditorCodec {
    private val HEX = "0123456789abcdef".toCharArray()

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val out = CharArray(digest.size * 2)
        digest.forEachIndexed { i, b ->
            val v = b.toInt() and 0xff
            out[i * 2] = HEX[v ushr 4]
            out[i * 2 + 1] = HEX[v and 0x0f]
        }
        return String(out)
    }

    fun detectEol(text: String): String {
        val crlf = text.indexOf("\r\n")
        val lf = text.indexOf('\n')
        val cr = text.indexOf('\r')
        val first = listOf(crlf, lf, cr).filter { it >= 0 }.minOrNull() ?: return "\n"
        return when {
            first == crlf -> "\r\n"
            first == lf -> "\n"
            else -> "\r"
        }
    }

    fun normalizeEol(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n')

    fun applyEol(text: String, eol: String): String = when (eol) {
        "\r\n" -> text.replace("\r\n", "\n").replace('\r', '\n').replace("\n", "\r\n")
        "\r" -> text.replace("\r\n", "\n").replace('\r', '\n').replace("\n", "\r")
        else -> text.replace("\r\n", "\n").replace('\r', '\n')
    }
}

enum class TextEncoding(val label: String) {
    UTF8("UTF-8"), UTF8_BOM("UTF-8 with BOM"), UTF16_LE("UTF-16 LE"), UTF16_BE("UTF-16 BE")
}

sealed interface DecodeResult {
    data class Ok(
        val text: String, val eol: String, val encoding: TextEncoding,
        val sha256: String, val size: Int,
    ) : DecodeResult
    data class Binary(val size: Int) : DecodeResult
    data class TooLarge(val size: Int) : DecodeResult
    data class Unsupported(val reason: String, val size: Int) : DecodeResult
}

/** Decodes text safely. NUL bytes, invalid UTF-8 and unknown encodings are never converted into text silently. */
fun decodeEditedBytes(bytes: ByteArray, limit: Int = MAX_EDIT_FILE_BYTES): DecodeResult {
    val size = bytes.size
    if (size > limit) return DecodeResult.TooLarge(size)
    val sha = EditorCodec.sha256Hex(bytes)
    val bom = bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
    val utf16le = bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()
    val utf16be = bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()
    if (utf16le || utf16be) {
        val body = bytes.copyOfRange(2, bytes.size)
        if (body.size % 2 != 0) return DecodeResult.Binary(size)
        val text = runCatching {
            val cs = if (utf16le) StandardCharsets.UTF_16LE else StandardCharsets.UTF_16BE
            cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(body)).toString()
        }.getOrNull() ?: return DecodeResult.Unsupported("The file is not valid UTF-16 text.", size)
        if (text.any { it == '\u0000' }) return DecodeResult.Binary(size)
        return DecodeResult.Ok(
            EditorCodec.normalizeEol(text), EditorCodec.detectEol(text),
            if (utf16le) TextEncoding.UTF16_LE else TextEncoding.UTF16_BE, sha, size,
        )
    }
    val headEnd = minOf(bytes.size, 8000)
    for (i in 0 until headEnd) if (bytes[i] == 0.toByte()) return DecodeResult.Binary(size)
    val body = if (bom) bytes.copyOfRange(3, bytes.size) else bytes
    val text = try {
        StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(body)).toString()
    } catch (_: CharacterCodingException) {
        return DecodeResult.Unsupported("The file is not valid UTF-8 text; it was not converted.", size)
    }
    if (text.any { it == '\u0000' }) return DecodeResult.Binary(size)
    return DecodeResult.Ok(
        EditorCodec.normalizeEol(text), EditorCodec.detectEol(text),
        if (bom) TextEncoding.UTF8_BOM else TextEncoding.UTF8, sha, size,
    )
}

/** Encodes editor text using the original encoding, BOM and line ending convention. */
fun encodeEditedText(text: String, encoding: TextEncoding, eol: String): ByteArray {
    val withEol = EditorCodec.applyEol(text, eol)
    return when (encoding) {
        TextEncoding.UTF8 -> withEol.toByteArray(StandardCharsets.UTF_8)
        TextEncoding.UTF8_BOM -> byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + withEol.toByteArray(StandardCharsets.UTF_8)
        TextEncoding.UTF16_LE -> byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + withEol.toByteArray(StandardCharsets.UTF_16LE)
        TextEncoding.UTF16_BE -> byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + withEol.toByteArray(StandardCharsets.UTF_16BE)
    }
}

/** Validates a project-relative path before it reaches SAF or project.sh. */
fun validateEditorPath(path: String): String? {
    if (path.isEmpty()) return "Enter a file path."
    if (path.length > 1024) return "The path is too long."
    if (path.startsWith("/") || path.endsWith("/") || '\\' in path || path.contains('\u0000')) return "Use a relative path inside the project."
    if (path.any { it.code < 0x20 || it.code == 0x7f }) return "The path contains control characters."
    val parts = path.split('/')
    if (parts.any { it.isEmpty() || it == "." || it == ".." || it.length > 255 }) return "The path contains an unsafe segment."
    if (parts.any { it.equals(".git", ignoreCase = true) }) return "Files inside .git cannot be edited here."
    return null
}

// ---- Undo/redo-friendly pure indentation, bracket matching, and find/replace ----

fun indentUnit(language: EditorLanguage): String = when (language) {
    EditorLanguage.HTML, EditorLanguage.XML, EditorLanguage.JSON, EditorLanguage.YAML -> "  "
    else -> "    "
}

/**
 * Returns the indentation to insert after a newly typed newline, or null when the change was not
 * a single newline insertion. Pure so it can be unit tested without Compose.
 */
fun autoIndentInsertion(oldText: String, newText: String, cursorAfter: Int, language: EditorLanguage): String? {
    if (newText.length != oldText.length + 1 || cursorAfter <= 0 || cursorAfter > newText.length) return null
    val insertedAt = cursorAfter - 1
    if (newText[insertedAt] != '\n') return null
    if (newText.substring(0, insertedAt) != oldText.substring(0, insertedAt)) return null
    if (newText.substring(cursorAfter) != oldText.substring(insertedAt)) return null
    val lineStart = oldText.lastIndexOf('\n', insertedAt - 1) + 1
    val before = oldText.substring(lineStart, insertedAt)
    val base = before.takeWhile { it == ' ' || it == '\t' }
    val trimmed = before.trimEnd()
    val unit = indentUnit(language)
    val extra = when (language) {
        EditorLanguage.MARKDOWN -> ""
        EditorLanguage.PYTHON -> if (trimmed.endsWith(":")) unit else ""
        else -> {
            val last = trimmed.lastOrNull()
            if (last == '{' || last == '[' || last == '(') unit
            else if (language in setOf(EditorLanguage.YAML) && trimmed.endsWith(":")) unit
            else ""
        }
    }
    return base + extra
}

/** Matched bracket pair around the cursor, ignoring brackets inside strings and comments. */
fun matchingBracket(text: String, cursor: Int, tokens: List<TokenSpan>): Pair<Int, Int>? {
    val pairs = mapOf('(' to ')', '[' to ']', '{' to '}')
    val closing = pairs.values.toSet()
    fun ignored(index: Int) = tokens.any { index in it.start until it.end && (it.type == TokenType.STRING || it.type == TokenType.COMMENT) }
    fun bracketAt(index: Int): Char? {
        if (index !in text.indices || ignored(index)) return null
        val c = text[index]
        return if (c in pairs.keys || c in closing) c else null
    }
    val idx = when {
        bracketAt(cursor) != null -> cursor
        cursor > 0 && bracketAt(cursor - 1) != null -> cursor - 1
        else -> return null
    }
    val c = text[idx]
    if (c in pairs.keys) {
        val open = c; val close = pairs.getValue(c); var depth = 0
        for (i in idx until text.length) {
            val b = bracketAt(i) ?: continue
            if (b == open) depth++
            else if (b == close) { depth--; if (depth == 0) return idx to i }
        }
    } else {
        val close = c
        val open = pairs.entries.first { it.value == close }.key
        var depth = 0
        for (i in idx downTo 0) {
            val b = bracketAt(i) ?: continue
            if (b == close) depth++
            else if (b == open) { depth--; if (depth == 0) return i to idx }
        }
    }
    return null
}

data class FindMatch(val start: Int, val end: Int)

fun findMatches(text: String, query: String, caseSensitive: Boolean = false, limit: Int = 500): List<FindMatch> {
    if (query.isEmpty()) return emptyList()
    val out = mutableListOf<FindMatch>()
    var from = 0
    while (out.size < limit) {
        val i = text.indexOf(query, from, ignoreCase = !caseSensitive)
        if (i < 0) break
        out += FindMatch(i, i + query.length)
        from = i + query.length.coerceAtLeast(1)
    }
    return out
}

fun replaceAllText(text: String, query: String, replacement: String, caseSensitive: Boolean = false): String {
    if (query.isEmpty()) return text
    val out = StringBuilder()
    var from = 0
    while (true) {
        val i = text.indexOf(query, from, ignoreCase = !caseSensitive)
        if (i < 0) { out.append(text, from, text.length); break }
        out.append(text, from, i).append(replacement)
        from = i + query.length
    }
    return out.toString()
}

// ---- Syntax highlighting: explicit lexical scanners (not keyword-only regexes) ----

private val C_KEYWORDS = mapOf(
    EditorLanguage.KOTLIN to setOf(
        "package", "import", "class", "interface", "object", "fun", "val", "var", "if", "else", "when", "for", "while",
        "do", "return", "break", "continue", "try", "catch", "finally", "throw", "is", "as", "in", "out", "by", "where",
        "suspend", "data", "sealed", "enum", "annotation", "override", "open", "abstract", "private", "protected", "public",
        "internal", "lateinit", "const", "companion", "init", "constructor", "this", "super", "null", "true", "false",
        "typealias", "inline", "noinline", "crossinline", "reified", "operator", "infix", "tailrec", "vararg", "expect", "actual",
    ),
    EditorLanguage.JAVA to setOf(
        "package", "import", "class", "interface", "enum", "extends", "implements", "public", "private", "protected",
        "static", "final", "abstract", "synchronized", "volatile", "transient", "native", "void", "boolean", "byte", "char",
        "short", "int", "long", "float", "double", "if", "else", "switch", "case", "default", "for", "while", "do", "return",
        "break", "continue", "try", "catch", "finally", "throw", "throws", "new", "instanceof", "this", "super", "null",
        "true", "false", "record", "sealed", "permits", "var", "yield", "assert",
    ),
    EditorLanguage.JAVASCRIPT to setOf(
        "async", "await", "break", "case", "catch", "class", "const", "continue", "debugger", "default", "delete", "do",
        "else", "export", "extends", "finally", "for", "from", "function", "get", "if", "import", "in", "instanceof", "let",
        "new", "of", "return", "set", "static", "super", "switch", "this", "throw", "try", "typeof", "var", "void", "while",
        "with", "yield", "null", "true", "false", "undefined", "NaN", "Infinity",
    ),
    EditorLanguage.TYPESCRIPT to setOf(
        "async", "await", "break", "case", "catch", "class", "const", "continue", "debugger", "default", "delete", "do",
        "else", "export", "extends", "finally", "for", "from", "function", "get", "if", "import", "in", "instanceof", "let",
        "new", "of", "return", "set", "static", "super", "switch", "this", "throw", "try", "type", "typeof", "var", "void",
        "while", "with", "yield", "interface", "enum", "implements", "namespace", "declare", "abstract", "as", "readonly",
        "private", "public", "protected", "null", "true", "false", "undefined", "keyof", "infer", "satisfies",
    ),
    EditorLanguage.RUST to setOf(
        "as", "async", "await", "break", "const", "continue", "crate", "dyn", "else", "enum", "extern", "false", "fn", "for",
        "if", "impl", "in", "let", "loop", "match", "mod", "move", "mut", "pub", "ref", "return", "self", "Self", "static",
        "struct", "super", "trait", "true", "type", "unsafe", "use", "where", "while", "union", "macro_rules", "Some", "None",
        "Ok", "Err", "Box", "Vec", "Option", "Result",
    ),
    EditorLanguage.GO to setOf(
        "break", "case", "chan", "const", "continue", "default", "defer", "else", "fallthrough", "for", "func", "go", "goto",
        "if", "import", "interface", "map", "package", "range", "return", "select", "struct", "switch", "type", "var",
        "true", "false", "nil", "iota",
    ),
)

private val SHELL_KEYWORDS = setOf(
    "if", "then", "else", "elif", "fi", "case", "esac", "for", "while", "until", "do", "done", "in", "function", "select",
    "time", "coproc", "return", "exit", "break", "continue", "local", "export", "readonly", "declare", "typeset", "unset",
    "shift", "trap", "set", "eval", "exec", "source", "alias", "test", "true", "false",
)

private val PYTHON_KEYWORDS = setOf(
    "and", "as", "assert", "async", "await", "break", "class", "continue", "def", "del", "elif", "else", "except",
    "finally", "for", "from", "global", "if", "import", "in", "is", "lambda", "nonlocal", "not", "or", "pass", "raise",
    "return", "try", "while", "with", "yield", "True", "False", "None", "match", "case",
)

private class CScanner(
    private val text: String, private val language: EditorLanguage, private val out: MutableList<TokenSpan>,
) {
    private val keywords = C_KEYWORDS[language] ?: emptySet()
    private val length = minOf(text.length, MAX_HIGHLIGHT_CHARS)
    private var i = 0

    private fun isIdentStart(c: Char) = c.isLetter() || c == '_' || (c == '$' && language == EditorLanguage.KOTLIN)
    private fun isIdent(c: Char) = c.isLetterOrDigit() || c == '_' || (c == '$' && language == EditorLanguage.KOTLIN)

    private fun precedingWord(): String {
        var j = i - 1
        while (j >= 0 && (text[j] == ' ' || text[j] == '\t')) j--
        val end = j + 1
        while (j >= 0 && isIdent(text[j])) j--
        return text.substring(j + 1, end)
    }

    fun scan(from: Int = 0, to: Int = length) {
        i = from
        while (i < to) {
            val c = text[i]
            when {
                c == '/' && i + 1 < to && text[i + 1] == '/' -> lineComment(i, to)
                c == '/' && i + 1 < to && text[i + 1] == '*' -> blockComment(i, to)
                language == EditorLanguage.PYTHON && c == '#' -> lineComment(i, to)
                c == '"' || c == '\'' || (c == '`' && language in setOf(EditorLanguage.JAVASCRIPT, EditorLanguage.TYPESCRIPT, EditorLanguage.GO)) -> string(i, to)
                c.isDigit() -> number(i, to)
                c == '@' && language in setOf(EditorLanguage.KOTLIN, EditorLanguage.JAVA, EditorLanguage.TYPESCRIPT) && i + 1 < to && isIdentStart(text[i + 1]) -> {
                    var j = i + 1
                    while (j < to && isIdent(text[j])) j++
                    add(i, j, TokenType.TYPE)
                    i = j
                }
                isIdentStart(c) -> word(i, to)
                c in "{}()[];,.?:=" || (c in "+-*/%<>!&|^~@" && c != '@') -> {
                    add(i, i + 1, TokenType.OPERATOR)
                    i++
                }
                else -> i++
            }
        }
    }

    private fun add(start: Int, end: Int, type: TokenType) {
        if (end > start && out.size < 120_000) out += TokenSpan(start, end, type)
    }

    private fun lineComment(start: Int, to: Int) {
        var j = start + 1
        while (j < to && text[j] != '\n') j++
        add(start, j, TokenType.COMMENT)
        i = j
    }

    private fun blockComment(start: Int, to: Int) {
        var j = start + 2
        var depth = 1
        val nested = language in setOf(EditorLanguage.KOTLIN, EditorLanguage.RUST)
        while (j < to) {
            if (nested && text[j] == '/' && j + 1 < to && text[j + 1] == '*') { depth++; j += 2; continue }
            if (text[j] == '*' && j + 1 < to && text[j + 1] == '/') {
                depth--; j += 2
                if (depth == 0) break
                continue
            }
            j++
        }
        add(start, j, TokenType.COMMENT)
        i = j
    }

    private fun string(start: Int, to: Int) {
        val quote = text[start]
        if (language == EditorLanguage.PYTHON && quote in "\"'" && start + 2 < to && text[start + 1] == quote && text[start + 2] == quote) {
            val triple = "$quote$quote$quote"
            val end = text.indexOf(triple, start + 3).let { if (it < 0 || it + 3 > to) to else it + 3 }
            add(start, end, TokenType.STRING)
            i = end
            return
        }
        // Rust lifetimes ('a) are not character literals.
        if (language == EditorLanguage.RUST && quote == '\'') {
            val next = if (start + 1 < to) text[start + 1] else '\u0000'
            if (next != '\\' && (start + 2 >= to || text[start + 2] != '\'')) {
                i = start + 1
                return
            }
        }
        var j = start + 1
        while (j < to) {
            val c = text[j]
            if (c == '\\') { j += 2; continue }
            if (c == quote) { j++; break }
            if (c == '\n' && quote != '`') { break }
            j++
        }
        add(start, minOf(j, to), TokenType.STRING)
        i = minOf(j, to)
    }

    private fun number(start: Int, to: Int) {
        var j = start
        while (j < to && (text[j].isLetterOrDigit() || text[j] == '_' || (text[j] == '.' && j + 1 < to && text[j + 1].isDigit()))) j++
        add(start, j, TokenType.NUMBER)
        i = j
    }

    private fun word(start: Int, to: Int) {
        var j = start
        while (j < to && isIdent(text[j])) j++
        val w = text.substring(start, j)
        var k = j
        while (k < to && (text[k] == ' ' || text[k] == '\t')) k++
        val followedByCall = k < to && text[k] == '('
        val prev = precedingWord()
        val type = when {
            w in setOf("true", "false", "null", "True", "False", "None", "nil", "undefined", "Self", "Some", "None", "Ok", "Err", "NaN", "Infinity") -> TokenType.CONSTANT
            w in keywords -> TokenType.KEYWORD
            prev in setOf("fun", "fn", "func", "function") -> TokenType.FUNCTION
            prev in setOf("class", "interface", "struct", "enum", "trait", "type", "new") -> TokenType.TYPE
            followedByCall -> TokenType.FUNCTION
            w.firstOrNull()?.isUpperCase() == true -> TokenType.TYPE
            else -> null
        }
        if (type != null) add(start, j, type)
        i = j
    }
}

/** A bounded, stateful lexer for each supported language. Returns spans sorted by start offset. */
fun tokenizeCode(text: String, language: EditorLanguage, maxChars: Int = MAX_HIGHLIGHT_CHARS): List<TokenSpan> {
    if (language == EditorLanguage.PLAIN || text.isEmpty() || text.length > minOf(maxChars, MAX_HIGHLIGHT_CHARS)) return emptyList()
    val out = mutableListOf<TokenSpan>()
    when (language) {
        EditorLanguage.KOTLIN, EditorLanguage.JAVA, EditorLanguage.JAVASCRIPT, EditorLanguage.TYPESCRIPT,
        EditorLanguage.RUST, EditorLanguage.GO -> CScanner(text, language, out).scan()
        EditorLanguage.PYTHON -> tokenizePython(text, out)
        EditorLanguage.SHELL -> tokenizeShell(text, out)
        EditorLanguage.JSON -> tokenizeJson(text, out)
        EditorLanguage.HTML, EditorLanguage.XML -> tokenizeMarkup(text, out)
        EditorLanguage.CSS -> tokenizeCss(text, out)
        EditorLanguage.YAML -> tokenizeYaml(text, out)
        EditorLanguage.MARKDOWN -> tokenizeMarkdown(text, out)
        EditorLanguage.PLAIN -> {}
    }
    return out
}

private fun tokenizePython(text: String, out: MutableList<TokenSpan>) {
    val length = minOf(text.length, MAX_HIGHLIGHT_CHARS)
    var i = 0
    fun add(s: Int, e: Int, t: TokenType) { if (e > s && out.size < 120_000) out += TokenSpan(s, e, t) }
    var expectName: TokenType? = null
    while (i < length) {
        val c = text[i]
        when {
            c == '#' -> {
                var j = i; while (j < length && text[j] != '\n') j++
                add(i, j, TokenType.COMMENT); i = j
            }
            c == '"' || c == '\'' -> {
                val triple = i + 2 < length && text[i + 1] == c && text[i + 2] == c
                var j = i + if (triple) 3 else 1
                while (j < length) {
                    if (text[j] == '\\') { j += 2; continue }
                    if (triple) { if (j + 2 < length && text[j] == c && text[j + 1] == c && text[j + 2] == c) { j += 3; break } }
                    else { if (text[j] == c) { j++; break }; if (text[j] == '\n') break }
                    j++
                }
                add(i, minOf(j, length), TokenType.STRING); i = minOf(j, length)
            }
            c == '@' && i + 1 < length && (text[i + 1].isLetter() || text[i + 1] == '_') -> {
                var j = i + 1; while (j < length && (text[j].isLetterOrDigit() || text[j] == '_' || text[j] == '.')) j++
                add(i, j, TokenType.TYPE); i = j
            }
            c.isDigit() -> {
                var j = i; while (j < length && (text[j].isLetterOrDigit() || text[j] == '_' || text[j] == '.')) j++
                add(i, j, TokenType.NUMBER); i = j
            }
            c.isLetter() || c == '_' -> {
                var j = i; while (j < length && (text[j].isLetterOrDigit() || text[j] == '_')) j++
                val w = text.substring(i, j)
                val t = if (expectName != null) expectName else when {
                    w in setOf("True", "False", "None") -> TokenType.CONSTANT
                    w in PYTHON_KEYWORDS -> TokenType.KEYWORD
                    else -> null
                }
                if (t != null) add(i, j, t)
                expectName = if (w in setOf("def", "class")) (if (w == "class") TokenType.TYPE else TokenType.FUNCTION) else null
                i = j
            }
            c in "=+-*/%<>!&|^~?:.,;()[]{}" -> { add(i, i + 1, TokenType.OPERATOR); i++ }
            else -> i++
        }
    }
}

private fun tokenizeShell(text: String, out: MutableList<TokenSpan>) {
    val length = minOf(text.length, MAX_HIGHLIGHT_CHARS)
    var i = 0
    var commandStart = true
    fun add(s: Int, e: Int, t: TokenType) { if (e > s && out.size < 120_000) out += TokenSpan(s, e, t) }
    while (i < length) {
        val c = text[i]
        when {
            c == '#' && (i == 0 || text[i - 1] == '\n' || text[i - 1].isWhitespace() || text[i - 1] == ';') -> {
                var j = i; while (j < length && text[j] != '\n') j++
                add(i, j, TokenType.COMMENT); i = j
            }
            c == '\'' -> {
                var j = i + 1; while (j < length && text[j] != '\'') j++
                if (j < length) j++
                add(i, j, TokenType.STRING); i = j; commandStart = false
            }
            c == '"' -> {
                var j = i + 1
                while (j < length) {
                    if (text[j] == '\\') { j += 2; continue }
                    if (text[j] == '"') { j++; break }
                    j++
                }
                add(i, minOf(j, length), TokenType.STRING); i = minOf(j, length); commandStart = false
            }
            c == '$' && i + 1 < length && (text[i + 1].isLetter() || text[i + 1] == '_' || text[i + 1] == '{' || text[i + 1] == '(') -> {
                var j = i + 1
                if (text[j] == '{') { while (j < length && text[j] != '}') j++; if (j < length) j++ }
                else if (text[j] == '(') { while (j < length && text[j] != ')') j++; if (j < length) j++ }
                else while (j < length && (text[j].isLetterOrDigit() || text[j] == '_')) j++
                add(i, j, TokenType.ATTRIBUTE); i = j; commandStart = false
            }
            c.isDigit() -> {
                var j = i; while (j < length && (text[j].isLetterOrDigit() || text[j] == '.')) j++
                add(i, j, TokenType.NUMBER); i = j; commandStart = false
            }
            c.isLetter() || c == '_' -> {
                var j = i; while (j < length && (text[j].isLetterOrDigit() || text[j] == '_' || text[j] == '-')) j++
                val w = text.substring(i, j)
                val t = when {
                    w in SHELL_KEYWORDS -> TokenType.KEYWORD
                    commandStart -> TokenType.FUNCTION
                    else -> null
                }
                if (t != null) add(i, j, t)
                i = j; commandStart = false
            }
            c == '-' && i + 1 < length && (text[i + 1].isLetter() || text[i + 1] == '-') -> {
                var j = i + 1; while (j < length && (text[j].isLetterOrDigit() || text[j] == '-' || text[j] == '_')) j++
                add(i, j, TokenType.CONSTANT); i = j; commandStart = false
            }
            c == '\n' || c == ';' || c == '|' || c == '&' -> {
                add(i, i + 1, TokenType.OPERATOR); i++; commandStart = true
            }
            c in "=<>!+-*/%()[]{}" -> { add(i, i + 1, TokenType.OPERATOR); i++ }
            else -> i++
        }
    }
}

private fun tokenizeJson(text: String, out: MutableList<TokenSpan>) {
    val length = minOf(text.length, MAX_HIGHLIGHT_CHARS)
    var i = 0
    fun add(s: Int, e: Int, t: TokenType) { if (e > s && out.size < 120_000) out += TokenSpan(s, e, t) }
    while (i < length) {
        val c = text[i]
        when {
            c == '/' && i + 1 < length && text[i + 1] == '/' -> {
                var j = i; while (j < length && text[j] != '\n') j++
                add(i, j, TokenType.COMMENT); i = j
            }
            c == '/' && i + 1 < length && text[i + 1] == '*' -> {
                var j = i + 2; while (j + 1 < length && !(text[j] == '*' && text[j + 1] == '/')) j++
                j = minOf(length, j + 2); add(i, j, TokenType.COMMENT); i = j
            }
            c == '"' -> {
                var j = i + 1
                while (j < length) {
                    if (text[j] == '\\') { j += 2; continue }
                    if (text[j] == '"') { j++; break }
                    if (text[j] == '\n') break
                    j++
                }
                j = minOf(j, length)
                var k = j; while (k < length && text[k].isWhitespace()) k++
                add(i, j, if (k < length && text[k] == ':') TokenType.PROPERTY else TokenType.STRING)
                i = j
            }
            c.isDigit() || (c == '-' && i + 1 < length && text[i + 1].isDigit()) -> {
                var j = i + 1; while (j < length && (text[j].isDigit() || text[j] in ".eE+-")) j++
                add(i, j, TokenType.NUMBER); i = j
            }
            c.isLetter() -> {
                var j = i; while (j < length && text[j].isLetter()) j++
                val w = text.substring(i, j)
                if (w == "true" || w == "false" || w == "null") add(i, j, TokenType.CONSTANT)
                i = j
            }
            c in "{}[]:," -> { add(i, i + 1, TokenType.OPERATOR); i++ }
            else -> i++
        }
    }
}

private fun tokenizeMarkup(text: String, out: MutableList<TokenSpan>) {
    val length = minOf(text.length, MAX_HIGHLIGHT_CHARS)
    var i = 0
    fun add(s: Int, e: Int, t: TokenType) { if (e > s && out.size < 120_000) out += TokenSpan(s, e, t) }
    while (i < length) {
        val c = text[i]
        when {
            c == '<' && text.startsWith("<!--", i) -> {
                val end = text.indexOf("-->", i + 4).let { if (it < 0) length else it + 3 }
                add(i, minOf(end, length), TokenType.COMMENT); i = minOf(end, length)
            }
            c == '<' -> {
                val end = text.indexOf('>', i + 1).let { if (it < 0) length else it + 1 }
                var j = i + 1
                if (j < length && (text[j] == '/' || text[j] == '!' || text[j] == '?')) j++
                val nameStart = j
                while (j < end && (text[j].isLetterOrDigit() || text[j] in ":_-.")) j++
                if (j > nameStart) add(nameStart, j, TokenType.TAG) else if (i + 1 < end) add(i + 1, j, TokenType.TAG)
                while (j < end) {
                    val ch = text[j]
                    when {
                        ch.isWhitespace() -> j++
                        ch == '"' || ch == '\'' -> {
                            val q = ch; var k = j + 1
                            while (k < end && text[k] != q) k++
                            if (k < end) k++
                            add(j, k, TokenType.STRING); j = k
                        }
                        ch == '=' -> { add(j, j + 1, TokenType.OPERATOR); j++ }
                        ch.isLetter() || ch == '_' || ch == ':' || ch == '-' -> {
                            val s = j; while (j < end && (text[j].isLetterOrDigit() || text[j] in ":_-.")) j++
                            add(s, j, TokenType.ATTRIBUTE)
                        }
                        else -> j++
                    }
                }
                i = end
            }
            c == '&' -> {
                val semi = text.indexOf(';', i + 1)
                if (semi in (i + 1)..(i + 12)) { add(i, semi + 1, TokenType.CONSTANT); i = semi + 1 } else i++
            }
            else -> i++
        }
    }
}

private fun tokenizeCss(text: String, out: MutableList<TokenSpan>) {
    val length = minOf(text.length, MAX_HIGHLIGHT_CHARS)
    var i = 0
    var inBlock = false
    fun add(s: Int, e: Int, t: TokenType) { if (e > s && out.size < 120_000) out += TokenSpan(s, e, t) }
    while (i < length) {
        val c = text[i]
        when {
            c == '/' && i + 1 < length && text[i + 1] == '*' -> {
                var j = i + 2; while (j + 1 < length && !(text[j] == '*' && text[j + 1] == '/')) j++
                j = minOf(length, j + 2); add(i, j, TokenType.COMMENT); i = j
            }
            c == '"' || c == '\'' -> {
                val q = c; var j = i + 1
                while (j < length && text[j] != q) { if (text[j] == '\\') j++; j++ }
                if (j < length) j++
                add(i, j, TokenType.STRING); i = j
            }
            c == '{' -> { add(i, i + 1, TokenType.OPERATOR); inBlock = true; i++ }
            c == '}' -> { add(i, i + 1, TokenType.OPERATOR); inBlock = false; i++ }
            c == '#' && i + 1 < length && text[i + 1].isLetterOrDigit() && inBlock -> {
                var j = i + 1; while (j < length && text[j].isLetterOrDigit()) j++
                add(i, j, TokenType.NUMBER); i = j
            }
            c.isDigit() -> {
                var j = i; while (j < length && (text[j].isLetterOrDigit() || text[j] == '.' || text[j] == '%')) j++
                add(i, j, TokenType.NUMBER); i = j
            }
            c == '@' && i + 1 < length && text[i + 1].isLetter() -> {
                var j = i + 1; while (j < length && (text[j].isLetterOrDigit() || text[j] == '-')) j++
                add(i, j, TokenType.KEYWORD); i = j
            }
            c == '-' && i + 1 < length && (text[i + 1].isLetter() || text[i + 1] == '-') -> {
                var j = i + 1; while (j < length && (text[j].isLetterOrDigit() || text[j] == '-')) j++
                add(i, j, TokenType.PROPERTY); i = j
            }
            c.isLetter() || c == '_' || c == '.' -> {
                val s = i
                while (i < length && (text[i].isLetterOrDigit() || text[i] in "_-.")) i++
                var k = i; while (k < length && text[k].isWhitespace()) k++
                val type = when {
                    inBlock && k < length && text[k] == ':' -> TokenType.PROPERTY
                    k < length && text[k] == '(' -> TokenType.FUNCTION
                    !inBlock -> TokenType.TYPE
                    else -> null
                }
                if (type != null) add(s, i, type)
            }
            c in "(),;:>=" -> { add(i, i + 1, TokenType.OPERATOR); i++ }
            else -> i++
        }
    }
}

private fun tokenizeYaml(text: String, out: MutableList<TokenSpan>) {
    val max = minOf(text.length, MAX_HIGHLIGHT_CHARS)
    var lineStart = 0
    while (lineStart < max) {
        val nl = text.indexOf('\n', lineStart).let { if (it < 0 || it > max) max else it }
        val line = text.substring(lineStart, nl)
        var i = 0
        fun add(s: Int, e: Int, t: TokenType) { if (e > s && out.size < 120_000) out += TokenSpan(lineStart + s, lineStart + e, t) }
        while (i < line.length && (line[i] == ' ' || line[i] == '\t')) i++
        if (i < line.length && line[i] == '#') { add(i, line.length, TokenType.COMMENT) }
        else if (i < line.length && (line.startsWith("---", i) || line.startsWith("...", i))) { add(i, i + 3, TokenType.OPERATOR) }
        else {
            if (i < line.length && line[i] == '-' && (i + 1 == line.length || line[i + 1] == ' ')) { add(i, i + 1, TokenType.LIST); i++ }
            while (i < line.length && line[i] == ' ') i++
            val keyStart = i
            var quote: Char? = null
            var colon = -1
            var j = i
            while (j < line.length) {
                val c = line[j]
                if (quote != null) { if (c == quote && (j == 0 || line[j - 1] != '\\')) quote = null }
                else if (c == '"' || c == '\'') quote = c
                else if (c == '#' && (j == 0 || line[j - 1].isWhitespace())) break
                else if (c == ':' && (j + 1 == line.length || line[j + 1].isWhitespace())) { colon = j; break }
                j++
            }
            if (colon > keyStart) add(keyStart, colon, TokenType.PROPERTY)
            var k = if (colon > keyStart) colon + 1 else i
            var commentAt = line.length
            while (k < line.length) {
                val c = line[k]
                when {
                    c == '#' && (k == 0 || line[k - 1].isWhitespace()) -> { commentAt = k; break }
                    c == '"' || c == '\'' -> {
                        val q = c; val s = k; k++
                        while (k < line.length) { if (line[k] == '\\' && q == '"') { k += 2; continue }; if (line[k] == q) { k++; break }; k++ }
                        add(s, minOf(k, line.length), TokenType.STRING)
                    }
                    c.isDigit() || (c == '-' && k + 1 < line.length && line[k + 1].isDigit()) -> {
                        val s = k; k++; while (k < line.length && (line[k].isLetterOrDigit() || line[k] in "._+-")) k++
                        add(s, k, TokenType.NUMBER)
                    }
                    c.isLetter() -> {
                        val s = k; while (k < line.length && (line[k].isLetterOrDigit() || line[k] == '_')) k++
                        val w = line.substring(s, k)
                        if (w in setOf("true", "false", "null", "yes", "no", "on", "off", "~")) add(s, k, TokenType.CONSTANT)
                    }
                    else -> k++
                }
            }
            if (commentAt < line.length) add(commentAt, line.length, TokenType.COMMENT)
        }
        lineStart = nl + 1
    }
}

private fun tokenizeMarkdown(text: String, out: MutableList<TokenSpan>) {
    val max = minOf(text.length, MAX_HIGHLIGHT_CHARS)
    var lineStart = 0
    var inFence = false
    var fenceChar = '`'
    while (lineStart < max) {
        val nl = text.indexOf('\n', lineStart).let { if (it < 0 || it > max) max else it }
        val line = text.substring(lineStart, nl)
        fun add(s: Int, e: Int, t: TokenType) { if (e > s && out.size < 120_000) out += TokenSpan(lineStart + s, lineStart + e, t) }
        val trimmed = line.trimStart()
        val indent = line.length - trimmed.length
        if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
            inFence = !inFence; fenceChar = trimmed[0]
            add(0, line.length, TokenType.CODE)
        } else if (inFence) {
            add(0, line.length, TokenType.CODE)
        } else if (trimmed.startsWith("#")) {
            add(indent, line.length, TokenType.HEADING)
        } else if (trimmed.startsWith(">")) {
            add(indent, line.length, TokenType.COMMENT)
        } else {
            if (trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ")) add(indent, indent + 2, TokenType.LIST)
            var i = 0
            while (i < line.length) {
                val c = line[i]
                when {
                    c == '`' -> {
                        val end = line.indexOf('`', i + 1)
                        if (end > i) { add(i, end + 1, TokenType.CODE); i = end + 1 } else i++
                    }
                    c == '[' -> {
                        val close = line.indexOf(']', i + 1)
                        if (close > i && close + 1 < line.length && line[close + 1] == '(') {
                            val end = line.indexOf(')', close + 2)
                            if (end > close) { add(i, end + 1, TokenType.LINK); i = end + 1 } else i++
                        } else i++
                    }
                    c == '!' && i + 1 < line.length && line[i + 1] == '[' -> i++
                    c == 'h' && (line.startsWith("https://", i) || line.startsWith("http://", i)) -> {
                        var j = i; while (j < line.length && !line[j].isWhitespace() && line[j] != ')') j++
                        add(i, j, TokenType.LINK); i = j
                    }
                    c == '*' && i + 1 < line.length && line[i + 1] == '*' -> {
                        val end = line.indexOf("**", i + 2)
                        if (end > i) { add(i, i + 2, TokenType.KEYWORD); add(end, minOf(end + 2, line.length), TokenType.KEYWORD); i = end + 2 } else i += 2
                    }
                    else -> i++
                }
            }
        }
        lineStart = nl + 1
    }
}
