package app.grabador

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.*
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.*
import android.provider.Settings

// Android's own state as whole objects for the log ([diag] with an object): built on the log's thread, each part by itself. No names of devices, networks or people.

/** Permissions, settings, both sides, the call service and the phone: what was true when something went wrong. */
internal fun everything(c: Context): Map<String, Any?> = mapOf(
    "permissions" to tried { permissions(c) }, "settings" to tried { Prefs(c).all() }, "both" to tried { Both.all() }, "service" to tried { GrabadorService.instance?.all() }, "device" to device(c),
)

/** Every permission the app asks for in its manifest, and the leaves Android keeps apart from them. */
internal fun permissions(c: Context): Map<String, Any?> = c.packageManager.getPackageInfo(c.packageName, PackageManager.GET_PERMISSIONS).run {
    requestedPermissions.orEmpty().associate { it.substringAfterLast('.').lowercase() to (c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED) }
} + mapOf(
    "accessibility_service" to accessibilityOn(c), "no_battery_saving" to c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName),
    "exact_alarms" to c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms(), "notifications" to c.getSystemService(NotificationManager::class.java).areNotificationsEnabled(),
)

internal fun device(c: Context): Map<String, Any?> {
    val power = c.getSystemService(PowerManager::class.java)
    return mapOf(
        "battery" to tried {
            val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            fun n(k: String) = i?.getIntExtra(k, -1)
            mapOf("level" to n(BatteryManager.EXTRA_LEVEL), "of" to n(BatteryManager.EXTRA_SCALE), "charging" to c.getSystemService(BatteryManager::class.java).isCharging, "plugged" to n(BatteryManager.EXTRA_PLUGGED), "status" to n(BatteryManager.EXTRA_STATUS), "tenths_c" to n(BatteryManager.EXTRA_TEMPERATURE))
        },
        "power" to tried { mapOf("power_save" to power.isPowerSaveMode, "doze" to power.isDeviceIdleMode, "screen_on" to power.isInteractive, "thermal" to power.currentThermalStatus) },
        "standby_bucket" to tried { c.getSystemService(UsageStatsManager::class.java).appStandbyBucket }, // 5 exempted, 10 active, 20 working set, 30 frequent, 40 rare, 45 restricted
        "background_restricted" to tried { c.getSystemService(ActivityManager::class.java).isBackgroundRestricted },
        "network" to tried {
            c.getSystemService(ConnectivityManager::class.java).run { getNetworkCapabilities(activeNetwork) }?.run {
                mapOf(
                    "type" to listOf("cellular", "wifi", "bluetooth", "ethernet", "vpn").filterIndexed { i, _ -> hasTransport(i) }, "metered" to !hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
                    "validated" to hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED), "roaming" to !hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING), "down_kbps" to linkDownstreamBandwidthKbps, "up_kbps" to linkUpstreamBandwidthKbps,
                )
            }
        },
        "storage" to tried { StatFs(c.filesDir.path).run { mapOf("free" to availableBytes, "total" to totalBytes) } },
        "memory" to tried {
            val m = ActivityManager.MemoryInfo().also(c.getSystemService(ActivityManager::class.java)::getMemoryInfo)
            Runtime.getRuntime().run { mapOf("free" to m.availMem, "total" to m.totalMem, "low" to m.lowMemory, "low_under" to m.threshold, "app_used" to totalMemory() - freeMemory(), "app_max" to maxMemory()) }
        },
        "uptime_ms" to SystemClock.elapsedRealtime(), "awake_ms" to SystemClock.uptimeMillis(), "process_ms" to SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime(), "pid" to Process.myPid(),
        "boots" to tried { Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1) }, "zone" to java.time.ZoneId.systemDefault(),
        "app" to tried { c.packageManager.getPackageInfo(c.packageName, 0).run { mapOf("version" to versionName, "code" to longVersionCode, "updated_at" to lastUpdateTime) } },
        "android" to mapOf("sdk" to Build.VERSION.SDK_INT, "patch" to Build.VERSION.SECURITY_PATCH, "build" to Build.VERSION.INCREMENTAL, "maker" to Build.MANUFACTURER, "model" to Build.MODEL),
    )
}

/** Where the sound goes and who holds the microphones. The product names stay out: a headset may carry its owner's. */
internal fun audio(c: Context): Map<String, Any?> = c.getSystemService(AudioManager::class.java).run {
    fun one(d: AudioDeviceInfo?) = d?.let { mapOf("id" to it.id, "type" to it.type, "is" to routeLabel(it.type)) }
    mapOf(
        "mode" to modeName(mode), "call_device" to tried { one(communicationDevice) }, "microphone_mute" to isMicrophoneMute, "music" to isMusicActive,
        "inputs" to tried { getDevices(AudioManager.GET_DEVICES_INPUTS).map(::one) }, "outputs" to tried { getDevices(AudioManager.GET_DEVICES_OUTPUTS).map(::one) },
        "recording_now" to tried { activeRecordingConfigurations.map { mapOf("source" to it.clientAudioSource, "session" to it.clientAudioSessionId, "silenced" to it.isClientSilenced, "device" to one(it.audioDevice), "hz" to it.clientFormat.sampleRate) } },
    )
}

private val EXITS = listOf("unknown", "exit_self", "signaled", "low_memory", "crash", "crash_native", "anr", "initialization_failure", "permission_change", "excessive_resource_usage", "user_requested", "user_stopped", "dependency_died", "other", "freezer", "package_state_change", "package_updated")

/** All of it but the trace. The subreason has no method of its own: it is read from the object's text. */
internal fun ApplicationExitInfo.all(): Map<String, Any?> = mapOf(
    "timestamp" to timestamp, "reason" to reason, "reason_is" to EXITS.getOrNull(reason), "subreason" to Regex("subreason=(\\S+(?: \\([^)]*\\))?)").find(toString())?.groupValues?.get(1),
    "status" to status, "importance" to importance, "pss_kb" to pss, "rss_kb" to rss, "description" to description, "process" to processName, "pid" to pid, "uid" to realUid, "package_uid" to packageUid, "defining_uid" to definingUid,
)

internal fun AccessibilityServiceInfo.all(): Map<String, Any?> = mapOf("id" to id, "events" to eventTypes, "feedback" to feedbackType, "flags" to flags, "capabilities" to capabilities, "timeout_ms" to notificationTimeout)
