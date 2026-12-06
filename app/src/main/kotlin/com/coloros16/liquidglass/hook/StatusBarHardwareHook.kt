package com.coloros16.liquidglass.hook

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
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
        private val handler = Handler(Looper.getMainLooper())
        private val worker = RuntimeWorkPolicy.executor("DreamGlass-status-hardware")
        private val pipe = HardwareSensorPipe(root = false)
        private val context = root.context
        private val view = HardwareLoadView(context) { guarded(::refreshSchedule) }
        private val tick = Runnable { guarded(::sample) }
        private var moduleContext: Context? = null
        private var previousCpu: HardwareReadings.CpuTicks? = null
        private var previousPercent: Int? = null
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
            previousCpu = null
            previousPercent = null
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
                    val reading = runCatching { read() }.getOrDefault(HardwareReadings.empty)
                    handler.post {
                        sampling = false
                        if (closed || token != generation) return@post
                        val cpu = reading.cpu
                        if (cpu != previousCpu || cpu == null) {
                            previousPercent = HardwareReadings.cpuPercent(previousCpu, cpu)
                            previousCpu = cpu
                        }
                        guarded { view.show(HardwareLoadView.Sample(previousPercent, reading.gpuPercent,
                            reading.cpuClock, reading.gpuClock)) }
                    }
                }
            } catch (error: RuntimeException) {
                sampling = false
                throw error
            }
        }

        private fun read(): HardwareReadings.Reading {
            val module = moduleContext ?: runCatching {
                context.createPackageContext("com.dreamglass.cos17", 0)
            }.getOrNull()?.also { moduleContext = it }
            val local = module?.let(pipe::read)?.let(HardwareReadings::parse) ?: HardwareReadings.empty
            if (local.complete) return local
            val fallback = runCatching {
                context.contentResolver.call(RuntimeStore.URI, RootHardwareSampler.CALL, null, null)
                    ?.getString(RootHardwareSampler.DATA)
            }.getOrNull() ?: return local
            return local.fillMissing(HardwareReadings.parse(fallback))
        }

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
