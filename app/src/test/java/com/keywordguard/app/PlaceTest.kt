package com.keywordguard.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaceTest {

    @Test fun readsGoogleMapsCoordinates() {
        assertEquals(12.9716 to 77.5946, Place.parseCoordinates("12.9716, 77.5946"))
        assertEquals(-33.86 to 151.2, Place.parseCoordinates(" -33.86,151.2 "))
    }

    @Test fun rejectsBadCoordinates() {
        assertNull(Place.parseCoordinates("home"))
        assertNull(Place.parseCoordinates("12.97"))
        assertNull(Place.parseCoordinates("95, 77"))
        assertNull(Place.parseCoordinates("12, 200"))
    }

    @Test fun savesAndLoads() {
        val p = Place.new("Mom|s place", 12.9716, 77.5946, 250)
        val back = Place.fromLine(p.toLine())!!
        assertEquals("Mom s place", back.name)
        assertEquals(p.copy(name = "Mom s place"), back)
        assertNull(Place.fromLine("broken|line"))
    }
}
