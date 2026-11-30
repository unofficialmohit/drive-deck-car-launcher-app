package com.drivedeck.launcher.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class FavouritesTest {
    @Test fun keepsOrderDropsDuplicatesAndCapsAtSix() {
        val s = Settings(
            favouriteApps = listOf("a/A", "b/B", "a/A", "", "c/C", "d/D", "e/E", "f/F", "g/G"),
        ).normalized()
        assertEquals(listOf("a/A", "b/B", "c/C", "d/D", "e/E", "f/F"), s.favouriteApps)
    }

    @Test fun emptyByDefault() {
        assertEquals(emptyList<String>(), Settings().normalized().favouriteApps)
    }
}
