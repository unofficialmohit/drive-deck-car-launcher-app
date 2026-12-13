package com.drivedeck.launcher.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    @Test fun parsesVersionsIgnoringSuffixes() {
        assertEquals(listOf(1, 0, 1), Updater.parse("1.0.1"))
        assertEquals(listOf(1, 0, 1), Updater.parse("1.0.1-debug"))
        assertEquals(emptyList<Int>(), Updater.parse("beta"))
    }

    @Test fun comparesNumerically() {
        assertTrue(Updater.compare(Updater.parse("1.0.10"), Updater.parse("1.0.9")) > 0)
        assertTrue(Updater.compare(Updater.parse("1.1"), Updater.parse("1.0.5")) > 0)
        assertEquals(0, Updater.compare(Updater.parse("1.0"), Updater.parse("1.0.0")))
        assertTrue(Updater.compare(Updater.parse("1.0.0"), Updater.parse("1.0.1-debug")) < 0)
    }
}
