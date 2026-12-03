package com.example.kws

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordMatcherTest {

    @Test
    fun `exact Hey Mona matches with full confidence and no trailing command`() {
        val result = WakeWordMatcher.match("Hey Mona")
        assertTrue(result.matched)
        assertEquals("hey mona", result.matchedPhrase)
        assertEquals(1.0f, result.confidence, 0.01f)
        assertNull(result.trailingCommand)
    }

    @Test
    fun `Hey Mona with trailing command extracts command cleanly`() {
        val result = WakeWordMatcher.match("Hey Mona, turn on the flashlight!")
        assertTrue(result.matched)
        assertEquals("hey mona", result.matchedPhrase)
        assertEquals("turn on the flashlight", result.trailingCommand)
    }

    @Test
    fun `phonetic near misses like Hey Moana and Hay Mona match`() {
        assertTrue(WakeWordMatcher.match("hey moana").matched)
        assertTrue(WakeWordMatcher.match("hay mona open youtube").matched)
        assertEquals("open youtube", WakeWordMatcher.match("hay mona open youtube").trailingCommand)
        assertTrue(WakeWordMatcher.match("a mona").matched)
    }

    @Test
    fun `unrelated phrases do not falsely trigger`() {
        assertFalse(WakeWordMatcher.match("hey siri").matched)
        assertFalse(WakeWordMatcher.match("hello world").matched)
        assertFalse(WakeWordMatcher.match("open whatsapp and send message").matched)
        assertFalse(WakeWordMatcher.match("").matched)
    }
}
