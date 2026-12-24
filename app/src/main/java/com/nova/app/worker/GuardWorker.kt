package com.nova.app.worker

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.BatteryManager
import android.os.Build
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.nova.app.data.BgPolicyStore
import com.nova.app.services.NovaVpnService
import org.json.JSONObject
import java.util.Calendar

/**
 * Periodically reconciles the opt-in VPN with the stored blacklist.
 * Sleep, battery and strict-mode conditions are evaluated/logged only; they
 * are not represented as enforced restrictions in this version.
 */
class GuardWorker(appContext: Context, params: WorkerParameters) : Worker(appContext, params) {

    override fun doWork(): Result {
        val context = applicationContext
        return try {
            reconcileVpn(context)
            Result.success()
        } catch (error: Exception) {
            try {
                BgPolicyStore.appendLog(
                    context,
                    "guard_worker_error",
                    JSONObject().put("message", error.message ?: error.javaClass.simpleName)
                )
            } catch (_: Exception) {}
            Result.retry()
        }
    }

    private fun reconcileVpn(context: Context) {
        val policy = JSONObject(BgPolicyStore.getPolicyJson(context))
        val enabled = policy.optBoolean("enabled", false)
        val blacklistSize = policy.optJSONArray("blacklist")?.length() ?: 0

        if (!enabled) {
            if (NovaVpnService.isRunning) {
                NovaVpnService.stop(context)
                BgPolicyStore.appendLog(context, "guard_vpn_stop_requested_policy_disabled")
            } else {
                BgPolicyStore.appendLog(context, "guard_policy_disabled")
            }
            return
        }

        if (blacklistSize == 0) {
            if (NovaVpnService.isRunning) {
                NovaVpnService.stop(context)
                BgPolicyStore.appendLog(context, "guard_vpn_stop_requested_empty_blacklist")
            } else {
                BgPolicyStore.appendLog(context, "guard_empty_blacklist")
            }
            return
        }

        if (NovaVpnService.isManuallyStopped(context)) {
            BgPolicyStore.appendLog(context, "guard_vpn_skipped_manual_stop")
            return
        }

        if (VpnService.prepare(context) != null) {
            BgPolicyStore.appendLog(context, "guard_vpn_needs_user_consent")
            return
        }

        if (!NovaVpnService.isRunning) {
            try {
                NovaVpnService.start(context)
                BgPolicyStore.appendLog(
                    context,
                    "guard_vpn_start_requested",
                    JSONObject().put("blacklistCount", blacklistSize)
                )
            } catch (error: Exception) {
                val restricted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    error is android.app.ForegroundServiceStartNotAllowedException
                BgPolicyStore.appendLog(
                    context,
                    if (restricted) "guard_vpn_start_background_restricted" else "guard_vpn_start_failed",
                    JSONObject().put("message", error.message ?: error.javaClass.simpleName)
                )
            }
        } else {
            BgPolicyStore.appendLog(
                context,
                "guard_vpn_running",
                JSONObject().put("blacklistCount", blacklistSize)
            )
        }

        // These conditions are telemetry only in this version.
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val sleepStart = policy.optInt("sleepStart", 0)
        val sleepEnd = policy.optInt("sleepEnd", 0)
        val inSleepWindow = isInSleepRange(hour, sleepStart, sleepEnd)
        val battery = readBatteryLevel(context)
        val batteryMin = policy.optInt("batteryMin", 20)
        val lowBattery = battery >= 0 && battery < batteryMin
        val strictActive = policy.optLong("strictUntil", 0L) > System.currentTimeMillis()

        BgPolicyStore.appendLog(
            context,
            "guard_conditions_evaluated",
            JSONObject()
                .put("inSleepWindow", inSleepWindow)
                .put("batteryLevel", battery)
                .put("lowBattery", lowBattery)
                .put("strictActive", strictActive)
                .put("networkTransport", readTransport(context))
                .put("enforcement", "telemetry_only")
        )
    }

    private fun isInSleepRange(hour: Int, start: Int, end: Int): Boolean {
        if (start == end) return false
        return if (start < end) hour in start until end else hour >= start || hour < end
    }

    private fun readBatteryLevel(context: Context): Int {
        return try {
            val manager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        } catch (_: Exception) { -1 }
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
        } catch (_: Exception) { "unknown" }
    }
}
