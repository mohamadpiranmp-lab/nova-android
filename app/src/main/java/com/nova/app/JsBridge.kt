package com.nova.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.BatteryManager
import android.webkit.JavascriptInterface
import androidx.core.app.ActivityCompat
import com.nova.app.plugins.*
import com.nova.app.data.BgPolicyStore
import com.nova.app.data.GuardPolicyEvaluator
import com.nova.app.services.NovaVpnService
import org.json.JSONArray
import org.json.JSONObject

class JsBridge(private val context: Context) {
    companion object {
        private const val REQUEST_NOTIFICATION_PERMISSION = 6012
    }

    private var pendingVpnConsent: Intent? = null
    private fun result(block: () -> JSONObject): String = try {
        block().toString()
    } catch (e: Exception) {
        JSONObject().put("ok", false).put("error", e.message ?: "Unknown error").toString()
    }

    @JavascriptInterface fun getBattery(): String = result { BatteryPlugin.read(context) }
    @JavascriptInterface fun getDeviceInfo(): String = result { DevicePlugin.read() }
    @JavascriptInterface fun getMemoryInfo(): String = result { MemoryPlugin.read(context) }
    @JavascriptInterface fun getWifiInfo(): String = result { NetworkPlugin.read(context) }
    @JavascriptInterface fun getPermissions(): String = result { SecurityPlugin.permissions(context) }
    @JavascriptInterface fun isRooted(): String = result { SecurityPlugin.rootStatus() }
    @JavascriptInterface fun hasUsagePermission(): String = result { BgGuardPlugin.hasUsagePermission(context) }
    @JavascriptInterface fun openUsageSettings(): String = result { BgGuardPlugin.openUsageSettings(context) }
    @JavascriptInterface fun getUsageStats(hours: Int): String = result { BgGuardPlugin.usage(context, hours) }
    @JavascriptInterface fun getTrafficStats(): String = result { BgGuardPlugin.traffic() }
    @JavascriptInterface fun getInstalledApps(): String = result { PackagePlugin.installedApps(context) }
    @JavascriptInterface fun clearAppCache(packageName: String): String =
        JSONObject().put("ok", false).put("supported", false)
            .put("message", "Android does not allow ordinary apps to clear another app's cache.")
            .put("packageName", packageName).toString()
    @JavascriptInterface
    fun hasNotificationPermission(): String = result {
        val granted = Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        JSONObject().put("ok", true).put("granted", granted)
    }

    /** Requests Android 13+ notification permission from the foreground activity. */
    @JavascriptInterface
    fun requestNotificationPermission(): String {
        return try {
            if (Build.VERSION.SDK_INT < 33 ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                return JSONObject().put("ok", true).put("granted", true).toString()
            }
            val activity = context as? Activity
                ?: return JSONObject().put("ok", false).put("error", "activity_unavailable").toString()
            activity.runOnUiThread {
                ActivityCompat.requestPermissions(
                    activity,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    REQUEST_NOTIFICATION_PERMISSION
                )
            }
            JSONObject().put("ok", true).put("granted", false).put("requested", true).toString()
        } catch (error: Exception) {
            JSONObject().put("ok", false).put("error", "notification_permission_request_failed")
                .put("message", error.message ?: error.javaClass.simpleName).toString()
        }
    }

