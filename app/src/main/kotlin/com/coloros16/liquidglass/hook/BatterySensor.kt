package com.coloros16.liquidglass.hook

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build

internal class BatterySensor(private val context: Context) {
    private val manager = context.getSystemService(BatteryManager::class.java)
    private val statusFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
    private val currentUnit = HardwareReadings.primaryBatteryCurrentUnit(Build.MODEL, Build.DEVICE)

    fun parse(raw: String): HardwareReadings.Reading = HardwareReadings.parse(raw, currentUnit)

    fun readPlatform(): HardwareReadings.BatteryReading {
        val status = runCatching { context.registerReceiver(null, statusFilter) }.getOrNull()
        if (status?.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true) == false) return HardwareReadings.empty.battery
        val percent = status?.let {
            HardwareReadings.batteryPercent(it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
                it.getIntExtra(BatteryManager.EXTRA_SCALE, 0))
        } ?: property(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
        val voltage = status?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val current = property(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            ?: property(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)
        val power = current?.let { HardwareReadings.batteryPower(it, voltage * 1_000L, currentUnit) }
        return HardwareReadings.BatteryReading(power, percent)
    }

    private fun property(property: Int): Int? {
        val value = runCatching { manager?.getLongProperty(property) }.getOrNull() ?: return null
        return value.takeIf { it in (Int.MIN_VALUE.toLong() + 1)..Int.MAX_VALUE.toLong() }?.toInt()
    }
}
