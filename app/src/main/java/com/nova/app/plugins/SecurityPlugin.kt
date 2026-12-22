package com.nova.app.plugins

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object SecurityPlugin {
    fun rootStatus(): JSONObject {
        val paths = arrayOf("/system/bin/su", "/system/xbin/su", "/sbin/su")
        val found = paths.any { File(it).exists() }
        return JSONObject().put("ok", true).put("rootIndicatorsFound", found)
            .put("note", "Heuristic only; this is not a definitive root or integrity check.")
    }

    fun permissions(context: Context): JSONObject {
        val names = arrayOf(
            android.Manifest.permission.INTERNET,
            android.Manifest.permission.ACCESS_NETWORK_STATE,
            android.Manifest.permission.ACCESS_WIFI_STATE,
            android.Manifest.permission.POST_NOTIFICATIONS
        )
        val list = JSONArray()
        names.forEach { name ->
            val granted = context.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED
            list.put(JSONObject().put("name", name).put("granted", granted))
        }
        return JSONObject().put("ok", true).put("permissions", list)
            .put("sdkInt", Build.VERSION.SDK_INT)
    }
}