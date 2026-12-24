package com.nova.app

import android.app.Application
import android.content.Context
import com.nova.app.data.BgPolicyStore
import com.nova.app.services.NovaVpnService
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
// Use a plain Application so NovaApp's periodic WorkManager startup is not part of unit tests.
class JsBridgeIntegrationTest {

    private lateinit var context: Context
    private lateinit var bridge: JsBridge

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("nova_bg_guard", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        context.getSharedPreferences("nova_vpn_runtime", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        bridge = JsBridge(context)
    }

    @Test
    fun policyBridgeMethodsReturnJsonStringsAndPersistTheSameContract() {
        val initial = JSONObject(bridge.getPolicy())
        assertTrue(initial.getBoolean("ok"))
        assertFalse(initial.getJSONObject("policy").getBoolean("enabled"))

        val update = JSONObject()
            .put("enabled", true)
            .put("blacklist", JSONArray().put("com.example.blocked"))
        assertTrue(JSONObject(bridge.setPolicy(update.toString())).getBoolean("ok"))

        val patch = JSONObject(bridge.patchPolicy(JSONObject().put("batteryMin", 25).toString()))
        assertTrue(patch.getBoolean("ok"))

        val stored = JSONObject(bridge.getPolicy()).getJSONObject("policy")
        assertTrue(stored.getBoolean("enabled"))
        assertEquals(25, stored.getInt("batteryMin"))
        assertEquals("com.example.blocked", stored.getJSONArray("blacklist").getString(0))
    }

    @Test
    fun vpnStartIsRefusedWhenPolicyIsDisabledOrBlacklistIsEmpty() {
        val disabled = JSONObject(bridge.startVpnBlock())
        assertFalse(disabled.getBoolean("ok"))
        assertEquals("policy_disabled", disabled.getString("error"))

        assertTrue(JSONObject(bridge.setPolicy(JSONObject().put("enabled", true).put("batteryMin", 0).toString())).getBoolean("ok"))
        val empty = JSONObject(bridge.startVpnBlock())
        assertFalse(empty.getBoolean("ok"))
        assertEquals("empty_blacklist", empty.getString("error"))
    }

    @Test
    fun notificationPermissionBridgeReportsAStableJsonContract() {
        val permission = JSONObject(bridge.hasNotificationPermission())
        assertTrue(permission.getBoolean("ok"))
        assertTrue(permission.has("granted"))
    }

    @Test
    fun explicitVpnStopPersistsUntilAUserStartClearsIt() {
        NovaVpnService.stop(context)
        assertTrue(NovaVpnService.isManuallyStopped(context))

        NovaVpnService.clearManualStop(context)
        assertFalse(NovaVpnService.isManuallyStopped(context))
    }

    @Test
    fun policyDrivenStopDoesNotSetTheManualStopLatch() {
        NovaVpnService.stopForPolicy(context)
        assertFalse(NovaVpnService.isManuallyStopped(context))
    }

    @Test
    fun guardLogBridgeReturnsTimestampEventDetailsArray() {
        BgPolicyStore.appendLog(context, "integration_test", JSONObject().put("source", "test"))

        val result = JSONObject(bridge.getGuardLog())
        assertTrue(result.getBoolean("ok"))
        val item = result.getJSONArray("items").getJSONObject(0)
        assertEquals("integration_test", item.getString("event"))
        assertTrue(item.getLong("timestamp") > 0L)
        assertEquals("test", item.getJSONObject("details").getString("source"))
    }
}
