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

    @Test fun thinkingIsTimedAndCanBeRemoved() {
        var now = 1_000L
        val t = Transcript { now }
        t.reasoning("a:0", "Look at ")
        t.reasoning("a:0", "the files.")
        assertTrue(t.render().startsWith("◆ Thinking"))
        now = 2_600L
        t.thought("a:0", "Look at the files.")
        t.text("a:0", "Done.")
        assertTrue(t.render().startsWith("◆ Thought · 1.6s"))
        assertEquals("Done.", withoutThoughts(t.render()))
    }

    @Test fun runningCommandsShowOutputUntilTheyFinish() {
        val t = Transcript()
        t.tool("1", "shell"); t.input("1", "make")
        t.stream("1", "\u001B[32mstep 1\u001B[0m\n")
        assertTrue("$ make\nstep 1" in t.render())
        t.done("1", "finished")
        t.stream("1", "late")
        assertTrue("finished" in t.render() && "late" !in t.render())
    }

    @Test fun changesAreListedAndCapped() {
        assertEquals("", describeChanges(emptyList()))
        val many = (1..7).map { Change("f$it", "added", 1, 0, "+x") }
        assertTrue("and 2 more files" in describeChanges(many))
    }
}
