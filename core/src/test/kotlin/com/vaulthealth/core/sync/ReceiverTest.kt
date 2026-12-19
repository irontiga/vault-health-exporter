package com.vaulthealth.core.sync

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ReceiverTest {
    @Test fun acceptsHttpsBasesOnly() {
        assertTrue(Receiver.validBase("https://example.org:9445/private"))
        for (bad in listOf("http://example.org", "https:///bad", "file:///data",
            "https://token@host", "https://host?token=x", "https://host/#frag",
            "https://host:90000", "https://example.org/../admin", "https://foo\\@host")) {
            assertFalse(Receiver.validBase(bad), bad)
        }
        assertFalse(Receiver.validToken("line\nbreak"))
        assertTrue(Receiver.validToken("abc-123_!"))
    }

    @Test fun requiresExplicitTopLevelMatch() {
        assertEquals(true, Receiver.matches("""{ "match" : true, "extra": 1 }"""))
        assertEquals(false, Receiver.matches("""{"match":false}"""))
        for (bad in listOf("{}", "null", """{"match":"true"}""", """{"nested":{"match":true}}""",
            """{"match":true""", "<html>")) assertNull(Receiver.matches(bad))
    }
}
