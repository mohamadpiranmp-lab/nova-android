// NOVA Native Bridge Diagnostic
// Injected by MainActivity after the trusted NOVA page finishes loading.
// Safe checks only: no policy changes, no settings screens, no log deletion.

(function () {
  "use strict";

  function runNovaNativeDiag() {
    const bridge = window.NovaNative;
    const report = {
      timestamp: new Date().toISOString(),
      interfaceName: "NovaNative",
      interfaceExists: typeof bridge !== "undefined",
      tests: [],
      summary: { passed: 0, failed: 0, warnings: 0 }
    };

    function add(name, status, detail) {
      report.tests.push({ name, status, detail: detail || "" });
      report.summary[status]++;
    }

    if (!bridge) {
      report.fatal = 'window.NovaNative is unavailable. Check addJavascriptInterface(jsBridge, "NovaNative").';
      console.error("NOVA_NATIVE_DIAG " + JSON.stringify(report));
      return report;
    }

    const expectedMethods = [
      "getBattery", "getDeviceInfo", "getMemoryInfo", "getStorageInfo", "getWifiInfo",
      "getPermissions", "isRooted", "hasUsagePermission", "openUsageSettings",
      "getUsageStats", "getTrafficStats", "getInstalledApps", "clearAppCache",
      "startVpnBlock", "requestVpnConsent", "stopVpnBlock", "isVpnActive",
      "hasNotificationPermission", "requestNotificationPermission", "getPolicy",
      "setPolicy", "patchPolicy", "getGuardLog", "clearGuardLog"
    ];

    expectedMethods.forEach(function (name) {
      const exists = typeof bridge[name] === "function";
      add("exists:" + name, exists ? "passed" : "failed",
        exists ? "method exposed" : "method missing");
    });

    const readOnlyMethods = [
      "getBattery", "getDeviceInfo", "getMemoryInfo", "getStorageInfo", "getWifiInfo",
      "getPermissions", "isRooted", "hasUsagePermission", "hasNotificationPermission",
      "getTrafficStats", "getInstalledApps", "isVpnActive",
      "getPolicy", "getGuardLog"
    ];

    const parsedResults = {};
    readOnlyMethods.forEach(function (name) {
      if (typeof bridge[name] !== "function") return;
      try {
        const raw = bridge[name]();
        if (typeof raw !== "string") {
          add("call:" + name, "failed", "expected String, got " + typeof raw);
          return;
        }
        const parsed = JSON.parse(raw);
        parsedResults[name] = parsed;
        add("call:" + name, typeof parsed.ok === "boolean" ? "passed" : "warnings",
          typeof parsed.ok === "boolean" ? "valid JSON; ok=" + parsed.ok :
            'valid JSON but missing boolean "ok"');
      } catch (error) {
        add("call:" + name, "failed", String(error && error.message || error));
      }
    });

    if (typeof bridge.getUsageStats === "function") {
      try {
        const result = JSON.parse(bridge.getUsageStats(24));
        if (result.ok === true) {
          add("call:getUsageStats", "passed", "usage query returned " +
            (Array.isArray(result.items) ? result.items.length : 0) + " items");
        } else if (result.permissionRequired === true) {
          add("call:getUsageStats", "warnings", "Usage Access permission has not been granted");
        } else {
          add("call:getUsageStats", "failed", result.error || "usage query failed");
        }
      } catch (error) {
        add("call:getUsageStats", "failed", String(error && error.message || error));
      }
    }

    const policyResult = parsedResults.getPolicy;
    if (policyResult && policyResult.ok === true && policyResult.policy) {
      const expectedPolicyKeys = [
        "enabled", "sleepStart", "sleepEnd", "batteryMin",
        "budgetMB", "budgetUsedMB", "strictUntil", "whitelist", "blacklist"
      ];
      const missing = expectedPolicyKeys.filter(function (key) {
        return !Object.prototype.hasOwnProperty.call(policyResult.policy, key);
      });
      add("schema:getPolicy", missing.length === 0 ? "passed" : "failed",
        missing.length === 0 ? "all 9 BgPolicyStore keys present" :
          "missing keys: " + missing.join(", "));
      // enabled is user-configurable; runtime diagnostics must not assume it is still false.
    } else {
      add("schema:getPolicy", "failed", "getPolicy did not return {ok:true, policy:{...}}");
    }

    const logResult = parsedResults.getGuardLog;
    if (logResult && logResult.ok === true && Array.isArray(logResult.items)) {
      const malformed = logResult.items.some(function (item) {
        return !item || typeof item.timestamp !== "number" ||
          typeof item.event !== "string" ||
          (item.details != null && typeof item.details !== "object");
      });
      add("schema:getGuardLog", malformed ? "warnings" : "passed",
        malformed ? "one or more log entries differ from timestamp/event/details" :
          "log uses timestamp/event/details");
    } else {
      add("schema:getGuardLog", "failed", "expected {ok:true, items:[...]}");
    }

    // Invalid setPolicy inputs are rejected without changing stored policy.
    if (typeof bridge.setPolicy === "function") {
      try {
        const result = JSON.parse(bridge.setPolicy('{"__invalid_key__":1}'));
        add("validation:setPolicy_unknown_key", result.ok === false ? "passed" : "failed",
          result.ok === false ? "unknown key rejected" : "unknown key was accepted");
      } catch (error) {
        add("validation:setPolicy_unknown_key", "failed", String(error && error.message || error));
      }

      try {
        const result = JSON.parse(bridge.setPolicy(""));
        add("validation:setPolicy_empty", result.ok === false ? "passed" : "failed",
          result.ok === false ? "empty input rejected" : "empty input was accepted");
      } catch (error) {
        add("validation:setPolicy_empty", "failed", String(error && error.message || error));
      }
    }

    // BgPolicyStore explicitly treats an empty patch as a successful no-op.
    if (typeof bridge.patchPolicy === "function") {
      try {
        const result = JSON.parse(bridge.patchPolicy("{}"));
        add("validation:patchPolicy_empty_object", result.ok === true ? "passed" : "failed",
          result.ok === true ? "empty patch accepted as no-op" : "empty patch rejected");
      } catch (error) {
        add("validation:patchPolicy_empty_object", "failed", String(error && error.message || error));
      }
    }

    console.log("NOVA_NATIVE_DIAG " + JSON.stringify(report));
    return report;
  }

  window.novaNativeDiag = runNovaNativeDiag;
  if (document.readyState === "complete") {
    window.setTimeout(runNovaNativeDiag, 800);
  } else {
    window.addEventListener("load", function () {
      window.setTimeout(runNovaNativeDiag, 800);
    }, { once: true });
  }
})();