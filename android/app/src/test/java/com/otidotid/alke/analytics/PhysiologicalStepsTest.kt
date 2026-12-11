package com.otidotid.alke.analytics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class PhysiologicalStepsTest {

    @Test fun nextOnsetWinsAndCurrentCycleFallsBackToNow() {
        val starts = mapOf(
            "2026-08-20" to 1_000L,
            "2026-08-21" to 2_000L,
        )

        assertEquals(2_000L, PhysiologicalSteps.cycleEnd("2026-08-20", starts, now = 2_500L))
        assertEquals(2_500L, PhysiologicalSteps.cycleEnd("2026-08-21", starts, now = 2_500L))
    }

    @Test fun mainSleepOnsetWinsOverASeparateDaytimeNap() {
        fun utc(day: Int, hour: Int, minute: Int = 0) =
            LocalDateTime.of(2026, 8, day, hour, minute).toEpochSecond(ZoneOffset.UTC)
        val blocks = listOf(
            PhysiologicalSteps.SleepBlock(utc(21, 14), utc(21, 15)),
            PhysiologicalSteps.SleepBlock(utc(21, 2, 57), utc(21, 10, 15)),
        )

        assertEquals(
            utc(21, 2, 57),
            PhysiologicalSteps.mainSleepOnset(blocks, tzOffsetSeconds = 0, habitualMidsleepSec = null),
        )
    }

    @Test fun napOnlyNeverOpensACycleEvenWhenItIsLong() {
        fun utc(hour: Int) = LocalDateTime.of(2026, 8, 21, hour, 0).toEpochSecond(ZoneOffset.UTC)

        assertNull(
            PhysiologicalSteps.mainSleepOnset(
                listOf(
                    PhysiologicalSteps.SleepBlock(
                        utc(1),
                        utc(9),
                        kind = PhysiologicalSteps.SleepKind.NAP,
                    ),
                    PhysiologicalSteps.SleepBlock(
                        utc(13),
                        utc(19),
                        kind = PhysiologicalSteps.SleepKind.NAP,
                    ),
                ),
                tzOffsetSeconds = 0,
                habitualMidsleepSec = null,
            ),
        )
    }

    @Test fun productionClassificationRejectsShortOrDaytimeNapShapes() {
        fun utc(hour: Int) = LocalDateTime.of(2026, 8, 21, hour, 0).toEpochSecond(ZoneOffset.UTC)
        val classified = PhysiologicalSteps.classifyForCycle(
            listOf(
                PhysiologicalSteps.SleepBlock(utc(1), utc(8), id = "night"),
                // Keep this clearly separate from the main night. A fragment beginning at 09:00 after
                // a one-hour wake is deliberately treated as a continuation of an interrupted night.
                PhysiologicalSteps.SleepBlock(utc(11), utc(13), id = "short"),
                PhysiologicalSteps.SleepBlock(utc(13), utc(19), id = "daytime"),
            ),
            tzOffsetSeconds = 0,
            habitualMidsleepSec = null,
        ).associate { it.id to it.kind }

        assertEquals(PhysiologicalSteps.SleepKind.MAIN_SLEEP, classified["night"])
        assertEquals(PhysiologicalSteps.SleepKind.NAP, classified["short"])
        assertEquals(PhysiologicalSteps.SleepKind.NAP, classified["daytime"])
    }

    @Test fun longDaytimeNapCannotHideAShorterValidMainNight() {
        fun utc(day: Int, hour: Int, minute: Int = 0) =
            LocalDateTime.of(2026, 8, day, hour, minute).toEpochSecond(ZoneOffset.UTC)
        val classified = PhysiologicalSteps.classifyForCycle(
            listOf(
                PhysiologicalSteps.SleepBlock(utc(21, 1), utc(21, 4, 30), id = "night"),
                PhysiologicalSteps.SleepBlock(utc(21, 13), utc(21, 19), id = "nap"),
            ),
            0,
            null,
        ).associate { it.id to it.kind }

        assertEquals(PhysiologicalSteps.SleepKind.MAIN_SLEEP, classified["night"])
        assertEquals(PhysiologicalSteps.SleepKind.NAP, classified["nap"])
    }

    @Test fun earlyBedtimeCrossingMidnightStartsNewCycleAtPositiveOffset() {
        val offset = ZoneOffset.ofHours(7)
        val previous = LocalDateTime.of(2026, 8, 19, 21, 0).toEpochSecond(offset)
        val start = LocalDateTime.of(2026, 8, 20, 19, 30).toEpochSecond(offset)
        val end = LocalDateTime.of(2026, 8, 21, 5, 0).toEpochSecond(offset)
        val now = LocalDateTime.of(2026, 8, 21, 12, 0).toEpochSecond(offset)
        val picked = PhysiologicalSteps.mainSleepOnset(
            listOf(PhysiologicalSteps.SleepBlock(start, end)), offset.totalSeconds.toLong(), null)
        assertEquals(start, picked)
        assertEquals(
            listOf(
                PhysiologicalSteps.CycleWindow("previous", previous, start),
                PhysiologicalSteps.CycleWindow("current", start, now),
            ),
            PhysiologicalSteps.cycleWindows(listOf(
                PhysiologicalSteps.CycleBoundary("previous", previous),
                PhysiologicalSteps.CycleBoundary("current", requireNotNull(picked)),
            ), now),
        )
    }

    @Test fun longEveningNapEndingBeforeMidnightStillCannotOpenCycle() {
        val start = LocalDateTime.of(2026, 8, 20, 15, 0).toEpochSecond(ZoneOffset.UTC)
        val end = LocalDateTime.of(2026, 8, 20, 23, 0).toEpochSecond(ZoneOffset.UTC)
        assertNull(PhysiologicalSteps.mainSleepOnset(
            listOf(PhysiologicalSteps.SleepBlock(start, end)), 0, null))
    }

    @Test fun explicitlyClassifiedNapCrossingMidnightRemainsNap() {
        val start = LocalDateTime.of(2026, 8, 20, 19, 0).toEpochSecond(ZoneOffset.UTC)
        val end = LocalDateTime.of(2026, 8, 21, 2, 0).toEpochSecond(ZoneOffset.UTC)
        assertNull(PhysiologicalSteps.mainSleepOnset(
            listOf(PhysiologicalSteps.SleepBlock(start, end, kind = PhysiologicalSteps.SleepKind.NAP)), 0, null))
    }

    @Test fun learnedDaytimeSleepOpensCycleWithoutCrossingMidnight() {
        val start = LocalDateTime.of(2026, 8, 21, 11, 0).toEpochSecond(ZoneOffset.UTC)
        val end = start + 7 * 3600L
        assertEquals(start, PhysiologicalSteps.mainSleepOnset(listOf(PhysiologicalSteps.SleepBlock(start, end)), 0, 14 * 3600L))
    }

    @Test fun explicitMainSleepOverridesClockAndDurationAndNapNeverResets() {
        val start = LocalDateTime.of(2026, 8, 21, 13, 0).toEpochSecond(ZoneOffset.UTC)
        val main = PhysiologicalSteps.SleepBlock(start, start + 2 * 3600L, kind = PhysiologicalSteps.sleepKind("MAIN_SLEEP"))
        val nap = PhysiologicalSteps.SleepBlock(start + 4 * 3600L, start + 8 * 3600L, kind = PhysiologicalSteps.sleepKind("NAP"))
        assertEquals(start, PhysiologicalSteps.mainSleepOnset(listOf(main, nap), 0, null))
        assertNull(PhysiologicalSteps.mainSleepOnset(listOf(nap), 0, null))
    }

    @Test fun historicalWindowsHaveOnlySleepBoundariesAndKeepTheLastOneOpen() {
        assertEquals(
            listOf(
                PhysiologicalSteps.CycleWindow("night-a", 1_000, 2_000),
                PhysiologicalSteps.CycleWindow("night-b", 2_000, 9_000),
            ),
            PhysiologicalSteps.cycleWindows(
                listOf(
                    PhysiologicalSteps.CycleBoundary("night-a", 1_000),
                    PhysiologicalSteps.CycleBoundary("night-b", 2_000),
                ),
                now = 9_000,
            ),
        )
    }

    @Test fun ownerSegmentsFollowResolvedCalendarOwnersWithoutCrossDeviceSeams() {
        assertEquals(
            listOf(
                PhysiologicalSteps.OwnerSegment("strap-a", 1_000, 86_400),
                PhysiologicalSteps.OwnerSegment("strap-b", 86_400, 172_800),
                PhysiologicalSteps.OwnerSegment("strap-a", 172_800, 200_000),
            ),
            PhysiologicalSteps.ownerSegments(
                PhysiologicalSteps.CycleWindow("night", 1_000, 200_000),
                ownerByDay = mapOf(
                    "1970-01-01" to "strap-a",
                    "1970-01-02" to "strap-b",
                    "1970-01-03" to "strap-a",
                ),
                tzOffsetSeconds = 0,
                fallbackOwner = "strap-a",
            ),
        )
    }

    @Test fun middayReAddSwitchesOwnersAtRawCoverageBoundaryAndOverlapNeverDoubles() {
        val window = PhysiologicalSteps.CycleWindow("night", 0, 86_400)
        assertEquals(
            listOf(
                PhysiologicalSteps.OwnerSegment("strap-a", 0, 14 * 3_600L),
                PhysiologicalSteps.OwnerSegment("strap-b", 14 * 3_600L, 86_400),
            ),
            PhysiologicalSteps.ownerSegmentsFromCoverage(
                window,
                listOf(
                    PhysiologicalSteps.OwnerCoverage("strap-a", 0, 86_400, priority = 1),
                    PhysiologicalSteps.OwnerCoverage("strap-b", 14 * 3_600L, 86_400, priority = 0),
                ),
                fallbackOwner = "strap-a",
            ),
        )
        assertEquals(
            listOf(PhysiologicalSteps.OwnerSegment("strap-b", 0, 86_400)),
            PhysiologicalSteps.ownerSegmentsFromCoverage(
                window,
                listOf(
                    PhysiologicalSteps.OwnerCoverage("strap-a", 0, 86_400, 1),
                    PhysiologicalSteps.OwnerCoverage("strap-b", 0, 86_400, 0),
                ),
                "strap-a",
            ),
        )
    }

    @Test fun onlyCycleOnsetMayReadAPredecessorNeverANewOwnerSeam() {
        assertEquals(true, PhysiologicalSteps.shouldReadCounterPredecessor(segmentIndex = 0))
        assertEquals(false, PhysiologicalSteps.shouldReadCounterPredecessor(segmentIndex = 1))
        assertEquals(false, PhysiologicalSteps.shouldReadCounterPredecessor(segmentIndex = 2))
    }

    @Test fun internalRadioGapDoesNotSwitchAwayFromTheHigherPriorityOwner() {
        // Coverage is deliberately first..last, not a list of sample runs. A radio/sample hole inside
        // strap-b's observed span therefore creates no seam at which concurrently worn strap-a can win.
        assertEquals(
            listOf(PhysiologicalSteps.OwnerSegment("strap-b", 0, 86_400)),
            PhysiologicalSteps.ownerSegmentsFromCoverage(
                PhysiologicalSteps.CycleWindow("night", 0, 86_400),
                listOf(
                    PhysiologicalSteps.OwnerCoverage("strap-a", 0, 86_400, priority = 1),
                    // Its first and last samples surround an internal 10-minute radio gap.
                    PhysiologicalSteps.OwnerCoverage("strap-b", 0, 86_400, priority = 0),
                ),
                fallbackOwner = "strap-b",
            ),
        )
    }

}
