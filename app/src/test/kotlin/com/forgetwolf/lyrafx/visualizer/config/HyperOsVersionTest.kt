package com.forgetwolf.lyrafx.visualizer.config

import org.junit.Assert.assertEquals
import org.junit.Test

class HyperOsVersionTest {
    @Test fun identifiesBothInspectedReleases() {
        assertEquals(HyperOsVersion.HYPER3, HyperOsVersion.detect("OS3.0", "OS3.0.310.0.WNBCNXM.C11"))
        assertEquals(HyperOsVersion.HYPER4, HyperOsVersion.detect("OS4.0", "OS4.0.5.0.XOCCNXM"))
    }
    @Test fun missingFutureOrConflictingVersionDoesNotGuessFromAndroidSdk() {
        for (values in listOf(arrayOf(""), arrayOf("Android 17"), arrayOf("OS5.0"),
            arrayOf("V816.0.0"), arrayOf("OS3.0", "OS4.0"), arrayOf("NOTOS4.0"))) {
            assertEquals(HyperOsVersion.UNSUPPORTED, HyperOsVersion.detect(*values))
        }
    }
}
