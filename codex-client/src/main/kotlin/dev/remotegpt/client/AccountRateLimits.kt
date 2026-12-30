package dev.remotegpt.client

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

data class RateLimitWindow(val usedPercent: Int, val durationMinutes: Long?, val resetsAt: Long?)

data class AccountRateLimitBucket(
    val id: String,
    val name: String?,
    val primary: RateLimitWindow?,
    val secondary: RateLimitWindow?,
)

data class AccountRateLimits(
    val primary: RateLimitWindow?,
    val secondary: RateLimitWindow?,
    val planType: String? = null,
    val additionalBuckets: List<AccountRateLimitBucket> = emptyList(),
)

private const val CODEX_LIMIT_ID = "codex"

internal fun parseAccountRateLimits(response: JsonObject): AccountRateLimits? {
    val modern = response.obj("rateLimitsByLimitId").entries.mapNotNull { (key, value) ->
        val snapshot = value as? JsonObject ?: return@mapNotNull null
        val id = snapshot.nonBlankString("limitId") ?: key.trim().takeIf(String::isNotEmpty)
            ?: return@mapNotNull null
        RateLimitSnapshot(id, snapshot, mapKey = key)
    }.sortedWith(compareByDescending<RateLimitSnapshot> { it.mapKey == it.id }.thenBy { it.mapKey })
    val legacy = (response["rateLimits"] as? JsonObject)?.let { snapshot ->
        val limitId = snapshot["limitId"]
        val id = snapshot.nonBlankString("limitId")
            ?: CODEX_LIMIT_ID.takeIf { limitId == null || limitId == JsonNull }
        id?.let { RateLimitSnapshot(it, snapshot) }
    }
    // When the Codex bucket is absent, current servers mirror an independent bucket here.
    val snapshots = modern + listOfNotNull(legacy)
    val codex = snapshots.filter { it.id == CODEX_LIMIT_ID }
    val standard = codex.firstNotNullOfOrNull { it.toBucket() }
    val additional = snapshots.asSequence().filter { it.id != CODEX_LIMIT_ID }
        .mapNotNull { it.toBucket() }.distinctBy { it.id }.sortedBy { it.id }.toList()
    val planType = codex.firstNotNullOfOrNull { it.planType } ?: snapshots.firstNotNullOfOrNull { it.planType }
    if (standard == null && additional.isEmpty() && planType == null) return null
    return AccountRateLimits(standard?.primary, standard?.secondary, planType, additional)
}

private data class RateLimitSnapshot(val id: String, val fields: JsonObject, val mapKey: String? = null) {
    val planType: String? get() = fields.nonBlankString("planType")?.takeUnless { it == "unknown" }

    fun toBucket(): AccountRateLimitBucket? {
        val primary = parseWindow(fields.obj("primary"))
        val secondary = parseWindow(fields.obj("secondary"))
        if (primary == null && secondary == null) return null
        return AccountRateLimitBucket(id, fields.nonBlankString("limitName"), primary, secondary)
    }
}

private fun JsonObject.nonBlankString(key: String): String? =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf(String::isNotEmpty)

private fun parseWindow(window: JsonObject): RateLimitWindow? {
    val used = (window["usedPercent"] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 } ?: return null
    val duration = (window["windowDurationMins"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }
    val resetsAt = (window["resetsAt"] as? JsonPrimitive)?.longOrNull?.takeIf { it in 1..Long.MAX_VALUE / 1000 }
    return RateLimitWindow(used, duration, resetsAt)
}
