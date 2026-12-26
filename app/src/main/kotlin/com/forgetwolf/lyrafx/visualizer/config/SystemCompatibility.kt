package com.forgetwolf.lyrafx.visualizer.config

/** Explicitly scoped to inspected host contracts; a Xiaomi fingerprint alone is not HyperOS. */
internal data class SystemCompatibility(val hyperOs: HyperOsVersion, val lineageLegacy: Boolean) {
    val supported get() = hyperOs != HyperOsVersion.UNSUPPORTED || lineageLegacy
    val supportsIsland get() = hyperOs == HyperOsVersion.HYPER4 && !lineageLegacy
    companion object {
        fun detect(sdk: Int, lineage: String, vararg hyperProperties: String): SystemCompatibility {
            if (lineage.isNotBlank()) return SystemCompatibility(HyperOsVersion.UNSUPPORTED,
                sdk == 35 && (lineage == "22.2" || lineage.startsWith("22.2-")))
            return SystemCompatibility(HyperOsVersion.detect(*hyperProperties), false)
        }
    }
}
