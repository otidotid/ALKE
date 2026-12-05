package com.otidotid.alke.analytics

/** V4 deliberately reuses the V3 cardio core and existing +/-4 secondary budget.
 * It is a transparent wellness policy; no new age coefficient is clinically calibrated.
 * Timing refines the existing sleep group, aerobic exposure substitutes rather than stacks
 * with steps, and low FFMI shares the local metabolic budget (never stacked with AI).
 */
internal object FitnessAgeV4Candidate {
    const val VERSION = "fitness-age-v4-activity-timing-lean-policy-1"
    const val AI_VERSION = "fitness-age-v4-activity-timing-lean-ai-metabolic-1"
    private const val MOVEMENT_BUDGET = 1.28 // existing max protective steps offset
    private const val ACTIVITY_HALF_SATURATION = 150.0 // WHO guideline, not fitted half-saturation
    private const val LEAN_BUDGET = 0.5 // conservative policy cap, not a clinical age coefficient
    fun isV4(version: String?) = version == VERSION || version == AI_VERSION
    fun activityOffset(equivalentMinutes: Double?): Double? =
        FitnessAgeV3DoseResponse.credit(equivalentMinutes,ACTIVITY_HALF_SATURATION)
            ?.let { -MOVEMENT_BUDGET*it }
    fun leanOffset(lean: FitnessAgeV4Evidence.Lean): Double =
        LEAN_BUDGET*((lean.reference-lean.ffmi)/2.0).coerceIn(0.0,1.0)

    fun calculate(age: Double,v3: FitnessAgeV2Candidate.Result,daily: FitnessAgeV2Evidence.Daily,
                  timing: FitnessAgeV4Evidence.Timing?,lean: FitnessAgeV4Evidence.Lean?,
                  activity: FitnessAgeV4Evidence.Activity?): FitnessAgeV2Candidate.Result {
        val parts = v3.adjustments.associate { it.key to it.years }.toMutableMap()
        val scored = linkedSetOf<String>()
        val hours = daily.meanSleepHours?.takeIf { daily.sleepDays>=28 && it in 1.0..16.0 }
        val duration = daily.durationConsistency?.takeIf { it in 0.0..1.0 }
        // Split existing consistency weight; no extra sleep term. Timing is a proxy, not SRI.
        if (timing != null && hours != null && duration != null && "sleep_policy" in parts) {
            val blend = (duration+timing.consistency)/2.0
            val hazard = VitalityEngine.contributions(VitalityEngine.Inputs(
                chronoAge=age,sleepHours=hours,sleepConsistency=blend)).sumOf { it.lnHazard }
            parts["sleep_policy"] = (0.5*hazard/FitnessAgeV2Research.EXAMPLE_LOG_HAZARD_PER_YEAR).coerceIn(-1.5,1.5)
            scored.add("timing")
        }
        // Evidence of logged exercise is only a positive lower bound, not proof of sedentary time.
        // Do not add an independent cardio/steps bonus. Keep the more protective movement proxy.
        val observed = activity?.equivalentMinutesPerWeekLowerBound
        val exercise = activityOffset(observed)
        val priorSteps = parts["steps_policy"]
        if (exercise != null) {
            parts["steps_policy"] = minOf(priorSteps ?: 0.0,exercise)
            scored.add("activity")
        }
        // Low fat-free mass can temper the local metabolic component. Normal/high FFMI earns
        // no unlimited credit; muscle strength is not inferred. AI already uses body evidence.
        if (lean != null && !v3.metabolicAi) {
            val current = parts["metabolic_policy"] ?: 0.0
            parts["lean_policy"] = minOf(leanOffset(lean),(2.0-current).coerceAtLeast(0.0))
            scored.add("lean")
        }
        val strength = parts["strength_policy"] ?: 0.0
        val other = parts.filterKeys { it!="strength_policy" }.values.sum().coerceIn(-4.0,4.0)
        val delta = other+strength
        val core = v3.contrasts.single { it.key=="crf" }.years
        val result = (age+core+delta).coerceIn(20.0,80.0)
        val evidence = buildString {
            append("v4 scored=${scored.joinToString(",")}; ")
            append("v4 timing nights=${timing?.nights}; v4 timing pairs=${timing?.pairs}; ")
            append("v4 onset shift min=${timing?.onsetShiftMinutes}; v4 wake shift min=${timing?.wakeShiftMinutes}; ")
            append("v4 timing proxy=${timing?.consistency}; ")
            append("v4 FFMI=${lean?.ffmi}; v4 fat-free kg=${lean?.fatFreeKg}; v4 body date=${lean?.day}; ")
            append("v4 observed aerobic days=${activity?.days}; v4 equivalent min/week lower bound=$observed; ")
            append("v4 previous steps offset=$priorSteps; v4 aerobic candidate offset=$exercise; ")
            append("v4 activity summary=${activity?.summary().orEmpty()}; ")
            append("v4 zone model=${activity?.zoneModel}; ")
        }
        return v3.copy(estimatedAge=result,sensitivityLow=result,sensitivityHigh=result,
            adjustments=parts.map { FitnessAgeV2Candidate.Contrast(it.key,it.value) },
            adjustmentTotal=delta,algorithmVersion=if(v3.metabolicAi) AI_VERSION else VERSION,
            v4Evidence=evidence,v4Scored=scored)
    }
}
