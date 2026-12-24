package com.nova.app.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import com.nova.app.MainActivity
import com.nova.app.data.BgPolicyStore
import com.nova.app.data.GuardPolicyEvaluator
import org.json.JSONObject
import java.io.FileInputStream
import java.io.IOException
import java.util.Calendar

/**
 * Discard-only per-app VPN. Normal mode routes only blacklist apps.
 * Sleep/low-battery/strict mode routes every app except whitelist apps.
 * No packet is forwarded. The live policy is reevaluated every 60 seconds.
 */
class NovaVpnService : VpnService() {

    companion object {
        private const val TAG = "NovaVpn"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "nova_vpn_guard"
        private const val ACTION_START = "com.nova.app.action.VPN_START"
        private const val RUNTIME_PREFS = "nova_vpn_runtime"
        private const val KEY_MANUAL_STOP = "manual_stop"
        private const val MONITOR_INTERVAL_MS = 60_000L

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, NovaVpnService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun clearManualStop(context: Context) {
            context.applicationContext.getSharedPreferences(RUNTIME_PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_MANUAL_STOP, false).apply()
        }

        fun isManuallyStopped(context: Context): Boolean =
            context.applicationContext.getSharedPreferences(RUNTIME_PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_MANUAL_STOP, false)

        /** Explicit user stop: persist the latch until the user presses Start again. */
        fun stop(context: Context) {
            context.applicationContext.getSharedPreferences(RUNTIME_PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_MANUAL_STOP, true).apply()
            context.stopService(Intent(context, NovaVpnService::class.java))
        }

        /** Internal policy transition; unlike a user stop, this does not set the manual-stop latch. */
        fun stopForPolicy(context: Context) {
            context.stopService(Intent(context, NovaVpnService::class.java))
        }
    }

