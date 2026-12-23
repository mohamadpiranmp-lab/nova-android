package com.nova.app

import android.content.Context
import android.webkit.JavascriptInterface
import com.nova.app.plugins.*
import com.nova.app.data.BgPolicyStore
import org.json.JSONArray
import org.json.JSONObject

class JsBridge(private val context: Context) {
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
    @JavascriptInterface fun startVpnBlock(): String =
        JSONObject().put("ok", false).put("supported", false)
            .put("message", "Traffic blocking VPN is not implemented. No traffic is being blocked.").toString()
    @JavascriptInterface fun stopVpnBlock(): String =
        JSONObject().put("ok", true).put("active", false).toString()
    @JavascriptInterface fun isVpnActive(): String =
        JSONObject().put("ok", true).put("active", false).toString()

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