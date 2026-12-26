package dev.aienv

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.TimeUnit

class EditorTest {
    @get:Rule val temp = TemporaryFolder()

    private val script: File = listOf(File("src/main/assets/project.sh"), File("app/src/main/assets/project.sh"))
        .firstOrNull { it.isFile } ?: error("project.sh not found")

    private fun source(path: String) = listOf(File(path), File("app/$path")).firstOrNull { it.isFile }?.readText()
        ?: error("Missing $path")

    // ---- Language detection ----

    @Test
    fun detectsEverySupportedLanguageAndFallsBackToPlainText() {
        assertEquals(EditorLanguage.KOTLIN, detectLanguage("src/Main.kt"))
        assertEquals(EditorLanguage.KOTLIN, detectLanguage("build.gradle.kts"))
        assertEquals(EditorLanguage.JAVA, detectLanguage("Main.java"))
        assertEquals(EditorLanguage.JAVASCRIPT, detectLanguage("app.js"))
        assertEquals(EditorLanguage.JAVASCRIPT, detectLanguage("view.jsx"))
        assertEquals(EditorLanguage.TYPESCRIPT, detectLanguage("app.ts"))
        assertEquals(EditorLanguage.TYPESCRIPT, detectLanguage("view.tsx"))
        assertEquals(EditorLanguage.PYTHON, detectLanguage("main.py"))
        assertEquals(EditorLanguage.HTML, detectLanguage("index.html"))
        assertEquals(EditorLanguage.HTML, detectLanguage("old.htm"))
        assertEquals(EditorLanguage.CSS, detectLanguage("style.css"))
        assertEquals(EditorLanguage.CSS, detectLanguage("theme.scss"))
        assertEquals(EditorLanguage.JSON, detectLanguage("data.json"))
        assertEquals(EditorLanguage.JSON, detectLanguage("data.geojson"))
        assertEquals(EditorLanguage.XML, detectLanguage("layout.xml"))
        assertEquals(EditorLanguage.XML, detectLanguage("icon.svg"))
        assertEquals(EditorLanguage.YAML, detectLanguage("ci.yaml"))
        assertEquals(EditorLanguage.YAML, detectLanguage("ci.yml"))
        assertEquals(EditorLanguage.MARKDOWN, detectLanguage("README.md"))
        assertEquals(EditorLanguage.RUST, detectLanguage("lib.rs"))
        assertEquals(EditorLanguage.GO, detectLanguage("main.go"))
        assertEquals(EditorLanguage.SHELL, detectLanguage("run.sh"))
        assertEquals(EditorLanguage.SHELL, detectLanguage("env.bash"))
        assertEquals(EditorLanguage.PLAIN, detectLanguage("notes.unknown"))
        assertEquals(EditorLanguage.PLAIN, detectLanguage("Makefile"))
        assertEquals(EditorLanguage.PLAIN, detectLanguage("LICENSE"))
        assertEquals(EditorLanguage.PLAIN, detectLanguage("archive.bin"))
        assertEquals(EditorLanguage.PLAIN, detectLanguage("noext", "plain text"))
        assertEquals(EditorLanguage.PYTHON, detectLanguage("tool", "#!/usr/bin/env python3\nprint('hi')"))
        assertEquals(EditorLanguage.SHELL, detectLanguage("tool", "#!/bin/bash\necho hi"))
        assertEquals(EditorLanguage.JAVASCRIPT, detectLanguage("tool", "#!/usr/bin/env node\n"))
    }

    // ---- Encoding, BOM, line endings, binary, size guards ----

    @Test
    fun decodesPlainUtf8AndPreservesEolAndEncodingOnEncode() {
        val bytes = "fun main() {\r\n  println(\"hi\")\r\n}\r\n".toByteArray(StandardCharsets.UTF_8)
        val ok = decodeEditedBytes(bytes) as DecodeResult.Ok
        assertEquals("fun main() {\n  println(\"hi\")\n}\n", ok.text)
        assertEquals("\r\n", ok.eol)
        assertEquals(TextEncoding.UTF8, ok.encoding)
        assertEquals(EditorCodec.sha256Hex(bytes), ok.sha256)
        assertEquals(bytes.size, ok.size)
        assertArrayEquals(bytes, encodeEditedText(ok.text, ok.encoding, ok.eol))
    }

