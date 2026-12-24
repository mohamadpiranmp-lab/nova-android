package com.nova.app.data

import org.json.JSONObject

/**
 * Pure decision engine shared by the worker, boot restoration and live VPN service.
 * Battery level -1 means unavailable; in that case battery restriction fails open.
 */
object GuardPolicyEvaluator {
    enum class Mode { NONE, BLACKLIST, RESTRICTED }

    data class Plan(
        val mode: Mode,
        val packages: List<String>,
        val reason: String
    ) {
        fun fingerprint(): String = mode.name + ":" + packages.sorted().joinToString(",")
    }

    fun evaluate(
        policy: JSONObject,
        hourOfDay: Int,
        batteryLevel: Int,
        nowMillis: Long
    ): Plan {
        if (!policy.optBoolean("enabled", false)) {
            return Plan(Mode.NONE, emptyList(), "policy_disabled")
        }

        val sleepStart = policy.optInt("sleepStart", 0)
        val sleepEnd = policy.optInt("sleepEnd", 0)
        val inSleep = sleepStart != sleepEnd && if (sleepStart < sleepEnd) {
            hourOfDay in sleepStart until sleepEnd
        } else {
            hourOfDay >= sleepStart || hourOfDay < sleepEnd
        }
        val batteryMin = policy.optInt("batteryMin", 20)
        val lowBattery = batteryLevel in 0..100 && batteryLevel < batteryMin
        val strict = policy.optLong("strictUntil", 0L) > nowMillis

        if (inSleep || lowBattery || strict) {
            val whitelist = readPackages(policy, "whitelist")
            val reasons = buildList {
                if (inSleep) add("sleep")
                if (lowBattery) add("low_battery")
                if (strict) add("strict")
            }.joinToString("+")
            return Plan(Mode.RESTRICTED, whitelist, reasons)
        }

        val blacklist = readPackages(policy, "blacklist")
        return if (blacklist.isEmpty()) {
            Plan(Mode.NONE, emptyList(), "no_active_restriction")
        } else {
            Plan(Mode.BLACKLIST, blacklist, "blacklist")
        }
    }

    private fun readPackages(policy: JSONObject, key: String): List<String> {
        val array = policy.optJSONArray(key) ?: return emptyList()
        return (0 until array.length())
            .map { array.optString(it, "") }
            .filter { it.isNotBlank() }
            .distinct()
    }
}
