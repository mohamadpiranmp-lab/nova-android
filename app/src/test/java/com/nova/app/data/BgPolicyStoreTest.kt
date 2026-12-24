package com.nova.app.data

import android.app.Application
import android.content.Context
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
class BgPolicyStoreTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("nova_bg_guard", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun defaultPolicyIsDisabledAndContainsOnlySupportedKeys() {
        val policy = JSONObject(BgPolicyStore.getPolicyJson(context))

        assertFalse(policy.getBoolean("enabled"))
        assertEquals(0, policy.getInt("sleepStart"))
        assertEquals(0, policy.getInt("sleepEnd"))
        assertEquals(20, policy.getInt("batteryMin"))
        assertTrue(policy.getJSONArray("blacklist").length() == 0)
        assertTrue(policy.getJSONArray("whitelist").length() == 0)
        assertEquals(
            setOf(
                "enabled", "sleepStart", "sleepEnd", "batteryMin", "budgetMB",
                "budgetUsedMB", "strictUntil", "whitelist", "blacklist"
            ),
            policy.keys().asSequence().toSet()
        )
    }

    @Test
    fun setPolicyMergesDefaultsAndPersistsValidatedValues() {
        val supplied = JSONObject()
            .put("enabled", true)
            .put("sleepStart", 22)
            .put("sleepEnd", 6)
            .put("blacklist", JSONArray().put("com.example.BlockedApp"))

        assertTrue(BgPolicyStore.setPolicyJson(context, supplied.toString()))

        val stored = JSONObject(BgPolicyStore.getPolicyJson(context))
        assertTrue(stored.getBoolean("enabled"))
        assertEquals(22, stored.getInt("sleepStart"))
        assertEquals(6, stored.getInt("sleepEnd"))
        assertEquals(20, stored.getInt("batteryMin"))
        assertEquals("com.example.BlockedApp", stored.getJSONArray("blacklist").getString(0))
    }

    @Test
    fun rejectsUnknownKeysEmptySetAndInvalidPackageNames() {
        assertFalse(BgPolicyStore.setPolicyJson(context, ""))
        assertFalse(BgPolicyStore.setPolicyJson(context, JSONObject().put("wifiOnly", true).toString()))

        val invalidPackage = JSONObject()
            .put("enabled", true)
            .put("blacklist", JSONArray().put("not a package"))
        assertFalse(BgPolicyStore.setPolicyJson(context, invalidPackage.toString()))
        assertFalse(JSONObject(BgPolicyStore.getPolicyJson(context)).getBoolean("enabled"))
    }

    @Test
    fun patchUpdatesOnlyProvidedFieldsAndRejectsUnknownKeys() {
        assertTrue(BgPolicyStore.setPolicyJson(context, JSONObject().put("enabled", true).toString()))
        assertTrue(BgPolicyStore.patchPolicyJson(context, JSONObject().put("batteryMin", 35).toString()))
        assertTrue(BgPolicyStore.patchPolicyJson(context, "{}"))

        val stored = JSONObject(BgPolicyStore.getPolicyJson(context))
        assertTrue(stored.getBoolean("enabled"))
        assertEquals(35, stored.getInt("batteryMin"))
        assertFalse(BgPolicyStore.patchPolicyJson(context, JSONObject().put("anomalyBlock", true).toString()))
        assertEquals(35, JSONObject(BgPolicyStore.getPolicyJson(context)).getInt("batteryMin"))
    }

    @Test
    fun guardLogIsBoundedAndUsesStableTimestampEventDetailsSchema() {
        repeat(105) { index ->
            BgPolicyStore.appendLog(
                context,
                "event-$index",
                JSONObject().put("index", index)
            )
        }

        val items = JSONArray(BgPolicyStore.getLogJson(context))
        assertEquals(100, items.length())
        assertEquals("event-5", items.getJSONObject(0).getString("event"))
        assertEquals("event-104", items.getJSONObject(99).getString("event"))
        assertTrue(items.getJSONObject(99).getLong("timestamp") > 0L)
        assertEquals(104, items.getJSONObject(99).getJSONObject("details").getInt("index"))

        assertTrue(BgPolicyStore.clearLog(context))
        assertEquals(0, JSONArray(BgPolicyStore.getLogJson(context)).length())
    }

    @Test
    fun acceptsMaximumStrictUntilWithoutFloatingPointRounding() {
        val policy = JSONObject()
            .put("enabled", true)
            .put("strictUntil", Long.MAX_VALUE)

        assertTrue(BgPolicyStore.setPolicyJson(context, policy.toString()))
        assertEquals(Long.MAX_VALUE, JSONObject(BgPolicyStore.getPolicyJson(context)).getLong("strictUntil"))
    }
}