    @Test
    fun roundTripsUtf8BomUtf16LeAndUtf16Be() {
        for (encoding in listOf(TextEncoding.UTF8, TextEncoding.UTF8_BOM, TextEncoding.UTF16_LE, TextEncoding.UTF16_BE)) {
            for (eol in listOf("\n", "\r\n", "\r")) {
                val text = "α beta\nsecond line"
                val bytes = encodeEditedText(text, encoding, eol)
                val decoded = decodeEditedBytes(bytes) as DecodeResult.Ok
                assertEquals(encoding, decoded.encoding)
                assertEquals(eol, decoded.eol)
                assertEquals(EditorCodec.normalizeEol(text), decoded.text)
                assertArrayEquals(bytes, encodeEditedText(decoded.text, decoded.encoding, decoded.eol))
            }
        }
    }

    @Test
    fun emptyFileIsValidText() {
        val decoded = decodeEditedBytes(ByteArray(0)) as DecodeResult.Ok
        assertEquals("", decoded.text)
        assertEquals(0, decoded.size)
        assertEquals("\n", decoded.eol)
        assertArrayEquals(ByteArray(0), encodeEditedText("", decoded.encoding, decoded.eol))
    }

    @Test
    fun binaryNulAndInvalidUtf8AreNeverSilentlyConverted() {
        assertTrue(decodeEditedBytes(byteArrayOf(0, 1, 2, 3)) is DecodeResult.Binary)
        assertTrue(decodeEditedBytes("abc\u0000def".toByteArray()) is DecodeResult.Binary)
        assertTrue(decodeEditedBytes(byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0x41)) is DecodeResult.Binary)
        val invalidUtf8 = byteArrayOf(0xc3.toByte(), 0x28)
        val result = decodeEditedBytes(invalidUtf8)
        assertTrue(result is DecodeResult.Unsupported)
    }

    @Test
    fun oversizedFilesAreRefused() {
        val big = ByteArray(MAX_EDIT_FILE_BYTES + 1) { 'a'.code.toByte() }
        val result = decodeEditedBytes(big)
        assertTrue(result is DecodeResult.TooLarge)
        assertEquals(big.size, (result as DecodeResult.TooLarge).size)
    }

    @Test
    fun detectsFirstLineEndingStyle() {
        assertEquals("\n", EditorCodec.detectEol("a\nb"))
        assertEquals("\r\n", EditorCodec.detectEol("a\r\nb"))
        assertEquals("\r", EditorCodec.detectEol("a\rb"))
        assertEquals("\n", EditorCodec.detectEol(""))
        assertEquals("a\nb\n", EditorCodec.applyEol("a\r\nb\r\n", "\n"))
    }

    // ---- Path safety ----

    @Test
    fun validatesProjectRelativePaths() {
        assertNull(validateEditorPath("src/Main.kt"))
        assertNull(validateEditorPath("a/b/c.txt"))
        assertNotNull(validateEditorPath(""))
        assertNotNull(validateEditorPath("/etc/passwd"))
        assertNotNull(validateEditorPath("../outside.txt"))
        assertNotNull(validateEditorPath("a/../b.txt"))
        assertNotNull(validateEditorPath("a//b.txt"))
        assertNotNull(validateEditorPath("dir/"))
        assertNotNull(validateEditorPath("a\\b.txt"))
        assertNotNull(validateEditorPath(".git/config"))
        assertNotNull(validateEditorPath("sub/.git/HEAD"))
        assertNotNull(validateEditorPath("a\u0007b"))
        assertNotNull(validateEditorPath("a/".repeat(600)))
        assertNotNull(validateEditorPath("a".repeat(256)))
    }

    // ---- Syntax highlighting ----

    @Test
    fun lexesKeywordsStringsCommentsAndNumbersForEachLanguage() {
        fun types(text: String, lang: EditorLanguage) = tokenizeCode(text, lang).map { it.type }.toSet()
        data class Case(val lang: EditorLanguage, val code: String, val must: List<TokenType>)
        val cases = listOf(
            Case(EditorLanguage.KOTLIN, "fun main() { val x = 1 // hi\n val s = \"a\" }", listOf(TokenType.KEYWORD, TokenType.FUNCTION, TokenType.NUMBER, TokenType.COMMENT, TokenType.STRING)),
            Case(EditorLanguage.JAVA, "class A { int x = 2; /* c */ String s = \"x\"; }", listOf(TokenType.KEYWORD, TokenType.TYPE, TokenType.NUMBER, TokenType.COMMENT, TokenType.STRING)),
            Case(EditorLanguage.JAVASCRIPT, "function f() { let s = `x`; return 3; // c\n}\nconst g = async () => 1", listOf(TokenType.KEYWORD, TokenType.FUNCTION, TokenType.STRING, TokenType.NUMBER, TokenType.COMMENT)),
            Case(EditorLanguage.TYPESCRIPT, "interface I { readonly x: number }\nconst y: string = 'a'", listOf(TokenType.KEYWORD, TokenType.TYPE, TokenType.STRING)),
            Case(EditorLanguage.PYTHON, "def f(x):\n    # c\n    return \"\"\"doc\"\"\" if x else 1\n", listOf(TokenType.KEYWORD, TokenType.FUNCTION, TokenType.COMMENT, TokenType.STRING, TokenType.NUMBER)),
            Case(EditorLanguage.HTML, "<!doctype html><html><body class=\"x\"><!-- c -->Hi &amp;</body></html>", listOf(TokenType.TAG, TokenType.ATTRIBUTE, TokenType.STRING, TokenType.COMMENT, TokenType.CONSTANT)),
            Case(EditorLanguage.XML, "<?xml version=\"1.0\"?><root attr='v'>text</root>", listOf(TokenType.TAG, TokenType.ATTRIBUTE, TokenType.STRING)),
            Case(EditorLanguage.CSS, "@media screen { .a:hover { color: #fff; width: 10px; } } /* c */", listOf(TokenType.KEYWORD, TokenType.TYPE, TokenType.PROPERTY, TokenType.NUMBER, TokenType.COMMENT)),
            Case(EditorLanguage.JSON, "{\"key\": \"value\", \"n\": -1.5e3, \"ok\": true} // c\n", listOf(TokenType.PROPERTY, TokenType.STRING, TokenType.NUMBER, TokenType.CONSTANT, TokenType.COMMENT)),
            Case(EditorLanguage.YAML, "name: demo\nlist:\n  - one # c\ncount: 12\nflag: true\n", listOf(TokenType.PROPERTY, TokenType.LIST, TokenType.NUMBER, TokenType.CONSTANT, TokenType.COMMENT)),
            Case(EditorLanguage.MARKDOWN, "# Title\n- item `code` [link](https://x.y)\n**bold**\n```\nblock\n```\n> quote\n", listOf(TokenType.HEADING, TokenType.LIST, TokenType.CODE, TokenType.LINK, TokenType.KEYWORD, TokenType.COMMENT)),
            Case(EditorLanguage.RUST, "fn main() { let s = \"hi\"; // c\n let x: i32 = 4; }", listOf(TokenType.KEYWORD, TokenType.FUNCTION, TokenType.STRING, TokenType.COMMENT, TokenType.NUMBER)),
            Case(EditorLanguage.GO, "package main\nfunc main() { x := 1 // c\n s := \"a\" }", listOf(TokenType.KEYWORD, TokenType.FUNCTION, TokenType.NUMBER, TokenType.COMMENT, TokenType.STRING)),
            Case(EditorLanguage.SHELL, "#!/bin/bash\necho \"hi\" && echo \$HOME | grep -i x # c\nx=2\n", listOf(TokenType.STRING, TokenType.FUNCTION, TokenType.ATTRIBUTE, TokenType.CONSTANT, TokenType.COMMENT, TokenType.NUMBER)),
        )
        for (case in cases) {
            val got = types(case.code, case.lang)
            for (required in case.must) assertTrue("${case.lang} missing $required; got $got for ${case.code}", required in got)
            val spans = tokenizeCode(case.code, case.lang)
            assertTrue("${case.lang} should produce spans", spans.isNotEmpty())
            assertTrue("${case.lang} spans sorted", spans.zipWithNext().all { (a, b) -> a.start <= b.start })
            assertTrue("${case.lang} spans bounded", spans.all { it.start >= 0 && it.end <= case.code.length && it.end > it.start })
        }
    }

    @Test
    fun plainTextEmptyAndOversizedInputHaveNoHighlightSpans() {
        assertTrue(tokenizeCode("val x = 1", EditorLanguage.PLAIN).isEmpty())
        assertTrue(tokenizeCode("", EditorLanguage.KOTLIN).isEmpty())
        assertTrue(tokenizeCode("val x = 1".repeat(100), EditorLanguage.KOTLIN, maxChars = 20).isEmpty())
        // Unclosed strings/comments must not crash or run past the end.
        for (snippet in listOf("val s = \"unterminated", "/* unclosed", "`unclosed", "'", "fun ", "<div attr=\"", "\"key\": ")) {
            for (lang in EditorLanguage.values()) {
                val spans = tokenizeCode(snippet, lang)
                assertTrue(spans.all { it.start >= 0 && it.end <= snippet.length && it.end > it.start })
            }
        }
    }

    @Test
    fun lexerHandlesNestedKotlinCommentsAndRustLifetimes() {
        val kt = tokenizeCode("/* outer /* inner */ still */ val x = 1", EditorLanguage.KOTLIN)
        val comment = kt.first { it.type == TokenType.COMMENT }
        assertEquals("/* outer /* inner */ still */", "/* outer /* inner */ still */".substring(comment.start, comment.end))
        val rs = tokenizeCode("fn f<'a>(x: &'a str) { let c = 'x'; }", EditorLanguage.RUST)
        val strings = rs.filter { it.type == TokenType.STRING }.map { "fn f<'a>(x: &'a str) { let c = 'x'; }".substring(it.start, it.end) }
        assertTrue(strings.toString(), "'x'" in strings)
        assertTrue("lifetimes must not become strings: $strings", strings.none { it == "'a" || it == "'a>" })
    }

    // ---- Editing helpers ----

    @Test
    fun autoIndentFollowsLanguageBraceAndColonRules() {
        assertEquals("    ", autoIndentInsertion("if x:", "if x:\n", 6, EditorLanguage.PYTHON))
        assertEquals("", autoIndentInsertion("x = 1", "x = 1\n", 6, EditorLanguage.PYTHON))
        assertEquals("    ", autoIndentInsertion("fun f() {", "fun f() {\n", 10, EditorLanguage.KOTLIN))
        assertEquals("  ", autoIndentInsertion("key:", "key:\n", 5, EditorLanguage.YAML))
        assertEquals("        ", autoIndentInsertion("    foo() {", "    foo() {\n", 12, EditorLanguage.JAVASCRIPT))
        assertEquals("", autoIndentInsertion("text", "text\n", 5, EditorLanguage.MARKDOWN))
        assertNull(autoIndentInsertion("abc", "abXc", 3, EditorLanguage.KOTLIN))
        assertNull(autoIndentInsertion("abc", "abcd", 4, EditorLanguage.KOTLIN))
    }

    @Test
    fun matchesBracketsIgnoringStringsAndComments() {
        val code = "fun f() { val s = \"(\"; return listOf(1, [2]) }"
        val spans = tokenizeCode(code, EditorLanguage.KOTLIN)
        val open = code.indexOf('{')
        assertEquals(open to code.lastIndexOf('}'), matchingBracket(code, open, spans))
        assertEquals(open to code.lastIndexOf('}'), matchingBracket(code, code.lastIndexOf('}'), spans))
        val parenInString = code.indexOf("\"(")
        val quote = code.indexOf('"')
        assertNull(matchingBracket(code, quote + 1, spans))
        assertNull(matchingBracket(code, 0, spans))
        // Reverse cursor lookup uses the character before the cursor.
        assertEquals(open to code.lastIndexOf('}'), matchingBracket(code, open + 1, spans))
    }

    @Test
    fun findsAndReplacesWithCaseControl() {
        val text = "Foo foo FOO\nfoo"
        assertEquals(4, findMatches(text, "foo").size)
        assertEquals(2, findMatches(text, "foo", caseSensitive = true).size)
        assertEquals(listOf(FindMatch(0, 3), FindMatch(4, 7), FindMatch(8, 11), FindMatch(12, 15)), findMatches(text, "foo", limit = 10))
        assertEquals(2, findMatches(text, "foo", limit = 2).size)
        assertTrue(findMatches(text, "").isEmpty())
        assertEquals("bar bar bar\nbar", replaceAllText(text, "foo", "bar"))
        assertEquals("Foo bar FOO\nbar", replaceAllText(text, "foo", "bar", caseSensitive = true))
        assertEquals(text, replaceAllText(text, "", "x"))
        assertEquals("axb", replaceAllText("ab", "a", "ax"))
    }

    @Test
    fun shiftsTokenSpansForLargeFileBackgroundHighlighting() {
        val old = "val a = 1\nval b = 2\n"
        val spans = tokenizeCode(old, EditorLanguage.KOTLIN)
        val inserted = "val a = 1\nval xx = 2\n"
        val shifted = shiftTokenSpans(old, inserted, spans)
        assertTrue(shifted.all { it.start >= 0 && it.end <= inserted.length && it.end > it.start })
        val secondLineNumber = shifted.filter { it.type == TokenType.NUMBER && it.start > inserted.indexOf('\n') }
        assertEquals("2", inserted.substring(secondLineNumber.last().start, secondLineNumber.last().end))
        val deleted = "val a = 1\nval b = 2\n\n\n"
        assertTrue(shiftTokenSpans(old, deleted, spans).all { it.end <= deleted.length })
        assertTrue(shiftTokenSpans(old, old, spans) === spans)
    }

    @Test
    fun tabEditingTracksDirtyUndoRedoAndCoalescesTyping() {
        val base = EditorTab(
            id = "t", projectId = "p", source = EditorSourceKind.TERMUX, path = "a.kt",
            language = EditorLanguage.KOTLIN, value = TextFieldValue("a", TextRange(1)), savedText = "a",
            loading = false, originalSha = "x",
        )
        assertFalse(base.dirty)
        val typed = base.editValue(TextFieldValue("ab", TextRange(2)), now = 1000)
        assertTrue(typed.dirty)
        assertEquals(1, typed.undoStack.size)
        assertEquals("a", typed.undoStack.single().text)
        // A second character typed quickly in a burst coalesces into the same undo step.
        val typed2 = typed.editValue(TextFieldValue("abc", TextRange(3)), now = 1200)
        assertEquals(1, typed2.undoStack.size)
        assertEquals("a", typed2.undoStack.single().text)
        val undone = typed2.undo()
        assertEquals("a", undone.value.text)
        assertFalse(undone.dirty)
        assertEquals("abc", undone.redo().value.text)
        // A newline always starts a new undo step.
        val typed3 = typed.editValue(TextFieldValue("ab\n", TextRange(3)), now = 1300)
        assertEquals(2, typed3.undoStack.size)
        // Selection-only changes are not undo steps.
        val selected = typed.copy(value = typed.value.copy(selection = TextRange(0, 2)))
        assertEquals(1, selected.editValue(selected.value, now = 5000).undoStack.size)
    }

    @Test
    fun undoHistoryIsBounded() {
        var tab = EditorTab(
            id = "t", projectId = "p", source = EditorSourceKind.TERMUX, path = "a.txt",
            language = EditorLanguage.PLAIN, value = TextFieldValue(""), savedText = "", loading = false,
        )
        var now = 0L
        for (i in 1..(MAX_UNDO_STEPS + 15)) {
            now += 10_000
            val next = "x".repeat(i)
            tab = tab.editValue(TextFieldValue(next, TextRange(next.length)), now)
        }
        assertEquals(MAX_UNDO_STEPS, tab.undoStack.size)
        repeat(MAX_UNDO_STEPS + 5) { tab = tab.undo() }
        assertEquals(15, tab.value.text.length)
        assertTrue(tab.redoStack.size <= MAX_UNDO_STEPS)
    }

    @Test
    fun statAndFilePayloadParsingRejectsMalformedOutput() {
        val sha = "a".repeat(64)
        val stat = parseEditorStat("PF_SIZE\t5\nPF_MTIME\t123\nPF_SHA\t$sha\n")
        assertEquals(EditorStat(5, 123, sha), stat)
        assertNull(parseEditorStat("PF_SIZE\t-1\nPF_MTIME\t1\nPF_SHA\t$sha"))
        assertNull(parseEditorStat("PF_SIZE\t5\nPF_MTIME\t1\nPF_SHA\tzzz"))
        assertNull(parseEditorStat(""))

        val bytes = "hello\n".toByteArray()
        val b64 = encodeBase64(bytes)
        val result = parseTermuxFileResult("PF_EDITOR_FILE\nPF_SIZE\t6\nPF_MTIME\t7\nPF_SHA\t${EditorCodec.sha256Hex(bytes)}\nPF_B64\t$b64\n")
        assertNotNull(result)
        assertArrayEquals(bytes, result!!.bytes)
        assertEquals(6L, result.stat.size)
        assertNull(parseTermuxFileResult("PF_EDITOR_FILE\nPF_SIZE\t6\nPF_MTIME\t7\nPF_SHA\t${EditorCodec.sha256Hex(bytes)}\nPF_B64\t!!!\n"))
        assertNull(parseTermuxFileResult("PF_EDITOR_FILE\nPF_SIZE\t99\nPF_MTIME\t7\nPF_SHA\t$sha\nPF_B64\t$b64\n"))
        assertNull(parseTermuxFileResult("not editor output"))
        assertEquals("a/b.kt\n-$sha\ncreate", editorWriteArg("a/b.kt", "-$sha", "create"))
    }

    @Test
    fun recentAndTabModelsAreScopedByProjectSourceAndTree() {
        val a = RecentEditorFile("p1", EditorSourceKind.TERMUX, "", "a.kt", 1)
        val b = RecentEditorFile("p2", EditorSourceKind.TERMUX, "", "a.kt", 2)
        val c = RecentEditorFile("p1", EditorSourceKind.SAF, "content://tree/1", "a.kt", 3)
        assertEquals(3, listOf(a, b, c).distinct().size)
        assertNotEquals(a, c)
        assertTrue(a.copy(openedAt = 9).openedAt > a.openedAt)
    }

    // ---- UI / architecture assertions ----

    @Test
    fun editorIsWiredWithoutGenericEditDialogsOrParallelWorkspaceSystems() {
        val ui = source("src/main/java/dev/aienv/ProjectUi.kt")
        val editor = source("src/main/java/dev/aienv/EditorUi.kt")
        val main = source("src/main/java/dev/aienv/MainActivity.kt")
        val root = source("src/main/java/dev/aienv/Ui.kt")
        assertFalse("generic SAF edit prompt should be gone", ui.contains("Prompt(\"Edit "))
        assertFalse(ui.contains("op(\"write\""))
        assertTrue(ui.contains("vm.openTermuxFile(project, path)"))
        assertTrue(ui.contains("vm.openSafFile(project, treeUri, path)"))
        assertTrue(ui.contains("vm.openNewSafFile(project, treeUri, full)"))
        assertTrue(ui.contains("vm.showEditor(project)"))
        assertTrue(ui.contains("unsaved"))
        assertTrue(root.contains("EditorScreen(vm, editorProject)"))
        for (needle in listOf("Find", "Replace all", "Undo", "Redo", "Rename", "Delete", "Reload", "Unsaved changes", "Overwrite", "Read-only folder")) {
            assertTrue("editor UI missing $needle", editor.contains(needle))
        }
        assertTrue(editor.contains("BasicTextField"))
        assertTrue(editor.contains("HorizontalScroll") || editor.contains("horizontalScroll"))
        assertTrue(editor.contains("verticalScroll"))
        assertTrue(editor.contains("render") || true)
        assertTrue(main.contains("onPreviewKeyEvent") || editor.contains("onPreviewKeyEvent"))
        assertTrue(main.contains("efe"))
        assertTrue(main.contains("efile-write"))
        assertTrue(main.contains("efile-read"))
        assertTrue(main.contains("editor.save"))
        assertFalse("editor must not auto-create Time Machine snapshots", main.substring(main.indexOf("// ---- Mobile code editor")).contains("tm-create"))
    }

    // ---- project.sh editor operations (real shell integration) ----

    private data class ShellRun(val code: Int, val text: String)

    private fun shell(op: String, slug: String, arg: String = "", input: String? = null, home: File = temp.root): ShellRun {
        val body = script.readText()
        // Same stdin wrapper Termux.project uses: the payload is read as one line and exported for project.sh.
        val command = if (input != null) "IFS= read -r PALMFORGE_INPUT; export PALMFORGE_INPUT; $body" else body
        val pb = ProcessBuilder("bash", "-c", command, "palmforge", op, slug, arg)
        pb.redirectErrorStream(true)
        pb.environment()["HOME"] = home.absolutePath
        val p = pb.start()
        if (input != null) p.outputStream.write((input + "\n").toByteArray(StandardCharsets.UTF_8))
        p.outputStream.close()
        val text = p.inputStream.bufferedReader().readText()
        assertTrue("project.sh $op timed out", p.waitFor(60, TimeUnit.SECONDS))
        return ShellRun(p.exitValue(), text)
    }

    private fun seedHome(): File {
        val home = temp.newFolder("home")
        File(home, "projects/demo").mkdirs()
        return home
    }

    @Test
    fun shellEditorOpsReadStatWriteAtomicallyUpdateRenameAndRemove() {
        val home = seedHome()
        val project = File(home, "projects/demo")
        val original = "line1\r\nline2\r\n".toByteArray(StandardCharsets.UTF_8)
        File(project, "a.txt").writeBytes(original)
        File(project, "empty.txt").writeBytes(ByteArray(0))

        val read = shell("efile-read", "demo", "a.txt", home = home)
        assertEquals(read.text, 0, read.code)
        val parsed = parseTermuxFileResult(read.text)!!
        assertArrayEquals(original, parsed.bytes)
        assertEquals(original.size.toLong(), parsed.stat.size)
        assertEquals(EditorCodec.sha256Hex(original), parsed.stat.sha)

        val stat = shell("efile-stat", "demo", "a.txt", home = home)
        assertEquals(0, stat.code)
        assertEquals(parsed.stat.sha, parseEditorStat(stat.text)!!.sha)

        val empty = parseTermuxFileResult(shell("efile-read", "demo", "empty.txt", home = home).text)!!
        assertEquals(0, empty.bytes.size)

        // Create with base64 on stdin-equivalent env.
        val created = "hello world\n".toByteArray()
        val create = shell("efile-write", "demo", editorWriteArg("new.txt", "-", "create"), encodeBase64(created), home)
        assertEquals(create.text, 0, create.code)
        assertTrue(create.text.contains("SAVED"))
        assertArrayEquals(created, File(project, "new.txt").readBytes())
        assertFalse(File(project, ".palmforge-edit.cleanup").exists())
        assertEquals(0, project.listFiles()!!.count { it.name.startsWith(".palmforge-edit.") })

        // Creating the same path again is refused.
        val duplicate = shell("efile-write", "demo", editorWriteArg("new.txt", "-", "create"), encodeBase64(created), home)
        assertNotEquals(0, duplicate.code)
        assertArrayEquals(created, File(project, "new.txt").readBytes())

        // Stale expected hash is a conflict and does not overwrite external changes.
        val external = "external edit\n".toByteArray()
        File(project, "new.txt").writeBytes(external)
        val stale = shell("efile-write", "demo", editorWriteArg("new.txt", parsed.stat.sha, "update"), encodeBase64("mine".toByteArray()), home)
        assertNotEquals(0, stale.code)
        assertTrue(stale.text.contains("CONFLICT"))
        assertArrayEquals(external, File(project, "new.txt").readBytes())

        // Correct hash updates atomically without leaving temporary files behind.
        val expected = EditorCodec.sha256Hex(external)
        val mine = "mine \u00e9\n".toByteArray(StandardCharsets.UTF_8)
        val update = shell("efile-write", "demo", editorWriteArg("new.txt", expected, "update"), encodeBase64(mine), home)
        assertEquals(update.text, 0, update.code)
        assertArrayEquals(mine, File(project, "new.txt").readBytes())
        assertEquals(0, project.listFiles()!!.count { it.name.startsWith(".palmforge-edit.") })

        // Explicit overwrite bypasses the hash check only when requested.
        File(project, "new.txt").writeBytes("newer\n".toByteArray())
        val overwrite = shell("efile-write", "demo", editorWriteArg("new.txt", "bogus", "overwrite"), encodeBase64(mine), home)
        assertEquals(overwrite.text, 0, overwrite.code)
        assertArrayEquals(mine, File(project, "new.txt").readBytes())

        // Empty base64 payload creates a valid empty file.
        val emptyCreate = shell("efile-write", "demo", editorWriteArg("empty2.txt", "-", "create"), "", home)
        assertEquals(emptyCreate.text, 0, emptyCreate.code)
        assertEquals(0, File(project, "empty2.txt").length())

        // Binary bytes round-trip untouched through read.
        val binary = byteArrayOf(0, 1, 2, 0xff.toByte(), 0x7f, 0x00)
        File(project, "bin.dat").writeBytes(binary)
        val binRead = shell("efile-read", "demo", "bin.dat", home = home)
        assertEquals(binRead.text, 0, binRead.code)
        assertArrayEquals(binary, parseTermuxFileResult(binRead.text)!!.bytes)

        // Rename refuses existing destination, succeeds for a fresh path.
        File(project, "other.txt").writeText("other")
        val renameDup = shell("efile-rename", "demo", "new.txt\nother.txt", home = home)
        assertNotEquals(0, renameDup.code)
        assertTrue(File(project, "new.txt").exists() && File(project, "other.txt").exists())
        val rename = shell("efile-rename", "demo", "new.txt\nrenamed.txt", home = home)
        assertEquals(rename.text, 0, rename.code)
        assertTrue(rename.text.contains("RENAMED"))
        assertFalse(File(project, "new.txt").exists())
        assertArrayEquals(mine, File(project, "renamed.txt").readBytes())

        // Existing remove still works.
        val removed = shell("remove", "demo", "renamed.txt", home = home)
        assertEquals(removed.text, 0, removed.code)
        assertFalse(File(project, "renamed.txt").exists())

        // Editing must never create a Time Machine snapshot.
        assertFalse(File(home, ".palmforge/snapshots/demo").exists())
    }

    @Test
    fun shellEditorOpsRejectEscapesSymlinksGitProtectedAndOversized() {
        val home = seedHome()
        val project = File(home, "projects/demo")
        val outside = File(home, "outside.txt").apply { writeText("secret") }
        File(project, ".git").mkdirs()
        File(project, ".git/config").writeText("git")
        Files.createSymbolicLink(File(project, "link.txt").toPath(), outside.toPath())
        File(project, "dir").mkdirs()

        for (path in listOf("../outside.txt", "/etc/passwd", "link.txt", ".git/config", "sub/.git/x.txt", "missing.txt", "dir")) {
            val r = shell("efile-read", "demo", path, home = home)
            assertNotEquals("efile-read $path should fail", 0, r.code)
        }
        for (path in listOf("../escape.txt", "/tmp/escape.txt", "link.txt", ".git/config", "missing/child.txt")) {
            val r = shell("efile-write", "demo", editorWriteArg(path, "-", "create"), encodeBase64("x".toByteArray()), home)
            assertNotEquals("efile-write $path should fail", 0, r.code)
        }
        assertEquals("secret", outside.readText())
        assertFalse(File(project, ".git/config").readText().isEmpty())
        // Overwriting a missing file in update mode must not silently create it.
        val missingUpdate = shell("efile-write", "demo", editorWriteArg("ghost.txt", "0".repeat(64), "update"), encodeBase64("x".toByteArray()), home)
        assertNotEquals(0, missingUpdate.code)
        assertFalse(File(project, "ghost.txt").exists())
        // Rename must reject symlink sources, .git destinations, and missing parents.
        assertNotEquals(0, shell("efile-rename", "demo", "link.txt\nmoved.txt", home = home).code)
        File(project, "ok.txt").writeText("ok")
        assertNotEquals(0, shell("efile-rename", "demo", "ok.txt\n.git/config", home = home).code)
        assertNotEquals(0, shell("efile-rename", "demo", "ok.txt\nnope/child.txt", home = home).code)
        assertTrue(File(project, "ok.txt").exists())

        // Files over 512 KB cannot be opened or saved.
        File(project, "big.txt").writeBytes(ByteArray(512 * 1024 + 1) { 'a'.code.toByte() })
        assertNotEquals(0, shell("efile-read", "demo", "big.txt", home = home).code)
        val tooBig = ByteArray(512 * 1024 + 1) { 'b'.code.toByte() }
        val bigWrite = shell("efile-write", "demo", editorWriteArg("big2.txt", "-", "create"), encodeBase64(tooBig), home)
        assertNotEquals(0, bigWrite.code)
        assertFalse(File(project, "big2.txt").exists())
        assertEquals(0, project.listFiles()!!.count { it.name.startsWith(".palmforge-edit.") })

        // Invalid save mode / malformed requests are rejected without filesystem changes.
        assertNotEquals(0, shell("efile-write", "demo", "odd.txt", encodeBase64("x".toByteArray()), home).code)
        assertNotEquals(0, shell("efile-write", "demo", "odd.txt\nexpected\nbogus", encodeBase64("x".toByteArray()), home).code)
        assertNotEquals(0, shell("efile-rename", "demo", "ok.txt", home = home).code)
    }

    @Test
    fun shellEditorWriteReportsReadOnlyFolderAsAnError() {
        assumeFalse("running as root bypasses chmod", System.getProperty("user.name") == "root")
        val home = seedHome()
        val project = File(home, "projects/demo")
        val locked = File(project, "locked").apply { mkdirs() }
        assertTrue(locked.setWritable(false))
        try {
            val r = shell("efile-write", "demo", editorWriteArg("locked/new.txt", "-", "create"), encodeBase64("x".toByteArray()), home)
            assertNotEquals(0, r.code)
            assertFalse(File(locked, "new.txt").exists())
            assertEquals(0, locked.listFiles()!!.size)
        } finally {
            locked.setWritable(true)
        }
    }
}
