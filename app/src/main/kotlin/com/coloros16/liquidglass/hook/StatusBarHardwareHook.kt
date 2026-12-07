package com.coloros16.liquidglass.hook

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import com.coloros16.liquidglass.config.Prefs
import com.coloros16.liquidglass.diagnostics.RuntimeStore
import com.coloros16.liquidglass.log.Lg
import com.coloros16.liquidglass.root.RootHardwareSampler
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Proxy
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** A sibling of the native icon container. StatusIconContainer owns and casts its own children. */
internal object StatusBarHardwareHook {
    private const val TAG = "DreamGlass-hardware"
    private const val VIEW = "com.android.systemui.statusbar.phone.PhoneStatusBarView"
    private const val DISPATCHER = "com.android.systemui.plugins.DarkIconDispatcher"
    private const val GAUGE_TAG = "com.dreamglass.cos17.hardware_status_bar"
    private var current: Binding? = null
    private val dispatchers = WeakHashMap<View, Any>()

    fun install(api: XposedInterface, loader: ClassLoader) {
        val rootType = Class.forName(VIEW, false, loader)
        val attach = rootType.getDeclaredMethod("onAttachedToWindow")
        val prefs = Prefs.read(api)
        api.hook(attach).intercept { chain ->
            val result = chain.proceed()
            val root = chain.thisObject as? View
            if (root != null) root.post { guarded { mount(root, prefs) } }
            result
        }

        val controller = runCatching { Class.forName("${VIEW}Controller", false, loader) }.getOrNull() ?: return
        for (constructor in controller.declaredConstructors) {
            val arguments = constructor.parameterTypes
            val rootIndex = arguments.indexOfFirst { rootType == it }
            val tintIndex = arguments.indexOfFirst { it.name == DISPATCHER }
            if (rootIndex < 0 || tintIndex < 0) continue
            api.hook(constructor).intercept { chain ->
                val result = chain.proceed()
                val root = chain.args[rootIndex] as? View
                val tint = chain.args[tintIndex]
                if (root != null && tint != null) root.post { guarded {
                    dispatchers[root] = tint
                    mount(root, prefs)
                } }
                result
            }
        }
    }

    fun shutdown() {
        Handler(Looper.getMainLooper()).post {
            guarded { current?.close() }
            current = null
            dispatchers.clear()
        }
    }

    private fun mount(root: View, prefs: SharedPreferences) {
        if (!root.isAttachedToWindow || root.display?.displayId != Display.DEFAULT_DISPLAY) return
        current?.takeIf { it.root === root }?.let {
            it.bindTint(dispatchers[root])
            return
        }
        val id = root.resources.getIdentifier("statusIcons", "id", root.context.packageName)
        if (id == 0) return
        val icons = root.findViewById<View>(id) ?: return
        val parent = icons.parent as? LinearLayout ?: return
        current?.close()
        parent.findViewWithTag<View>(GAUGE_TAG)?.let(parent::removeView)
        val binding = Binding(root, icons, parent, prefs)
        try {
            binding.open()
            current = binding
        } catch (error: Throwable) {
            binding.close()
            throw error
        }
        binding.bindTint(dispatchers[root])
    }

    private fun guarded(action: () -> Unit) {
        RuntimeWorkPolicy.guarded({ Lg.w(TAG, "Status bar gauge unavailable", it) }, action)
    }

