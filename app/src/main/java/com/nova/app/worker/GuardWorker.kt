package com.nova.app.worker

import android.content.Context
import android.net.VpnService
import android.os.BatteryManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.nova.app.data.BgPolicyStore
import com.nova.app.data.GuardPolicyEvaluator
import com.nova.app.services.NovaVpnService
import org.json.JSONObject
import java.util.Calendar

/** Periodic fallback reconciliation; the live VPN service reevaluates policy every minute. */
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
        if (NovaVpnService.isManuallyStopped(context)) {
            BgPolicyStore.appendLog(context, "guard_vpn_skipped_manual_stop")
            return
        }

        val policy = JSONObject(BgPolicyStore.getPolicyJson(context))
        val now = System.currentTimeMillis()
        val plan = GuardPolicyEvaluator.evaluate(
            policy,
            Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
            readBatteryLevel(context),
            now
        )

        if (plan.mode == GuardPolicyEvaluator.Mode.NONE) {
            if (NovaVpnService.isRunning) {
                NovaVpnService.stopForPolicy(context)
                BgPolicyStore.appendLog(context, "guard_vpn_stop_requested_no_active_rule")
            } else {
                BgPolicyStore.appendLog(context, "guard_no_active_rule")
            }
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
                    JSONObject()
                        .put("mode", plan.mode.name.lowercase())
                        .put("packageCount", plan.packages.size)
                        .put("reason", plan.reason)
                )
            } catch (error: Exception) {
                val restricted = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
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
                "guard_vpn_running_live_policy_monitoring",
                JSONObject()
                    .put("mode", plan.mode.name.lowercase())
                    .put("packageCount", plan.packages.size)
                    .put("reason", plan.reason)
            )
        }
    }

    private fun readBatteryLevel(context: Context): Int {
        return try {
            val manager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        } catch (_: Exception) { -1 }
    }
}
