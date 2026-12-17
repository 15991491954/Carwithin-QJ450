package com.example.carwithin

import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.PowerManager

/** Diagnostics for the lock-screen disconnect investigation. Logging only; no behavior change. */
internal object PowerDiagnostics {
    /** elapsedRealtime keeps counting during CPU deep sleep, uptimeMillis does not. */
    fun deepSleepMs(realtimeDelta: Long, uptimeDelta: Long): Long = (realtimeDelta - uptimeDelta).coerceAtLeast(0)

    /**
     * Describes an abnormal periodic tick, or returns null for a normal one.
     * Deep sleep ≥ 500 ms means the CPU was suspended; a tick ≥ 2 s late without sleep means the
     * sampled thread woke or ran late. These clocks alone cannot identify the cause.
     */
    fun describeTick(realtimeDelta: Long, uptimeDelta: Long, expectedMs: Long): String? {
        val sleep = deepSleepMs(realtimeDelta, uptimeDelta)
        val late = (realtimeDelta - expectedMs).coerceAtLeast(0)
        if (sleep < 500 && late < 2000) return null
        return buildString {
            append("计时器迟到 ").append(late).append(" ms（应隔 ").append(expectedMs).append(" ms，实际 ").append(realtimeDelta).append(" ms）")
            if (sleep >= 500) append("；期间 CPU 深度休眠 ").append(sleep).append(" ms")
            else append("；CPU 未休眠，采样线程执行延迟，原因待结合运行时数据判断")
        }
    }

    /**
     * Watchdog variant measures this thread's late wake. It cannot establish a process freeze.
     */
    fun describeStall(realtimeDelta: Long, uptimeDelta: Long, expectedMs: Long): String? {
        val late = (realtimeDelta - expectedMs).coerceAtLeast(0)
        if (late < 1000) return null
        val sleep = deepSleepMs(realtimeDelta, uptimeDelta)
        return "线程晚醒，停顿 $late ms" + if (sleep >= 500) "（期间 CPU 深度休眠 $sleep ms）" else "（CPU 未休眠，调度或执行延迟原因待查）"
    }

    fun runtimeSample(context: Context): RuntimeDiagnostics.Sample {
        val started = android.os.SystemClock.elapsedRealtime()
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val importance = runCatching {
            ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance
        }.getOrNull()
        val stats = runCatching { android.os.Debug.getRuntimeStats() }.getOrNull()
        val runtime = Runtime.getRuntime()
        val cpu = runCatching { android.os.Process.getElapsedCpuTime() }.getOrNull()
        val heap = runtime.totalMemory() - runtime.freeMemory()
        val state = "亮屏=${power?.isInteractive ?: "不可用"}，锁屏=${keyguard?.isKeyguardLocked ?: "不可用"}，进程重要性=${importance ?: "不可用"}"
        return RuntimeDiagnostics.Sample(android.os.SystemClock.elapsedRealtime(), cpu,
            stats?.get("art.gc.gc-count")?.toLongOrNull(), stats?.get("art.gc.gc-time")?.toLongOrNull(),
            heap, state,
            stats?.get("art.gc.blocking-gc-count")?.toLongOrNull(),
            stats?.get("art.gc.blocking-gc-time")?.toLongOrNull(),
            stats?.get("art.gc.bytes-allocated")?.toLongOrNull(), started)
    }

    /** Process importance, standby bucket, thermal status and battery (power-policy context for freezes). */
    fun processSnapshot(context: Context): String {
        val parts = mutableListOf<String>()
        runCatching {
            val info = ActivityManager.RunningAppProcessInfo()
            ActivityManager.getMyMemoryState(info)
            parts += "进程重要性=" + info.importance
        }
        if (Build.VERSION.SDK_INT >= 28) runCatching {
            val usage = context.getSystemService(android.app.usage.UsageStatsManager::class.java)
            parts += "待机分组=" + usage?.appStandbyBucket
        }
        if (Build.VERSION.SDK_INT >= 29) runCatching {
            parts += "温控=" + context.getSystemService(PowerManager::class.java)?.currentThermalStatus
        }
        runCatching {
            val battery = context.getSystemService(android.os.BatteryManager::class.java)
            parts += "电量=" + battery?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) + "%"
            parts += "充电=" + battery?.isCharging
        }
        return parts.joinToString("，")
    }

    /** Current screen, keyguard and power-policy state in one line. */
    fun snapshot(context: Context): String {
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val activity = context.getSystemService(ActivityManager::class.java)
        val parts = mutableListOf<String>()
        parts += "亮屏=" + (power?.isInteractive ?: "?")
        parts += "锁屏=" + (keyguard?.isKeyguardLocked ?: "?")
        parts += "省电=" + (power?.isPowerSaveMode ?: "?")
        parts += "Doze=" + (power?.isDeviceIdleMode ?: "?")
        parts += "忽略电池优化=" + (power?.isIgnoringBatteryOptimizations(context.packageName) ?: "?")
        if (Build.VERSION.SDK_INT >= 28) parts += "后台受限=" + (activity?.isBackgroundRestricted ?: "?")
        return parts.joinToString("，")
    }
}
