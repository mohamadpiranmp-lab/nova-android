package com.nova.app.data

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class GuardPolicyEvaluatorTest {

    @Test
    fun normalModeRoutesOnlyBlacklistWhenNoRestrictionIsActive() {
        val policy = JSONObject()
            .put("enabled", true)
            .put("batteryMin", 20)
            .put("blacklist", JSONArray().put("com.example.blocked"))
            .put("whitelist", JSONArray().put("com.example.allowed"))

        val plan = GuardPolicyEvaluator.evaluate(policy, 12, 80, 1_000L)

        assertEquals(GuardPolicyEvaluator.Mode.BLACKLIST, plan.mode)
        assertEquals(listOf("com.example.blocked"), plan.packages)
    }

    @Test
    fun sleepWindowActivatesRestrictedModeAndUsesWhitelist() {
        val policy = JSONObject()
            .put("enabled", true)
            .put("sleepStart", 22)
            .put("sleepEnd", 6)
            .put("whitelist", JSONArray().put("com.example.essential"))

        val plan = GuardPolicyEvaluator.evaluate(policy, 23, 80, 1_000L)

        assertEquals(GuardPolicyEvaluator.Mode.RESTRICTED, plan.mode)
        assertEquals(listOf("com.example.essential"), plan.packages)
        assertEquals("sleep", plan.reason)
    }

    @Test
    fun lowBatteryAndStrictUntilActivateRestrictedModeEvenWithEmptyWhitelist() {
        val lowBatteryPolicy = JSONObject()
            .put("enabled", true)
            .put("batteryMin", 25)
            .put("whitelist", JSONArray())

        val lowBatteryPlan = GuardPolicyEvaluator.evaluate(lowBatteryPolicy, 12, 10, 1_000L)
        assertEquals(GuardPolicyEvaluator.Mode.RESTRICTED, lowBatteryPlan.mode)
        assertEquals(emptyList<String>(), lowBatteryPlan.packages)
        assertEquals("low_battery", lowBatteryPlan.reason)

        val strictPolicy = JSONObject()
            .put("enabled", true)
            .put("strictUntil", 5_000L)
            .put("whitelist", JSONArray().put("com.example.critical"))

        val strictPlan = GuardPolicyEvaluator.evaluate(strictPolicy, 12, 80, 1_000L)
        assertEquals(GuardPolicyEvaluator.Mode.RESTRICTED, strictPlan.mode)
        assertEquals(listOf("com.example.critical"), strictPlan.packages)
        assertEquals("strict", strictPlan.reason)
    }

    @Test
    fun unavailableBatteryFailsOpenAndEqualSleepHoursDisableSleepWindow() {
        val policy = JSONObject()
            .put("enabled", true)
            .put("sleepStart", 0)
            .put("sleepEnd", 0)
            .put("batteryMin", 20)
            .put("blacklist", JSONArray().put("com.example.blocked"))

        val plan = GuardPolicyEvaluator.evaluate(policy, 0, -1, 1_000L)

        assertEquals(GuardPolicyEvaluator.Mode.BLACKLIST, plan.mode)
        assertEquals(listOf("com.example.blocked"), plan.packages)
    }

    @Test
    fun disabledPolicyAndNoActiveRuleProduceNoVpnPlan() {
        val disabled = GuardPolicyEvaluator.evaluate(JSONObject(), 23, 1, 1_000L)
        assertEquals(GuardPolicyEvaluator.Mode.NONE, disabled.mode)

        val enabledNoRules = JSONObject()
            .put("enabled", true)
            .put("sleepStart", 0)
            .put("sleepEnd", 0)
            .put("batteryMin", 0)
            .put("strictUntil", 0L)
            .put("blacklist", JSONArray())
        val none = GuardPolicyEvaluator.evaluate(enabledNoRules, 12, 90, 1_000L)
        assertEquals(GuardPolicyEvaluator.Mode.NONE, none.mode)
    }
}
