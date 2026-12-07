package com.coloros16.liquidglass.ui

import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.coloros16.liquidglass.App
import com.coloros16.liquidglass.R
import com.coloros16.liquidglass.config.Prefs
import com.coloros16.liquidglass.hook.BatterySensor
import com.coloros16.liquidglass.hook.HardwareReadings
import com.coloros16.liquidglass.hook.HardwareSensorPipe
import com.coloros16.liquidglass.hook.RuntimeWorkPolicy
import com.coloros16.liquidglass.root.RootHardwareSampler
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.radiobutton.MaterialRadioButton
import io.github.libxposed.service.XposedService

internal object BatteryPowerDialog {
    fun show(activity: AppCompatActivity) {
        val context = activity.applicationContext
        val sensor = BatterySensor(context)
        val pipe = HardwareSensorPipe(root = false)
        val worker = RuntimeWorkPolicy.executor("DreamGlass-battery-preview")
        val handler = Handler(Looper.getMainLooper())
        val margin = DreamUi.dp(activity, 24)
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(margin, margin / 2, margin, 0)
        }
        val current = TextView(activity).apply { textSize = 24f }
        val raw = TextView(activity).apply { textSize = 14f }
        val hint = TextView(activity).apply { setText(R.string.battery_power_calibration_hint) }
        val offline = TextView(activity).apply { setText(R.string.battery_power_framework_unavailable) }
        val choices = RadioGroup(activity)
        val single = MaterialRadioButton(activity).apply {
            id = View.generateViewId()
            setText(R.string.battery_power_single)
        }
        val double = MaterialRadioButton(activity).apply {
            id = View.generateViewId()
            setText(R.string.battery_power_double)
        }
        choices.addView(single)
        choices.addView(double)
        panel.addView(current)
        panel.addView(raw)
        panel.addView(choices)
        panel.addView(hint)
        panel.addView(offline)

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.battery_power_calibration)
            .setView(panel)
            .setPositiveButton(android.R.string.ok, null)
            .create()
        var doublePower = false
        var power: HardwareReadings.BatteryPower? = null
        var sampling = false

        fun renderPower() {
            val sample = power
            current.text = if (sample == null) activity.getString(R.string.battery_power_unavailable)
                else activity.getString(R.string.battery_power_now, sample.calibrated(doublePower).watts)
            raw.text = if (sample == null) "" else activity.getString(R.string.battery_power_base, sample.watts)
        }

        fun syncPreference(service: XposedService?) {
            val value = runCatching { service?.let { Prefs.remote(it).getBoolean(Prefs.KEY_BATTERY_POWER_DOUBLE, false) } }
                .getOrNull()
            if (value != null) doublePower = value
            single.isEnabled = value != null
            double.isEnabled = value != null
            offline.visibility = if (value == null) View.VISIBLE else View.GONE
            choices.check(if (doublePower) double.id else single.id)
            renderPower()
        }

        fun choose(value: Boolean) {
            val saved = runCatching {
                val service = App.serviceRef ?: return@runCatching false
                Prefs.remote(service).edit().putBoolean(Prefs.KEY_BATTERY_POWER_DOUBLE, value).commit()
            }.getOrDefault(false)
            if (saved) doublePower = value
            else Toast.makeText(activity, R.string.battery_power_save_failed, Toast.LENGTH_SHORT).show()
            choices.check(if (doublePower) double.id else single.id)
            renderPower()
        }

        single.setOnClickListener { choose(false) }
        double.setOnClickListener { choose(true) }
        val framework = object : App.ServiceStateListener {
            override fun onServiceStateChanged(service: XposedService?) {
                handler.post { if (dialog.isShowing) syncPreference(service) }
            }
        }
        val tick = object : Runnable {
            override fun run() {
                if (!dialog.isShowing) return
                handler.postDelayed(this, 1_000L)
                if (sampling || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
                sampling = true
                worker.execute {
                    val sample = runCatching {
                        var reading = sensor.readPlatform()
                        if (reading.needsFallback) {
                            pipe.read(context)?.let { reading = reading.fillMissing(sensor.parse(it).battery) }
                        }
                        if (reading.needsFallback) {
                            val root = RootHardwareSampler.get(context)?.getString(RootHardwareSampler.DATA)
                            root?.let { reading = reading.fillMissing(sensor.parse(it).battery) }
                        }
                        reading.power
                    }.getOrNull()
                    handler.post {
                        sampling = false
                        if (dialog.isShowing) {
                            power = sample
                            renderPower()
                        }
                    }
                }
            }
        }
        val lifecycle = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) = dialog.dismiss()
        }
        dialog.setOnDismissListener {
            activity.lifecycle.removeObserver(lifecycle)
            App.removeServiceStateListener(framework)
            handler.removeCallbacks(tick)
            worker.execute(pipe::close)
            worker.shutdown()
        }
        dialog.show()
        activity.lifecycle.addObserver(lifecycle)
        syncPreference(App.serviceRef)
        App.addServiceStateListener(framework, true)
        handler.post(tick)
    }
}
