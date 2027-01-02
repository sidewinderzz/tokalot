package com.tokalot.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/** The battery, for big on-device jobs: they wait below [LOW]% when the phone isn't charging (Shelby's pick, January 2027). */
object Battery {
    const val LOW = 30

    /** Below [LOW]% and not plugged in. False when it can't be told. */
    fun low(ctx: Context): Boolean {
        val i = runCatching { ctx.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull() ?: return false
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        if (level < 0 || scale <= 0 || plugged) return false
        return level * 100 / scale < LOW
    }
}
