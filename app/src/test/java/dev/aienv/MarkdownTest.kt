package dev.aienv

import org.junit.Assert.assertEquals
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

    @Test fun agentActivityAndChangesAreRecognised() {
        val t = Transcript()
        t.tool("1", "bash"); t.input("1", "ls"); t.done("1", "a.txt")
        assertEquals(listOf(Block.Tool("bash", "done", "ls\na.txt")), parseMarkdown(t.render()))
        val diff = describeChanges(listOf(Change("a.kt", "modified", 1, 0, "+x")))
        assertEquals(Block.Code("a.kt (modified, +1 −0)", "+x"), parseMarkdown(diff).last())
    }
}
