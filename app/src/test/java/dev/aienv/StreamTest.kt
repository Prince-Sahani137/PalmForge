package dev.aienv

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class StreamTest {
    @Test fun completeStreamsPass() {
        assertNull(streamProblem(true, "", true))
        assertNull(streamProblem(false, "stop", false))
        assertNull(streamProblem(false, "tool_calls", true))
    }

    @Test fun incompleteStreamsFail() {
        assertNotNull(streamProblem(false, "", false))
        assertNotNull(streamProblem(false, "", true))
        assertNotNull(streamProblem(true, "length", true))
    }
}
