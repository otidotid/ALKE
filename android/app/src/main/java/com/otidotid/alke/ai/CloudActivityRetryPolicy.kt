package com.otidotid.alke.ai

/** Only window bounds and retry metadata are persisted; never sensor samples or credentials. */
internal data class ActivityRetryWindow(val start: Long, val failures: Int, val nextAt: Long, val sensorHash: String? = null)

internal object ActivityRetryPolicy {
    const val MAX_FAILURES = 6
    const val RETENTION = 86400L
    // The Android client probes its own Worker, not either AI provider directly.
    // The Worker retains its per-provider quota guards and reset times.
    const val ROUTE_RECHECK_SECONDS = 900L
    fun decode(raw: String?, now: Long): List<ActivityRetryWindow> =
        raw.orEmpty().split(',').mapNotNull { item ->
            val p = item.split(':')
            if (p.size !in 3..4) return@mapNotNull null
            val start = p[0].toLongOrNull() ?: return@mapNotNull null
            val failures = p[1].toIntOrNull() ?: return@mapNotNull null
            val nextAt = p[2].toLongOrNull() ?: return@mapNotNull null
            if (start < 0 || start % 900L != 0L || start < (now - RETENTION)/900L*900L ||
                start + 900L > now || failures !in 1..MAX_FAILURES || nextAt < 0) null
            else {
                val hash = p.getOrNull(3)
                if (hash != null && hash != "-" && !hash.matches(Regex("[a-f0-9]{64}"))) null
                else ActivityRetryWindow(start, failures, nextAt, hash)
            }
        }.distinctBy { it.start }.sortedBy { it.start }
    fun encode(items: List<ActivityRetryWindow>) = items.sortedBy { it.start }
        .joinToString(",") { "${it.start}:${it.failures}:${it.nextAt}" + (it.sensorHash?.let { h -> ":$h" } ?: "") }
    fun due(items: List<ActivityRetryWindow>, now: Long, latestEnd: Long): ActivityRetryWindow? =
        items.filter { it.failures < MAX_FAILURES && it.nextAt <= now && it.start + 900L <= latestEnd }
            .minWithOrNull(compareBy<ActivityRetryWindow> { it.nextAt }.thenBy { it.start })
    fun fail(prior: ActivityRetryWindow?, start: Long, now: Long): ActivityRetryWindow {
        val failures = ((prior?.failures ?: 0) + 1).coerceAtMost(MAX_FAILURES)
        val delay = 900L * (1L shl (failures - 1).coerceAtMost(4))
        return ActivityRetryWindow(start, failures, if (failures == MAX_FAILURES) Long.MAX_VALUE else now + delay)
    }
    // Minimum accepted by the cloud protocol; individual bins still require measured evidence.
    fun canSubmit(usable: Int) = usable >= 2
    fun awaitLateSensor(now: Long, end: Long) = now - end < RETENTION
    fun waitForSensor(start: Long, now: Long, hash: String? = null, delay: Long = 900L) =
        ActivityRetryWindow(start,1,now+delay,hash ?: "-")
    fun wakeSensor(items: List<ActivityRetryWindow>, now: Long) = items.map {
        if (it.sensorHash != null && it.nextAt > now) it.copy(nextAt = now) else it
    }
    fun sameEvidence(item: ActivityRetryWindow?, hash: String) = item?.sensorHash == hash
    fun retryParked(items: List<ActivityRetryWindow>, now: Long) =
        items.map { if (it.failures >= MAX_FAILURES) it.copy(failures=1,nextAt=now) else it }
    fun isWindowFailure(code: Int) = code == 502 || code in 200..299
    data class Pause(val label:String,val seconds:Long)
    fun pause(code:Int,reason:String,after:Long?,failures:Int):Pause {
        val delay=60L shl failures.coerceIn(0,4)
        val server=after?.takeIf { it>0 }?.coerceAtMost(86400L)
        return when {
            code==429 && reason in setOf("daily_requests","daily_tokens") ->
                Pause(if(reason=="daily_requests") "Daily request limit" else "Daily token limit",ROUTE_RECHECK_SECONDS)
            code==429 && reason=="cooldown" -> Pause("Cooldown",server ?: 60L)
            code==429 -> Pause(if(reason=="provider_rate") "Provider rate limit" else "Request limited",
                ROUTE_RECHECK_SECONDS)
            code==401 || code==403 -> Pause("Check access token",1800L)
            reason=="invalid_snapshot" -> Pause("Invalid sensor window",65L)
            code==400 || code==413 -> Pause("Request rejected",900L)
            code==0 -> Pause("Connection failed",delay)
            isWindowFailure(code) -> Pause("Invalid AI response",65L)
            reason=="provider_config" -> Pause("Check provider setup",1800L)
            reason=="quota_store" -> Pause("Quota service error",maxOf(300L,delay))
            else -> Pause("Service interrupted",maxOf(120L,delay,server ?: 0L))
        }
    }
    // A one-time provider-route migration can release a stale long quota hold.
    // Preserve the actual last result until an eligible window is checked again.
    // Short cooldowns and non-quota failures must keep their original schedule.
    fun isQuotaHold(raw: String, includeCooldown: Boolean = true): Boolean {
        val reason = raw.removePrefix("Activity hold · ").substringBefore(" · ")
        return raw.startsWith("Cloud quota reached") ||
            (raw.startsWith("Activity hold · ") && (reason in setOf(
                "Daily request limit", "Daily token limit", "Provider rate limit", "Request limited",
            ) || (includeCooldown && reason == "Cooldown")))
    }
    fun shouldRecheckProviderRoute(migrated: Boolean, raw: String, nextCloud: Long, now: Long): Boolean =
        !migrated && nextCloud > now && isQuotaHold(raw, includeCooldown = false)

    fun displayStatus(enabled: Boolean, online: Boolean, raw: String, quotaHoldActive: Boolean = true): String {
        if (!enabled || !online) return "AI Detection Unavailable"
        return when {
            isQuotaHold(raw) -> if (quotaHoldActive) "AI Detection on Limit" else "AI Detection Unavailable"
            raw.startsWith("Cloud analysis complete") ||
                raw.startsWith("Helio walking detected") ||
                raw.startsWith("Waiting for") ||
                raw == "Insufficient sensor data" ||
                raw.startsWith("Manual recording") -> "AI Detection Available"
            else -> "AI Detection Unavailable"
        }
    }
}
