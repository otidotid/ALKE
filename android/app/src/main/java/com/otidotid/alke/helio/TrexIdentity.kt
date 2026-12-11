package com.otidotid.alke.helio

/** Zepp OS official device list: T-Rex Ultra 2 variants 10879232, 10879233, 10879235.
 * Ref: https://github.com/zepp-health/zeppos-docs/blob/main/docs/reference/related-resources/device-list.mdx
 * No Helio model fallback; an unknown advertising alias can still be connected via a verified bound MAC.
 */
internal object TrexIdentity {
    fun acceptsSource(source: Int): Boolean = source in setOf(10879232, 10879233, 10879235)
    fun acceptsName(name: String): Boolean {
        val normalized = name.lowercase(java.util.Locale.ROOT).filter { it.isLetterOrDigit() }
        return normalized == "amazfittrexultra2" || normalized == "trexultra2"
    }
}
