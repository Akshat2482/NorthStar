package com.akshat2482.northstar

import android.app.ActivityManager
import android.content.Context

/** Lite mode trades 3D buildings, terrain and frame rate for smoothness on slower phones. */
object Perf {
    private var mode = "auto" // auto, lite or full
    private var lowMemory = false

    fun init(context: Context) {
        val app = context.applicationContext
        mode = app.getSharedPreferences("northstar", Context.MODE_PRIVATE).getString("perf", "auto") ?: "auto"
        val manager = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
        // Phones with 8 GB of memory or less (budget and mid-range) start in lite mode.
        lowMemory = manager.isLowRamDevice || info.totalMem <= 8_400L * 1024 * 1024
    }

    val lite: Boolean get() = when (mode) { "lite" -> true; "full" -> false; else -> lowMemory }
    val fps: Int get() = if (lite) 30 else 60
    val tickMs: Long get() = if (lite) 50L else 33L

    val modeIndex: Int get() = when (mode) { "lite" -> 1; "full" -> 2; else -> 0 }

    fun setMode(context: Context, index: Int) {
        mode = when (index) { 1 -> "lite"; 2 -> "full"; else -> "auto" }
        context.applicationContext.getSharedPreferences("northstar", Context.MODE_PRIVATE).edit().putString("perf", mode).apply()
    }
}
