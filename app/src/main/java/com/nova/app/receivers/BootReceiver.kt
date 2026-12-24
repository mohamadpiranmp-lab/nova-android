package com.nova.app.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.util.Log
import com.nova.app.data.BgPolicyStore
import com.nova.app.services.NovaVpnService
import org.json.JSONObject

/** Requests VPN restoration after boot only when policy and prior consent allow it. */
class BootReceiver : BroadcastReceiver() {
    companion object { private const val TAG = "NovaBoot" }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val appContext = context.applicationContext

        try {
            BgPolicyStore.appendLog(appContext, "boot_completed")
            val policy = JSONObject(BgPolicyStore.getPolicyJson(appContext))
            if (!policy.optBoolean("enabled", false)) {
                BgPolicyStore.appendLog(appContext, "boot_skip_disabled")
                return
            }
            if ((policy.optJSONArray("blacklist")?.length() ?: 0) == 0) {
                BgPolicyStore.appendLog(appContext, "boot_skip_empty_blacklist")
                return
            }
            if (NovaVpnService.isManuallyStopped(appContext)) {
                BgPolicyStore.appendLog(appContext, "boot_skip_manual_stop")
                return
            }
            if (VpnService.prepare(appContext) != null) {
                BgPolicyStore.appendLog(appContext, "boot_vpn_consent_required")
                return
            }

            try {
                NovaVpnService.start(appContext)
                BgPolicyStore.appendLog(appContext, "boot_vpn_start_requested")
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