    @JavascriptInterface
    fun startVpnBlock(): String {
        return try {
            val policy = JSONObject(BgPolicyStore.getPolicyJson(context))
            if (!policy.optBoolean("enabled", false)) {
                return JSONObject().put("ok", false).put("error", "policy_disabled").toString()
            }
            val battery = try {
                val manager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            } catch (_: Exception) { -1 }
            val plan = GuardPolicyEvaluator.evaluate(
                policy,
                java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY),
                battery,
                System.currentTimeMillis()
            )
            if (plan.mode == GuardPolicyEvaluator.Mode.NONE) {
                val error = if ((policy.optJSONArray("blacklist")?.length() ?: 0) == 0) {
                    "empty_blacklist"
                } else {
                    "no_active_rule"
                }
                return JSONObject().put("ok", false).put("error", error).toString()
            }
            val consentIntent = VpnService.prepare(context)
            if (consentIntent != null) {
                pendingVpnConsent = consentIntent
                return JSONObject().put("ok", false).put("needsConsent", true).toString()
            }
            // Explicit user action clears a previously persisted manual stop.
            NovaVpnService.clearManualStop(context)
            NovaVpnService.start(context)
            JSONObject().put("ok", true).put("requested", true).toString()
        } catch (error: Exception) {
            val restricted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                error is android.app.ForegroundServiceStartNotAllowedException
            JSONObject()
                .put("ok", false)
                .put("error", if (restricted) "background_restricted" else "vpn_start_request_failed")
                .put("message", error.message ?: error.javaClass.simpleName)
                .toString()
        }
    }

    @JavascriptInterface
    fun stopVpnBlock(): String {
        return try {
            NovaVpnService.stop(context)
            JSONObject().put("ok", true).put("requested", true).toString()
        } catch (error: Exception) {
            JSONObject().put("ok", false).put("error", "vpn_stop_request_failed").toString()
        }
    }

    @JavascriptInterface
    fun isVpnActive(): String =
        JSONObject().put("ok", true).put("active", NovaVpnService.isRunning).toString()

    /** Launches the system VPN-consent screen; retry startVpnBlock after approval. */
    @JavascriptInterface
    fun requestVpnConsent(): String {
        return try {
            val consentIntent = pendingVpnConsent ?: VpnService.prepare(context)
            if (consentIntent == null) {
                return JSONObject().put("ok", true).put("message", "consent_already_granted").toString()
            }
            pendingVpnConsent = consentIntent
            val launchIntent = Intent(consentIntent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
            JSONObject().put("ok", true).put("message", "consent_dialog_requested").toString()
        } catch (error: Exception) {
            JSONObject()
                .put("ok", false)
                .put("error", "vpn_consent_request_failed")
                .put("message", error.message ?: error.javaClass.simpleName)
                .toString()
        }
    }

    @JavascriptInterface fun getPolicy(): String = result {
        JSONObject()
            .put("ok", true)
            .put("policy", JSONObject(BgPolicyStore.getPolicyJson(context)))
    }

    @JavascriptInterface fun setPolicy(json: String): String = result {
        if (!BgPolicyStore.setPolicyJson(context, json)) {
            throw IllegalArgumentException("Invalid policy JSON or policy values.")
        }
        JSONObject().put("ok", true)
    }

    @JavascriptInterface fun patchPolicy(json: String): String = result {
        if (!BgPolicyStore.patchPolicyJson(context, json)) {
            throw IllegalArgumentException("Invalid policy patch JSON or policy values.")
        }
        JSONObject().put("ok", true)
    }

    @JavascriptInterface fun getGuardLog(): String = result {
        JSONObject()
            .put("ok", true)
            .put("items", JSONArray(BgPolicyStore.getLogJson(context)))
    }

    @JavascriptInterface fun clearGuardLog(): String = result {
        if (!BgPolicyStore.clearLog(context)) {
            throw IllegalStateException("Could not clear guard log.")
        }
        JSONObject().put("ok", true)
    }


    // Internal data-volume capacity. This is device storage, not this app's quota.
    @JavascriptInterface fun getStorageInfo(): String = result {
        val stat = android.os.StatFs(android.os.Environment.getDataDirectory().path)
        val totalBytes = stat.blockSizeLong * stat.blockCountLong
        val availableBytes = stat.blockSizeLong * stat.availableBlocksLong
        val usedBytes = (totalBytes - availableBytes).coerceAtLeast(0L)
        JSONObject()
            .put("ok", true)
            .put("totalBytes", totalBytes)
            .put("availableBytes", availableBytes)
            .put("usedBytes", usedBytes)
            .put("totalMB", totalBytes / 1048576.0)
            .put("availMB", availableBytes / 1048576.0)
            .put("usedMB", usedBytes / 1048576.0)
            .put("percent", if (totalBytes > 0L) usedBytes.toDouble() / totalBytes * 100.0 else 0.0)
    }
}