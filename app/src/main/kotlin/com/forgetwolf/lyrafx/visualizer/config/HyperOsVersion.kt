package com.forgetwolf.lyrafx.visualizer.config

enum class HyperOsVersion { HYPER3, HYPER4, UNSUPPORTED;
    companion object {
        fun detect(vararg properties: String): HyperOsVersion {
            val majors = properties.mapNotNull {
                Regex("(?:^|[^A-Za-z0-9])OS([0-9]+)(?:\\.|$)", RegexOption.IGNORE_CASE)
                    .find(it.trim())?.groupValues?.get(1)?.toIntOrNull()
            }.toSet()
            return when (majors.singleOrNull()) {
                3 -> HYPER3
                4 -> HYPER4
                else -> UNSUPPORTED
            }
        }
    }
}
