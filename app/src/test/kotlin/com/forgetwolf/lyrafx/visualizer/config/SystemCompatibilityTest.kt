package com.forgetwolf.lyrafx.visualizer.config

import org.junit.Assert.*
import org.junit.Test

class SystemCompatibilityTest {
    @Test fun lineageOnXiaomiDoesNotEnableHyperOsOrIsland() {
        val target = SystemCompatibility.detect(35, "22.2-20250725-NIGHTLY-unicorn", "OS4.0.5.0")
        assertTrue(target.lineageLegacy)
        assertEquals(HyperOsVersion.UNSUPPORTED, target.hyperOs)
        assertFalse(target.supportsIsland)
    }
    @Test fun unknownLineageAndAndroidReleasesFailClosed() {
        assertFalse(SystemCompatibility.detect(36, "22.2-test").supported)
        assertFalse(SystemCompatibility.detect(35, "23.0-test", "OS4.0").supported)
        assertFalse(SystemCompatibility.detect(35, "22.20-test").supported)
        assertFalse(SystemCompatibility.detect(35, "").supported)
    }
    @Test fun islandIsOnlyExposedOnHyperOs4() {
        assertTrue(SystemCompatibility.detect(37, "", "OS4.0", "OS4.0.5.0").supportsIsland)
        assertFalse(SystemCompatibility.detect(35, "", "OS3.0").supportsIsland)
        assertFalse(SystemCompatibility.detect(35, "", "OS4.0", "OS3.0").supportsIsland)
    }
}
