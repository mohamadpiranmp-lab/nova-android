package com.nova.app.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import com.nova.app.MainActivity
import com.nova.app.data.BgPolicyStore
import org.json.JSONObject
import java.io.FileInputStream
import java.io.IOException

/**
 * Local discard-only per-app VPN for packages in BgPolicyStore.blacklist.
 * The VPN allow-list contains only the selected blacklist packages; every
 * other app (including newly installed or package-manager-hidden apps) stays
 * outside this VPN. Requires prior VpnService.prepare() consent and a
 * foreground notification.
 */
class NovaVpnService : VpnService() {

    companion object {
        private const val TAG = "NovaVpn"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "nova_vpn_guard"
        private const val ACTION_START = "com.nova.app.action.VPN_START"
        private const val ACTION_STOP = "com.nova.app.action.VPN_STOP"
        private const val RUNTIME_PREFS = "nova_vpn_runtime"
        private const val KEY_MANUAL_STOP = "manual_stop"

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

        fun stop(context: Context) {
            // Persist an explicit user/worker stop so periodic work and boot
            // restoration do not silently turn the VPN back on.
            context.applicationContext.getSharedPreferences(RUNTIME_PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_MANUAL_STOP, true).apply()
            // stopService is allowed from background contexts; starting a new
            // service merely to deliver a stop command can be rejected on O+.
            context.stopService(Intent(context, NovaVpnService::class.java))
        }
    }

    @Volatile private var stopping = false
    private var tun: ParcelFileDescriptor? = null
    private var drainThread: Thread? = null
    private var foregroundStarted = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpn()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                startVpn()
                return if (isRunning) START_STICKY else START_NOT_STICKY
            }
            null -> {
                if (isManuallyStopped(this)) {
                    log("vpn_system_restart_skipped_manual_stop")
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                val policy = JSONObject(BgPolicyStore.getPolicyJson(this))
                if (policy.optBoolean("enabled", false) &&
                    (policy.optJSONArray("blacklist")?.length() ?: 0) > 0
                ) {
                    startVpn()
                    return if (isRunning) START_STICKY else START_NOT_STICKY
                }
                log("vpn_start_skipped_policy_disabled_or_empty")
                stopSelf(startId)
                return START_NOT_STICKY
            }
            else -> return START_NOT_STICKY
        }
    }

    private fun startVpn() {
        if (isRunning) return
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            log("vpn_start_blocked_notification_permission")
            stopSelf()
            return
        }
        try {
            // Enter foreground immediately to meet the foreground-service deadline.
            startForegroundCompat()

            val policy = JSONObject(BgPolicyStore.getPolicyJson(this))
            if (!policy.optBoolean("enabled", false)) {
                log("vpn_start_skipped_policy_disabled")
                stopVpn()
                return
            }

            val requested = policy.optJSONArray("blacklist")
            val blacklist = LinkedHashSet<String>()
            if (requested != null) {
                for (i in 0 until requested.length()) {
                    val pkg = requested.optString(i, "")
                    if (pkg.isNotBlank() && pkg != packageName) blacklist.add(pkg)
                }
            }
            if (blacklist.isEmpty()) {
                log("vpn_start_skipped_empty_blacklist")
                stopVpn()
                return
            }

            // Use an allow-list rather than enumerating every installed app.
            // Only selected blacklist packages enter this VPN. Unlisted, hidden,
            // newly installed and system packages remain outside it by default.
            val builder = Builder()
                .setSession("NOVA Background Guard")
                .setMtu(1500)
                .addAddress("10.1.10.1", 32)
                .addRoute("0.0.0.0", 0)
                // Route IPv6 too, or selected apps may bypass the IPv4 tunnel.
                .addAddress("fd00:1:fd00:1::1", 128)
                .addRoute("::", 0)
                .addDnsServer("10.1.10.2")

            var allowedCount = 0
            var missingCount = 0
            for (pkg in blacklist) {
                try {
                    packageManager.getApplicationInfo(pkg, 0)
                    builder.addAllowedApplication(pkg)
                    allowedCount++
                } catch (_: PackageManager.NameNotFoundException) {
                    missingCount++
                } catch (error: Exception) {
                    log("vpn_allowlist_configuration_failed", error.message)
                    throw IllegalStateException("Cannot safely configure VPN app allow-list", error)
                }
            }

            if (allowedCount == 0) {
                log("vpn_start_skipped_no_installed_blacklist_packages")
                stopVpn()
                return
            }

            val established = builder.establish()
            if (established == null) {
                log("vpn_establish_returned_null")
                stopVpn()
                return
            }

            tun = established
            stopping = false
            isRunning = true
            drainThread = Thread({ drainTun(established) }, "NovaVpnDrain").also { it.start() }

            log(
                "vpn_established",
                "blacklist=" + allowedCount + ";missing=" + missingCount +
                    ";routing=allowlist;ipv4=true;ipv6=true"
            )
            Log.i(TAG, "VPN established")
        } catch (error: Exception) {
            Log.e(TAG, "VPN start failed", error)
            log("vpn_start_failed", error.message ?: error.javaClass.simpleName)
            stopVpn()
        }
    }

    private fun drainTun(descriptor: ParcelFileDescriptor) {
        try {
            FileInputStream(descriptor.fileDescriptor).use { input ->
                val buffer = ByteArray(32767)
                while (!stopping) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    // Deliberately discard every packet; this is not a forwarder.
                }
            }
        } catch (error: IOException) {
            if (!stopping) Log.w(TAG, "TUN read ended", error)
        } catch (error: Exception) {
            if (!stopping) Log.e(TAG, "Unexpected TUN drain error", error)
        }
    }

    private fun stopVpn() {
        stopping = true
        isRunning = false
        // Closing the descriptor first unblocks the drain thread's blocking read.
        try { tun?.close() } catch (_: Exception) {}
        tun = null
        try { drainThread?.join(1200) } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        drainThread = null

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
        log("vpn_service_destroyed")
        stopping = true
        isRunning = false
        try { tun?.close() } catch (_: Exception) {}
        tun = null
        try { drainThread?.join(1200) } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        drainThread = null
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
                        description = "Persistent notification while app blocking is active"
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
            .setContentText("فیلتر ترافیک برنامه‌های مسدودشده فعال است")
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

    private fun log(event: String, message: String? = null) {
        val details = JSONObject()
        if (!message.isNullOrBlank()) details.put("message", message.take(500))
        BgPolicyStore.appendLog(this, event, details)
    }
}
