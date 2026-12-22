package com.nova.app.worker

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.nova.app.data.BgPolicyStore
import org.json.JSONObject
import java.util.Calendar

/**
 * Periodic policy evaluator.
 *
 * This worker only evaluates and records policy state. NOVA does not yet
 * implement a VpnService, so no other app's traffic is blocked or modified.
 */
class GuardWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    override fun doWork(): Result {
        return try {
            evaluateAndLog(applicationContext)
            Result.success()
        } catch (error: Exception) {
            try {
                BgPolicyStore.appendLog(
                    applicationContext,
                    "guard_error",
                    JSONObject()
                        .put("message", error.message ?: error.javaClass.simpleName)
                )
            } catch (_: Exception) {
                // Preserve WorkManager's retry behavior even if logging fails.
            }
            Result.retry()
        }
    }

    private fun evaluateAndLog(context: Context) {
        val policy = JSONObject(BgPolicyStore.getPolicyJson(context))

        if (!policy.optBoolean("enabled", false)) {
            BgPolicyStore.appendLog(
                context,
                "guard",
                JSONObject().put("enabled", false).put("status", "disabled")
            )
            return
        }

        val sleepStart = policy.optInt("sleepStart", 0)
        val sleepEnd = policy.optInt("sleepEnd", 0)
        val batteryMin = policy.optInt("batteryMin", 20)
        val strictUntil = policy.optLong("strictUntil", 0L)

        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val inSleepHours = isInSleepRange(hour, sleepStart, sleepEnd)

        val batteryLevel = readBatteryLevel(context)
        // -1 means Android could not provide a level; do not treat it as low.
        val lowBattery = batteryLevel >= 0 && batteryLevel < batteryMin

        val strictActive = strictUntil > System.currentTimeMillis()
        val conditionsMet = inSleepHours || lowBattery || strictActive

        val details = JSONObject()
            .put("enabled", true)
            .put("hour", hour)
            .put("sleepStart", sleepStart)
            .put("sleepEnd", sleepEnd)
            .put("inSleepHours", inSleepHours)
            .put("batteryLevel", batteryLevel)
            .put("batteryMin", batteryMin)
            .put("lowBattery", lowBattery)
            .put("strictActive", strictActive)
            .put("conditionsMet", conditionsMet)
            .put("networkTransport", readTransport(context))
            .put("enforcement", "evaluation_only_vpn_not_implemented")

        BgPolicyStore.appendLog(context, "guard", details)
    }

    /** The interval is [start, end); equal values mean the sleep window is off. */
    private fun isInSleepRange(hour: Int, start: Int, end: Int): Boolean {
        if (start == end) return false
        return if (start < end) hour in start until end
        else hour >= start || hour < end
    }

    private fun readBatteryLevel(context: Context): Int {
        return try {
            val manager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        } catch (_: Exception) {
            -1
        }
    }

    private fun readTransport(context: Context): String {
        return try {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return "unknown"
            val network = manager.activeNetwork ?: return "none"
            val capabilities = manager.getNetworkCapabilities(network) ?: return "unknown"
            when {
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                else -> "other"
            }
        } catch (_: Exception) {
            "unknown"
        }
    }
}