    @Volatile private var stopping = false
    private var tun: ParcelFileDescriptor? = null
    private var drainThread: Thread? = null
    private var foregroundStarted = false
    private var activeFingerprint: String? = null
    private val monitorHandler = Handler(Looper.getMainLooper())
    private val monitorRunnable = object : Runnable {
        override fun run() {
            if (!isRunning || isManuallyStopped(this@NovaVpnService)) return
            applyCurrentPolicy()
            if (isRunning) monitorHandler.postDelayed(this, MONITOR_INTERVAL_MS)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (isManuallyStopped(this)) {
            log("vpn_start_skipped_manual_stop")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            log("vpn_start_blocked_notification_permission")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        try {
            startForegroundCompat()
            applyCurrentPolicy()
            if (isRunning) {
                monitorHandler.removeCallbacks(monitorRunnable)
                monitorHandler.postDelayed(monitorRunnable, MONITOR_INTERVAL_MS)
                return START_STICKY
            }
        } catch (error: Exception) {
            Log.e(TAG, "VPN policy application failed", error)
            log("vpn_policy_apply_failed", error.message ?: error.javaClass.simpleName)
            stopVpn()
        }
        return START_NOT_STICKY
    }

    private fun applyCurrentPolicy() {
        if (isManuallyStopped(this)) {
            stopVpn()
            return
        }
        val policy = JSONObject(BgPolicyStore.getPolicyJson(this))
        val battery = readBatteryLevel()
        val plan = GuardPolicyEvaluator.evaluate(
            policy,
            Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
            battery,
            System.currentTimeMillis()
        )

        if (plan.mode == GuardPolicyEvaluator.Mode.NONE) {
            if (isRunning) log("vpn_policy_no_longer_active")
            stopVpn()
            return
        }

        val fingerprint = plan.fingerprint()
        if (isRunning && activeFingerprint == fingerprint) return

        // Close the previous TUN before changing app routing. If rebuilding fails,
        // this deliberately falls back to Android's ordinary network (fail-open).
        closeTunnelOnly()
        try {
            val builder = Builder()
                .setSession("NOVA Background Guard")
                .setMtu(1500)
                .addAddress("10.1.10.1", 32)
                .addRoute("0.0.0.0", 0)
                .addAddress("fd00:1:fd00:1::1", 128)
                .addRoute("::", 0)
                .addDnsServer("10.1.10.2")

            var configuredCount = 0
            var missingCount = 0
            for (pkg in plan.packages) {
                if (pkg == packageName) continue
                try {
                    packageManager.getApplicationInfo(pkg, 0)
                    when (plan.mode) {
                        GuardPolicyEvaluator.Mode.BLACKLIST -> builder.addAllowedApplication(pkg)
                        GuardPolicyEvaluator.Mode.RESTRICTED -> builder.addDisallowedApplication(pkg)
                        GuardPolicyEvaluator.Mode.NONE -> Unit
                    }
                    configuredCount++
                } catch (_: PackageManager.NameNotFoundException) {
                    missingCount++
                } catch (error: Exception) {
                    throw IllegalStateException("Cannot safely configure VPN package routing for $pkg", error)
                }
            }

            val established = builder.establish()
                ?: throw IllegalStateException("VpnService.Builder.establish returned null")

            tun = established
            stopping = false
            activeFingerprint = fingerprint
            isRunning = true
            drainThread = Thread({ drainTun(established) }, "NovaVpnDrain").also { it.start() }

            updateNotification(plan.mode)
            log(
                "vpn_policy_applied",
                JSONObject()
                    .put("mode", plan.mode.name.lowercase())
                    .put("reason", plan.reason)
                    .put("configuredPackages", configuredCount)
                    .put("missingPackages", missingCount)
                    .put("whitelistEmpty", plan.mode == GuardPolicyEvaluator.Mode.RESTRICTED && plan.packages.isEmpty())
                    .put("monitorSeconds", MONITOR_INTERVAL_MS / 1000)
                    .toString()
            )
            Log.i(TAG, "VPN policy applied: ${plan.mode}")
        } catch (error: Exception) {
            Log.e(TAG, "VPN configuration failed; falling back to normal network", error)
            log("vpn_configuration_failed_fail_open", error.message ?: error.javaClass.simpleName)
            stopVpn()
        }
    }

    private fun readBatteryLevel(): Int = try {
        val manager = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
    } catch (_: Exception) { -1 }

    private fun drainTun(descriptor: ParcelFileDescriptor) {
        try {
            FileInputStream(descriptor.fileDescriptor).use { input ->
                val buffer = ByteArray(32767)
                while (!stopping) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    // Deliberately discard every packet; NOVA is not a packet forwarder.
                }
            }
        } catch (error: IOException) {
            if (!stopping) Log.w(TAG, "TUN read ended", error)
        } catch (error: Exception) {
            if (!stopping) Log.e(TAG, "Unexpected TUN drain error", error)
        }
    }

    private fun closeTunnelOnly() {
        stopping = true
        isRunning = false
        try { tun?.close() } catch (_: Exception) {}
        tun = null
        try { drainThread?.join(1200) } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        drainThread = null
        activeFingerprint = null
    }

    private fun stopVpn() {
        monitorHandler.removeCallbacks(monitorRunnable)
        closeTunnelOnly()
        if (foregroundStarted) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
                else {
                    @Suppress("DEPRECATION")
                    stopForeground(true)
                }
            } catch (_: Exception) {}
            foregroundStarted = false
        }
        stopSelf()
    }

    override fun onRevoke() {
        Log.i(TAG, "VPN permission revoked")
        log("vpn_revoked")
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        monitorHandler.removeCallbacks(monitorRunnable)
        log("vpn_service_destroyed")
        closeTunnelOnly()
        if (foregroundStarted) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
                else {
                    @Suppress("DEPRECATION")
                    stopForeground(true)
                }
            } catch (_: Exception) {}
            foregroundStarted = false
        }
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "NOVA Background Guard", NotificationManager.IMPORTANCE_LOW)
                    .apply {
                        description = "Persistent notification while NOVA network restrictions are active"
                        setShowBadge(false)
                    }
            )
        }

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        val pendingIntent = PendingIntent.getActivity(this, NOTIFICATION_ID, launchIntent, pendingFlags)

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("NOVA Guard")
            .setContentText("فیلتر هوشمند اینترنت فعال است")
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        foregroundStarted = true
    }

    private fun updateNotification(mode: GuardPolicyEvaluator.Mode) {
        val text = when (mode) {
            GuardPolicyEvaluator.Mode.BLACKLIST -> "فقط برنامه‌های مسدودشده فیلتر می‌شوند"
            GuardPolicyEvaluator.Mode.RESTRICTED -> "محدودیت سراسری فعال؛ فهرست سفید مستثناست"
            GuardPolicyEvaluator.Mode.NONE -> "فیلتر غیرفعال است"
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("NOVA Guard")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIFICATION_ID, notification)
    }

    private fun log(event: String, message: String? = null) {
        val details = JSONObject()
        if (!message.isNullOrBlank()) details.put("message", message.take(500))
        BgPolicyStore.appendLog(this, event, details)
    }
}
