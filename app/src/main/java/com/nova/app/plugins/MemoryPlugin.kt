package com.nova.app.plugins

import android.app.ActivityManager
import android.content.Context
import org.json.JSONObject

object MemoryPlugin {
    fun read(context: Context): JSONObject {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        return JSONObject().put("ok", true)
            .put("totalBytes", info.totalMem)
            .put("availableBytes", info.availMem)
            .put("lowMemory", info.lowMemory)
    }
}