package com.otidotid.alke.analytics

/** Whole-day fallback is never added to a minute-based total.
 * A candidate with uncovered minutes is not silently promoted to a complete daily count.
 */
internal object WearAwareStepsSelection {
    data class Reading(val value: Int, val source: String, val estimated: Boolean, val partial: Boolean = false, val wearVerified: Boolean = false)
    data class Candidate(val value: Int, val covered: Int, val expected: Int, val helio: Int, val whoop: Int) {
        fun valid() = value >= 0 && expected in 1..1500 && covered in 1..expected &&
            helio >= 0 && whoop >= 0 && helio + whoop <= covered
        fun reading(): Reading {
            val source = when {
                helio > 0 && whoop > 0 -> "WHOOP + Helio (est.)"
                whoop > 0 -> "WHOOP (est.)"
                helio > 0 -> "Helio"
                else -> "Wear verified"
            }
            return Reading(value, source + if (covered < expected) " · partial" else "", whoop > 0, covered < expected, true)
        }
    }

    fun choose(candidate: Candidate?, measured: Reading?, imported: Reading?, legacyEstimate: Reading?, helioPartial: Reading?): Reading? {
        val valid = candidate?.takeIf { it.valid() }
        if (valid != null && valid.covered == valid.expected) return valid.reading()
        return measured ?: imported ?: legacyEstimate?.let {
            if (valid != null || helioPartial != null) it.copy(source = "On-device · legacy estimate")
            else it
        } ?: valid?.reading() ?: helioPartial
    }
}
