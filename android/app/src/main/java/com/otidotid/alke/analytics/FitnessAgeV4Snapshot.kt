package com.otidotid.alke.analytics

import com.otidotid.alke.data.ScoreInputProvenanceRow

/** Display/coach reads only from the exact published score, never current raw values. */
internal data class FitnessAgeV4Snapshot(
    val day: String,
    val timingNights: Double?,
    val onsetShift: Double?,
    val wakeShift: Double?,
    val ffmi: Double?,
    val fatFreeKg: Double?,
    val aerobicDays: Double?,
    val equivalentMinutes: Double?,
    val timingScored: Boolean,
    val leanScored: Boolean,
    val activityScored: Boolean,
    val activitySummary: String?,
    val zoneModel: String?,
) {
    companion object {
        fun from(trace: ScoreInputProvenanceRow?,device: String,day: String): FitnessAgeV4Snapshot? {
            val t=trace ?: return null
            if (t.key!="fitness_age" || t.deviceId!=device || t.day!=day || !FitnessAgeV4Candidate.isV4(t.algorithmVersion)) return null
            val s=t.observedInputs.orEmpty()
            fun value(key: String): String? = s.substringAfter("$key=", "").substringBefore(";").trim()
                .takeIf { it.isNotBlank() && it!="null" }
            fun number(key: String,range: ClosedFloatingPointRange<Double>): Double? =
                value(key)?.toDoubleOrNull()?.takeIf { it.isFinite() && it in range }
            val scored=value("v4 scored").orEmpty().split(",").toSet()
            val steps=number("v4 previous steps offset",-1.5..1.5)
            val activity=number("v4 aerobic candidate offset",-1.28..0.0)
            return FitnessAgeV4Snapshot(day,
                number("v4 timing nights",14.0..90.0),number("v4 onset shift min",0.0..720.0),
                number("v4 wake shift min",0.0..720.0),number("v4 FFMI",8.0..40.0),
                number("v4 fat-free kg",10.0..350.0),number("v4 observed aerobic days",0.0..89.0),
                number("v4 equivalent min/week lower bound",0.0..10080.0),
                "timing" in scored,"lean" in scored,"activity" in scored && activity!=null && (steps==null || activity<steps),
                value("v4 activity summary")?.take(1800),value("v4 zone model")?.take(160))
        }
    }
}
