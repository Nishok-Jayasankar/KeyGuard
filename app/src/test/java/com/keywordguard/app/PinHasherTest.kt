package com.keywordguard.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinHasherTest {

    @Test fun verifiesCorrectPinOnly() {
        val salt = PinHasher.newSalt()
        val hash = PinHasher.hash("4821", salt)
        assertTrue(PinHasher.verify("4821", salt, hash))
        assertFalse(PinHasher.verify("4822", salt, hash))
        assertFalse(PinHasher.verify("4821", "", hash))
    }

    @Test fun saltMakesHashesDiffer() {
        assertNotEquals(PinHasher.hash("4821", PinHasher.newSalt()), PinHasher.hash("4821", PinHasher.newSalt()))
    }

    @Test fun pinRule() {
        assertTrue(PinHasher.isValidPin("1234"))
        assertTrue(PinHasher.isValidPin("12345678"))
        assertFalse(PinHasher.isValidPin("123"))
        assertFalse(PinHasher.isValidPin("123456789"))
        assertFalse(PinHasher.isValidPin("12a4"))
    }

    @Test fun lockoutGrows() {
        assertEquals(0L, PinHasher.lockoutMillis(2))
        assertEquals(30_000L, PinHasher.lockoutMillis(3))
        assertEquals(60_000L, PinHasher.lockoutMillis(6))
        assertEquals(10 * 60_000L, PinHasher.lockoutMillis(60))
    }
}
