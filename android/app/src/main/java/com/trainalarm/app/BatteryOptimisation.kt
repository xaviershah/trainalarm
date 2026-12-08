package com.trainalarm.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

/** Whether the OS lets the app run in the background unrestricted, and a way to open the page that changes it. */
interface BatteryOptimisation {
    fun isIgnoringOptimisations(): Boolean

    /** Opens the system battery-optimisation list; false if the device has no screen for it. */
    fun openSettings(): Boolean
}

class SystemBatteryOptimisation(private val context: Context) : BatteryOptimisation {
    override fun isIgnoringOptimisations(): Boolean =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

    override fun openSettings(): Boolean {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Some devices have no screen for this; starting it blind would crash.
        if (intent.resolveActivity(context.packageManager) == null) return false
        context.startActivity(intent)
        return true
    }
}
