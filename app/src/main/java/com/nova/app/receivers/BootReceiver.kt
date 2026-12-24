package com.nova.app.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.BatteryManager
import android.os.Build
import android.util.Log
import com.nova.app.data.BgPolicyStore
import com.nova.app.data.GuardPolicyEvaluator
import com.nova.app.services.NovaVpnService
import org.json.JSONObject
import java.util.Calendar

/** Best-effort VPN restoration after boot when an enforcement rule is currently active. */
class BootReceiver : BroadcastReceiver() {
    companion object { private const val TAG = "NovaBoot" }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val appContext = context.applicationContext

        try {
            BgPolicyStore.appendLog(appContext, "boot_completed")
            if (NovaVpnService.isManuallyStopped(appContext)) {
                BgPolicyStore.appendLog(appContext, "boot_skip_manual_stop")
                return
            }
            val policy = JSONObject(BgPolicyStore.getPolicyJson(appContext))
            val battery = try {
                val manager = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            } catch (_: Exception) { -1 }
            val plan = GuardPolicyEvaluator.evaluate(
                policy,
                Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
                battery,
                System.currentTimeMillis()
            )
            if (plan.mode == GuardPolicyEvaluator.Mode.NONE) {
                BgPolicyStore.appendLog(appContext, "boot_skip_no_active_rule")
                return
            }
            if (VpnService.prepare(appContext) != null) {
                BgPolicyStore.appendLog(appContext, "boot_vpn_consent_required")
                return
            }

            try {
                NovaVpnService.start(appContext)
                BgPolicyStore.appendLog(
                    appContext,
                    "boot_vpn_start_requested",
                    JSONObject()
                        .put("mode", plan.mode.name.lowercase())
                        .put("reason", plan.reason)
                )
            } catch (error: Exception) {
                val restricted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    error is android.app.ForegroundServiceStartNotAllowedException
                BgPolicyStore.appendLog(
                    appContext,
                    if (restricted) "boot_vpn_start_background_restricted" else "boot_vpn_start_failed",
                    JSONObject().put("message", error.message ?: error.javaClass.simpleName)
                )
                Log.w(TAG, "VPN restoration request failed", error)
            }
        } catch (error: Exception) {
            Log.e(TAG, "Boot receiver failed", error)
            try {
                BgPolicyStore.appendLog(
                    appContext,
                    "boot_receiver_error",
                    JSONObject().put("message", error.message ?: error.javaClass.simpleName)
                )
            } catch (_: Exception) {}
        }
    }
}
