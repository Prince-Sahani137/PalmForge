package dev.aienv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptTest {
    @Test fun deltasJoinAndTheFinalTextReplacesThem() {
        val t = Transcript()
        t.delta("a:0", "Hel"); t.delta("a:0", "lo")
        assertEquals("Hello", t.render())
        t.text("a:0", "Hello.")
        assertEquals("Hello.", t.render())
    }

    @Test fun toolStaysInPlaceAsItFinishes() {
        val t = Transcript()
        t.delta("a:0", "Looking.")
        t.tool("1", "shell"); t.input("1", "ls")
        t.delta("b:0", "Done.")
        assertTrue("shell: running" in t.render())
        t.done("1", "notes.txt")
        val out = t.render()
        assertTrue(out.indexOf("Looking.") < out.indexOf("shell: done"))
        assertTrue(out.indexOf("notes.txt") < out.indexOf("Done."))
    }

    @Test fun outputCannotBreakOutOfItsCodeBlock() {
        val t = Transcript()
        t.tool("1", "read"); t.done("1", "```\nx\n```")
        assertEquals(3, t.render().split("```").size)
    }

    @Test fun changesAreListedAndCapped() {
        assertEquals("", describeChanges(emptyList()))
        val many = (1..7).map { Change("f$it", "added", 1, 0, "+x") }
        assertTrue("and 2 more files" in describeChanges(many))
    }
}
