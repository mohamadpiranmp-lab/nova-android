package com.nova.app.plugins

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.app.usage.UsageStatsManager
import android.provider.Settings
import android.os.Process
import android.net.TrafficStats
import org.json.JSONArray
import org.json.JSONObject

object BgGuardPlugin {
    fun hasUsagePermission(context: Context): JSONObject {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return JSONObject().put("ok", true).put("granted", mode == AppOpsManager.MODE_ALLOWED)
    }

    fun openUsageSettings(context: Context): JSONObject {
        val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return JSONObject().put("ok", true).put("opened", true)
    }

    fun usage(context: Context, hours: Int): JSONObject {
        if (hours !in 1..168) return JSONObject().put("ok", false).put("error", "hours must be 1..168")
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        if (mode != AppOpsManager.MODE_ALLOWED) return JSONObject().put("ok", false).put("permissionRequired", true)
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val end = System.currentTimeMillis()
        val stats = manager.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, end - hours * 3600000L, end)
        val arr = JSONArray()
        stats?.forEach { arr.put(JSONObject().put("packageName", it.packageName).put("lastTimeUsed", it.lastTimeUsed).put("totalTimeForegroundMs", it.totalTimeInForeground)) }
        return JSONObject().put("ok", true).put("items", arr)
    }

    fun traffic(): JSONObject = JSONObject().put("ok", true)
        .put("uidReceivedBytes", TrafficStats.getUidRxBytes(Process.myUid()))
        .put("uidTransmittedBytes", TrafficStats.getUidTxBytes(Process.myUid()))
        .put("scope", "This app UID only; not all device traffic.")
}