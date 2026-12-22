package com.nova.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger

/**
 * Persistent, validated policy storage for NOVA's background guard.
 *
 * The guard is opt-in: enabled defaults to false. This class stores policy only;
 * it does not claim to enforce background restrictions by itself.
 */
object BgPolicyStore {
    private const val PREFS_NAME = "nova_bg_guard"
    private const val POLICY_KEY = "policy_json"
    private const val LOG_KEY = "guard_log_json"
    private const val MAX_LOG_ITEMS = 100
    private const val MAX_PACKAGE_LIST_ITEMS = 500
    private const val MAX_PACKAGE_NAME_LENGTH = 253

    private val lock = Any()

    private val allowedKeys = setOf(
        "enabled",
        "sleepStart",
        "sleepEnd",
        "batteryMin",
        "budgetMB",
        "budgetUsedMB",
        "strictUntil",
        "whitelist",
        "blacklist"
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun defaultPolicy(): JSONObject = JSONObject()
        .put("enabled", false)
        .put("sleepStart", 0)
        .put("sleepEnd", 0)
        .put("batteryMin", 20)
        .put("budgetMB", 0.0)
        .put("budgetUsedMB", 0.0)
        .put("strictUntil", 0L)
        .put("whitelist", JSONArray())
        .put("blacklist", JSONArray())

    fun getPolicyJson(context: Context): String = synchronized(lock) {
        val raw = prefs(context).getString(POLICY_KEY, null) ?: return@synchronized defaultPolicy().toString()
        try {
            val parsed = JSONObject(raw)
            val merged = merge(defaultPolicy(), parsed)
            if (validatePolicy(merged)) merged.toString() else defaultPolicy().toString()
        } catch (_: Exception) {
            defaultPolicy().toString()
        }
    }

    fun setPolicyJson(context: Context, json: String): Boolean = synchronized(lock) {
        try {
            val supplied = JSONObject(json)
            if (supplied.length() == 0 || !hasOnlyAllowedKeys(supplied)) return@synchronized false
            val candidate = merge(defaultPolicy(), supplied)
            if (!validatePolicy(candidate)) return@synchronized false
            prefs(context).edit().putString(POLICY_KEY, candidate.toString()).apply()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun patchPolicyJson(context: Context, json: String): Boolean = synchronized(lock) {
        try {
            val patch = JSONObject(json)
            if (!hasOnlyAllowedKeys(patch)) return@synchronized false
            if (patch.length() == 0) return@synchronized true
            val current = JSONObject(getPolicyJson(context))
            val candidate = merge(current, patch)
            if (!validatePolicy(candidate)) return@synchronized false
            prefs(context).edit().putString(POLICY_KEY, candidate.toString()).apply()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun getLogJson(context: Context): String = synchronized(lock) {
        val raw = prefs(context).getString(LOG_KEY, null) ?: return@synchronized JSONArray().toString()
        try {
            JSONArray(raw).toString()
        } catch (_: Exception) {
            JSONArray().toString()
        }
    }

    fun appendLog(context: Context, event: String, details: JSONObject = JSONObject()) {
        synchronized(lock) {
            val items = try {
                JSONArray(prefs(context).getString(LOG_KEY, "[]") ?: "[]")
            } catch (_: Exception) {
                JSONArray()
            }
            val next = JSONArray()
            val firstKept = (items.length() - MAX_LOG_ITEMS + 1).coerceAtLeast(0)
            for (i in firstKept until items.length()) next.put(items.get(i))
            next.put(
                JSONObject()
                    .put("timestamp", System.currentTimeMillis())
                    .put("event", event.take(120))
                    .put("details", details)
            )
            prefs(context).edit().putString(LOG_KEY, next.toString()).apply()
        }
    }

    fun clearLog(context: Context): Boolean = synchronized(lock) {
        prefs(context).edit().remove(LOG_KEY).commit()
    }

    private fun hasOnlyAllowedKeys(json: JSONObject): Boolean {
        val keys = json.keys()
        while (keys.hasNext()) {
            if (keys.next() !in allowedKeys) return false
        }
        return true
    }

    private fun merge(base: JSONObject, updates: JSONObject): JSONObject {
        val merged = JSONObject(base.toString())
        val keys = updates.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            merged.put(key, updates.get(key))
        }
        return merged
    }

    private fun validatePolicy(policy: JSONObject): Boolean {
        if (!hasOnlyAllowedKeys(policy)) return false
        if (policy.opt("enabled") !is Boolean) return false
        if (!isIntInRange(policy.opt("sleepStart"), 0, 23)) return false
        if (!isIntInRange(policy.opt("sleepEnd"), 0, 23)) return false
        if (!isIntInRange(policy.opt("batteryMin"), 0, 100)) return false
        if (!isFiniteNonNegative(policy.opt("budgetMB"))) return false
        if (!isFiniteNonNegative(policy.opt("budgetUsedMB"))) return false
        if (!isNonNegativeLong(policy.opt("strictUntil"))) return false
        if (!isPackageArray(policy.opt("whitelist"))) return false
        if (!isPackageArray(policy.opt("blacklist"))) return false
        return true
    }

    private fun isIntInRange(value: Any?, min: Int, max: Int): Boolean {
        val number = value as? Number ?: return false
        val decimal = try { BigDecimal(number.toString()) } catch (_: Exception) { return false }
        if (decimal.stripTrailingZeros().scale() > 0) return false
        return decimal >= BigDecimal.valueOf(min.toLong()) &&
            decimal <= BigDecimal.valueOf(max.toLong())
    }

    private fun isFiniteNonNegative(value: Any?): Boolean {
        val number = value as? Number ?: return false
        val d = number.toDouble()
        return d.isFinite() && d >= 0.0
    }

    /**
     * Accept only exact, non-negative integer values in [0, Long.MAX_VALUE].
     * BigDecimal avoids the Double rounding trap at 2^63.
     */
    private fun isNonNegativeLong(value: Any?): Boolean {
        val number = value as? Number ?: return false
        return try {
            val decimal = BigDecimal(number.toString())
            if (decimal < BigDecimal.ZERO) return false
            val integer = decimal.toBigIntegerExact()
            integer <= BigInteger.valueOf(Long.MAX_VALUE)
        } catch (_: Exception) {
            false
        }
    }

    private fun isPackageArray(value: Any?): Boolean {
        val array = value as? JSONArray ?: return false
        if (array.length() > MAX_PACKAGE_LIST_ITEMS) return false
        val seen = HashSet<String>()
        val packagePattern = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
        for (i in 0 until array.length()) {
            val item = array.opt(i)
            if (item !is String || item.isBlank() ||
                item.length > MAX_PACKAGE_NAME_LENGTH ||
                !packagePattern.matches(item) ||
                !seen.add(item)
            ) return false
        }
        return true
    }
}