    private class Binding(val root: View, private val icons: View, private val parent: LinearLayout,
                          private val prefs: SharedPreferences) : View.OnAttachStateChangeListener {
        private data class Capture(val reading: HardwareReadings.Reading, val time: Long)

        private val handler = Handler(Looper.getMainLooper())
        private val worker = RuntimeWorkPolicy.executor("DreamGlass-status-hardware")
        private val pipe = HardwareSensorPipe(root = false)
        private val context = root.context
        private val batterySensor = BatterySensor(context)
        private val view = HardwareLoadView(context) { guarded(::refreshSchedule) }
        private val tick = Runnable { guarded(::sample) }
        private var moduleContext: Context? = null
        private val recentCpu = HardwareReadings.RecentValue<HardwareReadings.CpuTicks>()
        private val recentCpuPercent = HardwareReadings.RecentValue<Int>()
        private val recentCpuClock = HardwareReadings.RecentValue<HardwareReadings.Clock>()
        private val recentGpuPercent = HardwareReadings.RecentValue<Int>()
        private val recentGpuClock = HardwareReadings.RecentValue<HardwareReadings.Clock>()
        private val recentBatteryPower = HardwareReadings.RecentValue<HardwareReadings.BatteryPower>()
        private val recentBatteryPercent = HardwareReadings.RecentValue<Int>()
        private var tintDispatcher: Any? = null
        private var tintReceiver: Any? = null
        private var tintType: Class<*>? = null
        private var screenOn = context.getSystemService(PowerManager::class.java)?.isInteractive == true
        private var receiverRegistered = false
        private var preferencesRegistered = false
        private var active = false
        private var sampling = false
        private var closed = false
        private var generation = 0L
        private val visibility = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> guarded(::refreshSchedule) }
        private val preference = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == Prefs.KEY_STATUS_BAR_HARDWARE || key == Prefs.KEY_MASTER) {
                handler.post { guarded(::refreshSchedule) }
            }
        }
        private val screen = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                screenOn = intent.action == Intent.ACTION_SCREEN_ON
                guarded(::refreshSchedule)
            }
        }

        fun open() {
            val density = context.resources.displayMetrics.density
            view.tag = GAUGE_TAG
            view.visibility = View.GONE
            val params = LinearLayout.LayoutParams((21 * density).roundToInt(), (19 * density).roundToInt())
            params.gravity = Gravity.CENTER_VERTICAL
            params.marginEnd = (3 * density).roundToInt()
            parent.addView(view, parent.indexOfChild(icons), params)
            root.addOnAttachStateChangeListener(this)
            icons.addOnLayoutChangeListener(visibility)
            prefs.registerOnSharedPreferenceChangeListener(preference)
            preferencesRegistered = true
            context.registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_ON).apply {
                addAction(Intent.ACTION_SCREEN_OFF)
            }, Context.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
            refreshSchedule()
        }

        fun bindTint(dispatcher: Any?) {
            if (closed || dispatcher == null || tintDispatcher === dispatcher) return
            unbindTint()
            val loader = dispatcher.javaClass.classLoader
            val type = Class.forName("$DISPATCHER\$DarkReceiver", false, loader)
            val tint = Class.forName(DISPATCHER, false, loader)
                .getMethod("getTint", Collection::class.java, View::class.java, Int::class.javaPrimitiveType)
            val receiver = Proxy.newProxyInstance(loader, arrayOf(type)) { proxy, method, args ->
                when (method.name) {
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.getOrNull(0)
                    "toString" -> GAUGE_TAG
                    "onDarkChanged", "onDarkChangedWithContrast" -> {
                        val colors = args.orEmpty()
                        val regions = colors.getOrNull(0)
                        val index = if (method.name == "onDarkChanged") 2 else 1
                        val color = colors.getOrNull(index) as? Int
                        if (regions != null && color != null) {
                            guarded { view.tint(tint.invoke(null, regions, view, color) as Int) }
                        }
                        null
                    }
                    else -> null
                }
            }
            dispatcher.javaClass.getMethod("addDarkReceiver", type).invoke(dispatcher, receiver)
            tintDispatcher = dispatcher
            tintReceiver = receiver
            tintType = type
        }

        private fun unbindTint() {
            val dispatcher = tintDispatcher ?: return
            guarded { dispatcher.javaClass.getMethod("removeDarkReceiver", tintType).invoke(dispatcher, tintReceiver) }
            tintDispatcher = null
            tintReceiver = null
            tintType = null
        }

        private fun refreshSchedule() {
            if (closed) return
            val enabled = prefs.getBoolean(Prefs.KEY_MASTER, false) &&
                prefs.getBoolean(Prefs.KEY_STATUS_BAR_HARDWARE, Prefs.DEFAULT_STATUS_BAR_HARDWARE)
            val visibility = if (enabled && icons.visibility == View.VISIBLE) View.VISIBLE else View.GONE
            if (view.visibility != visibility) view.visibility = visibility
            val next = screenOn && root.isAttachedToWindow && view.isShown &&
                view.windowVisibility == View.VISIBLE
            if (next == active) return
            active = next
            generation++
            recentCpu.clear()
            recentCpuPercent.clear()
            recentCpuClock.clear()
            recentGpuPercent.clear()
            recentGpuClock.clear()
            recentBatteryPower.clear()
            recentBatteryPercent.clear()
            view.show(HardwareLoadView.Sample(null, null, null, null, null, null))
            handler.removeCallbacks(tick)
            if (active) handler.post(tick)
        }

        private fun sample() {
            if (closed || !active) return
            handler.postDelayed(tick, 1000L)
            if (sampling) return
            sampling = true
            val token = generation
            try {
                worker.execute {
                    val local = runCatching { readLocal() }.getOrNull()
                    val noBattery = HardwareReadings.empty.battery
                    val battery = (runCatching(batterySensor::readPlatform).getOrNull() ?: noBattery)
                        .fillMissing(local?.reading?.battery ?: noBattery)
                    val batterySampledAt = SystemClock.elapsedRealtime()
                    val fallback = if (local?.reading?.complete == true && !battery.needsFallback) null else readRoot()
                    handler.post {
                        sampling = false
                        if (closed || token != generation) return@post
                        guarded { show(local, fallback, battery, batterySampledAt) }
                    }
                }
            } catch (error: RuntimeException) {
                sampling = false
                throw error
            }
        }

        private fun show(local: Capture?, root: Capture?, battery: HardwareReadings.BatteryReading, batteryAt: Long) {
            val now = SystemClock.elapsedRealtime()
            val reading = local?.reading ?: HardwareReadings.empty
            val combined = reading.fillMissing(root?.reading ?: HardwareReadings.empty)
            val localAt = local?.time ?: -1L
            val rootAt = root?.time ?: -1L
            val cpuAt = if (reading.cpu != null) localAt else rootAt
            val previousCpu = recentCpu.get(cpuAt)
            recentCpuPercent.record(HardwareReadings.cpuPercent(previousCpu, combined.cpu), cpuAt)
            if (combined.cpu != previousCpu) recentCpu.record(combined.cpu, cpuAt)

            recentGpuPercent.record(combined.gpuPercent, if (reading.gpuPercent != null) localAt else rootAt)
            recentCpuClock.record(combined.cpuClock, if (reading.cpuClock != null) localAt else rootAt)
            recentGpuClock.record(combined.gpuClock, if (reading.gpuClock != null) localAt else rootAt)
            val mergedBattery = battery.fillMissing(root?.reading?.battery ?: HardwareReadings.empty.battery)
            recentBatteryPower.record(mergedBattery.power, if (mergedBattery.power == battery.power) batteryAt else rootAt)
            recentBatteryPercent.record(mergedBattery.percent, if (battery.percent != null) batteryAt else rootAt)
            val power = recentBatteryPower.get(now)?.calibrated(prefs.getBoolean(Prefs.KEY_BATTERY_POWER_DOUBLE, false))
            view.show(HardwareLoadView.Sample(recentCpuPercent.get(now), recentGpuPercent.get(now),
                recentCpuClock.get(now), recentGpuClock.get(now), power, recentBatteryPercent.get(now)))
        }

        private fun readLocal(): Capture? {
            val module = moduleContext ?: runCatching {
                context.createPackageContext("com.dreamglass.cos17", 0)
            }.getOrNull()?.also { moduleContext = it } ?: return null
            val raw = pipe.read(module) ?: return null
            return Capture(batterySensor.parse(raw), SystemClock.elapsedRealtime())
        }

        private fun readRoot(): Capture? = runCatching {
            val bundle = context.contentResolver.call(RuntimeStore.URI, RootHardwareSampler.CALL, null, null)
                ?: return null
            val raw = bundle.getString(RootHardwareSampler.DATA) ?: return null
            Capture(batterySensor.parse(raw), bundle.getLong(RootHardwareSampler.SAMPLED_AT, -1L))
        }.getOrNull()

        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) {
            guarded(::close)
            if (current === this) current = null
        }

        fun close() {
            if (closed) return
            closed = true
            handler.removeCallbacks(tick)
            if (receiverRegistered) guarded { context.unregisterReceiver(screen) }
            if (preferencesRegistered) guarded { prefs.unregisterOnSharedPreferenceChangeListener(preference) }
            unbindTint()
            root.removeOnAttachStateChangeListener(this)
            icons.removeOnLayoutChangeListener(visibility)
            parent.removeView(view)
            guarded { worker.execute(pipe::close) }
            worker.shutdown()
        }
    }
}
