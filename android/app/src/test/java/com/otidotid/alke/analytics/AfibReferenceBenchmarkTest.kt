package com.otidotid.alke.analytics

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Runs the same Kotlin candidate that the app uses, not a Python look-alike.
 * Reports homogeneous annotated ECG windows only; mixed/unknown are excluded
 * explicitly. Unusable intervals are abstentions and never become true negatives.
 */
class AfibReferenceBenchmarkTest {
    private data class Row(val dataset: String,val record: String,val start: Long,
                           val label: String,val ectopy: Int,val result: Boolean?,val rdrComparator: Boolean?)
    private data class Counts(var tp:Int=0,var tn:Int=0,var fp:Int=0,var fn:Int=0,
                              var rejectedAf:Int=0,var rejectedNonAf:Int=0,var mixed:Int=0) {
        fun add(label:String,result:Boolean?) {
            when(label) {
                "AF" -> if(result==null) rejectedAf++ else if(result) tp++ else fn++
                "NON_AF" -> if(result==null) rejectedNonAf++ else if(result) fp++ else tn++
                else -> mixed++
            }
        }
        private fun ratio(a:Int,b:Int)= if(b==0) Double.NaN else a.toDouble()/b
        val sensitivity get()=ratio(tp,tp+fn)
        val sensitivityAll get()=ratio(tp,tp+fn+rejectedAf)
        val specificity get()=ratio(tn,tn+fp)
        val coverage get()=ratio(tp+tn+fp+fn,tp+tn+fp+fn+rejectedAf+rejectedNonAf)
        fun csv()=listOf(tp,tn,fp,fn,rejectedAf,rejectedNonAf,mixed,
            sensitivity,sensitivityAll,specificity,coverage).joinToString(",")
    }
    @Test fun ecgReferenceWindows() {
        val input = System.getenv("ALKE_AFIB_REFERENCE_TSV")
        val exploratoryApproved = System.getenv("ALKE_AFIB_EXPLORATORY_APPROVED") == "true"
        if (exploratoryApproved) assertTrue("Approved exploratory run requires reference fixture", !input.isNullOrBlank())
        assumeTrue("Run with the versioned PhysioNet reference fixture", !input.isNullOrBlank())
        val rows = File(requireNotNull(input)).useLines { lines -> lines.drop(1).map { line ->
            val a=line.split('\t')
            val intervals=if(a[5]=="-") emptyList() else a[5].split(',').map{it.toInt()}
            val evidence = AfibScreen.evaluate(intervals, includeResearchComparator = true)
            Row(a[0],a[1],a[2].toLong(),a[3],a[4].toInt(),evidence?.takeIf { it.assessable }?.matches,evidence?.takeIf { it.rdrBlocks > 0 }?.rdrComparatorMatches)
        }.toList() }
        val report=StringBuilder("dataset,unit,tp,tn,fp,fn,rejected_af,rejected_non_af,mixed_or_unknown,sensitivity_eligible,sensitivity_all_af,specificity_eligible,coverage\n")
        val failures=mutableListOf<String>()
        val exploratoryFailures=mutableListOf<String>()
        // User-approved retrospective acceptance floor for exploratory display only.
        // This is not a diagnostic performance requirement or independent validation.
        val exploratorySpecificityFloor = 0.60
        for(dataset in listOf("afdb","mitdb","ltafdb")) {
            val group=rows.filter{it.dataset==dataset}
            assertTrue("Dataset empty: $dataset",group.isNotEmpty())
            val single=Counts()
            val pair=Counts()
            val ectopic=Counts()
            val rdrComparatorSingle=Counts()
            val rdrComparatorPair=Counts()
            val rdrComparatorEctopic=Counts()
            for(r in group) {
                single.add(r.label,r.result)
                rdrComparatorSingle.add(r.label,r.rdrComparator)
                if(r.ectopy>0) {
                    ectopic.add(r.label,r.result)
                    rdrComparatorEctopic.add(r.label,r.rdrComparator)
                }
            }
            for(record in group.groupBy{it.record}.values) {
                for((a,b) in record.sortedBy{it.start}.zipWithNext()) {
                    if(b.start-a.start != 300L || a.start%600L != 0L) continue
                    val label=if(a.label==b.label) a.label else "MIXED"
                    val result=if(a.result==null || b.result==null) null else a.result && b.result
                    pair.add(label,result)
                    rdrComparatorPair.add(label,if(a.rdrComparator==null || b.rdrComparator==null) null else a.rdrComparator && b.rdrComparator)
                }
            }
            report.append("$dataset,5min,${single.csv()}\n")
            report.append("$dataset,10min_nonoverlapping,${pair.csv()}\n")
            if(dataset!="afdb") report.append("$dataset,5min_with_annotated_ectopy,${ectopic.csv()}\n")
            report.append("$dataset,rdr_comparator_5min,${rdrComparatorSingle.csv()}\n")
            report.append("$dataset,rdr_comparator_10min,${rdrComparatorPair.csv()}\n")
            if(dataset!="afdb") report.append("$dataset,rdr_comparator_ectopy,${rdrComparatorEctopic.csv()}\n")
            if (single.tn + single.fp < 30 || !single.specificity.isFinite() ||
                single.specificity < exploratorySpecificityFloor)
                exploratoryFailures += "$dataset exploratory 5min floor not met"
            if (dataset == "mitdb" && (ectopic.tn + ectopic.fp < 30 ||
                !ectopic.specificity.isFinite() || ectopic.specificity < exploratorySpecificityFloor))
                exploratoryFailures += "$dataset exploratory ectopy floor not met"
            // Original strict engineering gate remains computed and reported unchanged.
            // Explicit conservative engineering floor, NOT a regulatory standard.
            // No positive release from tiny samples or a classifier that always abstains.
            // MITDB's short mixed-rhythm records are a non-AF/ectopy challenge.
            // Require positive sensitivity on BOTH AFDB and the long-term holdout;
            // do not report a sensitivity score from a dataset with no eligible AF.
            val needsAfSensitivity = dataset != "mitdb"
            if(single.tn+single.fp<30 || !single.specificity.isFinite() ||
                single.specificity<0.95 || !single.coverage.isFinite() || single.coverage<0.70 ||
                ((needsAfSensitivity || single.tp+single.fn+single.rejectedAf>=10) &&
                 (single.tp+single.fn<10 || !single.sensitivityAll.isFinite() || single.sensitivityAll<0.70)))
                failures += "$dataset 5min engineering floor not met"
            if(pair.tn+pair.fp<15 || !pair.specificity.isFinite() || pair.specificity<0.95 ||
                ((needsAfSensitivity || pair.tp+pair.fn+pair.rejectedAf>=5) &&
                 (pair.tp+pair.fn<5 || !pair.sensitivityAll.isFinite() || pair.sensitivityAll<0.60)))
                failures += "$dataset 10min engineering floor not met"
            if(dataset=="mitdb" && (ectopic.tn+ectopic.fp<30 ||
                !ectopic.specificity.isFinite() || ectopic.specificity<0.95))
                failures += "$dataset ectopy challenge failed"
        }
        val out=File(System.getenv("ALKE_AFIB_REFERENCE_REPORT") ?: "build/afib-reference-report.csv")
        out.parentFile?.mkdirs()
        out.writeText(report.toString())
        println(report)
        val gateReport = buildString {
            appendLine("Mode: ${if (exploratoryApproved) "USER_APPROVED_EXPLORATORY" else "STRICT_RESEARCH"}")
            appendLine("Exploratory 5-minute and MITDB ectopy specificity floor: 60% (retrospective acceptance only)")
            appendLine("Exploratory acceptance: ${if (exploratoryFailures.isEmpty()) "PASS" else "FAIL: ${exploratoryFailures.joinToString("; ")}"}")
            appendLine("Original strict research gate: ${if (failures.isEmpty()) "PASS" else "FAIL: ${failures.joinToString("; ")}"}")
            appendLine("Sensitivity, coverage, paired results and abstentions remain in CSV; no clinical or wearable validation is implied.")
            appendLine("AFIB_SCREEN_VALIDATED=false; no AF diagnosis, probability, burden or exclusion.")
        }
        File(out.parentFile ?: File("."), "afib-reference-gates.txt").writeText(gateReport)
        println(gateReport)
        val selectedFailures = if (exploratoryApproved) exploratoryFailures else failures
        assertTrue(selectedFailures.joinToString("; "),selectedFailures.isEmpty())
    }
}
