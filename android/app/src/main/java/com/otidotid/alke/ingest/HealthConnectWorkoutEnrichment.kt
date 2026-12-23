package com.otidotid.alke.ingest

import com.otidotid.alke.data.WorkoutRow

/** Exact session backfills, plus an explicitly typed run's legacy key migration. */
internal object HealthConnectWorkoutEnrichment {
    data class Change(val original:WorkoutRow,val incoming:WorkoutRow)
    data class Plan(val additions:List<WorkoutRow>,val updates:List<WorkoutRow>,val changes:List<Change>)
    fun merge(prior:WorkoutRow,record:WorkoutRow):WorkoutRow = prior.copy(
        avgHr=prior.avgHr ?: record.avgHr, maxHr=prior.maxHr ?: record.maxHr,
        distanceM=prior.distanceM?.takeIf { it.isFinite() && it>0.0 } ?: record.distanceM ?: prior.distanceM,
        routePolyline=prior.routePolyline ?: record.routePolyline,
        energyKcal=prior.energyKcal ?: record.energyKcal,
    )
    fun split(imported: List<WorkoutRow>, existing: List<WorkoutRow>,
              legacySports:List<String> = imported.map { it.sport }):Plan {
        require(legacySports.size==imported.size)
        val byKey=existing.filter { it.source.equals("health-connect",true) }
            .associateBy { Triple(it.deviceId,it.startTs,it.sport) }
        val additions=mutableListOf<WorkoutRow>(); val updates=mutableListOf<WorkoutRow>(); val changes=mutableListOf<Change>()
        imported.forEachIndexed { i, record ->
            val exact=byKey[Triple(record.deviceId,record.startTs,record.sport)]
            val legacy=if (record.sport in setOf("Running","Treadmill run") && exact==null)
                byKey[Triple(record.deviceId,record.startTs,legacySports[i])] else null
            val old=exact ?: legacy
            if(old==null) additions.add(record)
            else if(old.endTs==record.endTs) {
                val patched=merge(old,record)
                if(patched!=old || old.sport!=record.sport) {
                    updates.add(patched)
                    changes.add(Change(old,record))
                }
            }
        }
        return Plan(additions,updates,changes)
    }
}
