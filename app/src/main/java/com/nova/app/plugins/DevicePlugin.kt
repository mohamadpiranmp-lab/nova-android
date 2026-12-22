package com.nova.app.plugins

import android.os.Build
import org.json.JSONObject

object DevicePlugin {
    fun read() = JSONObject().put("ok", true)
        .put("manufacturer", Build.MANUFACTURER)
        .put("model", Build.MODEL)
        .put("androidVersion", Build.VERSION.RELEASE)
        .put("sdkInt", Build.VERSION.SDK_INT)
}