package dev.aienv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {
    @Test fun blocksAreSeparated() {
        val out = parseMarkdown("## Title\ntext\n\n- one\n| a | b |\n|---|---|\n| 1 | 2 |\n```kotlin\nval x = 1")
        assertEquals(
            listOf(Block.Heading("Title"), Block.Paragraph("text"), Block.Item("•", "one"),
                Block.Table(listOf(listOf("a", "b"), listOf("1", "2"))), Block.Code("kotlin", "val x = 1")),
            out,
        )
    }

    @Test fun stepsInARowShareOneSummary() {
        val t = Transcript()
        t.thought("a", "Plan.")
        t.tool("1", "shell"); t.input("1", "ls"); t.done("1", (1..50).joinToString("\n"))
        t.tool("2", "read"); t.input("2", "a.txt")
        val group = parseMarkdown(t.render()).single() as Block.Activity
        assertEquals("1 command, 1 thought, 1 tool", group.summary)
        assertTrue(group.running)
        assertTrue("(10 earlier lines)" in (group.steps[1] as Block.Tool).detail)
        assertEquals("(12 earlier lines)\nc\nd", tailLines(listOf("(10 earlier lines)", "a", "b", "c", "d"), 2))
    }

    @Test fun agentActivityAndChangesAreRecognised() {
        val t = Transcript()
        t.tool("1", "bash"); t.input("1", "ls"); t.done("1", "a.txt")
        assertEquals(listOf(Block.Tool("bash", "done", "$ ls\na.txt")), parseMarkdown(t.render()))
        val diff = describeChanges(listOf(Change("a.kt", "modified", 1, 0, "+x")))
        assertEquals(Block.Code("a.kt (modified, +1 −0)", "+x"), parseMarkdown(diff).last())
    }
}
