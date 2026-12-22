package com.nova.app.plugins

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

object PackagePlugin {
    @Suppress("DEPRECATION")
    fun installedApps(context: Context): JSONObject {
        val pm = context.packageManager
        val apps = if (Build.VERSION.SDK_INT >= 33) pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
                   else pm.getInstalledApplications(0)
        val result = JSONArray()
        apps.forEach { result.put(JSONObject().put("packageName", it.packageName).put("label", pm.getApplicationLabel(it).toString())) }
        return JSONObject().put("ok", true).put("items", result)
            .put("note", "Only packages visible under Android package-visibility rules are listed.")
    }
}