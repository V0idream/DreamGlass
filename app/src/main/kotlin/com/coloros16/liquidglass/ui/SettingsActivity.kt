package com.coloros16.liquidglass.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.coloros16.liquidglass.App
import com.coloros16.liquidglass.R
import com.coloros16.liquidglass.hook.QsSurfacePolicy
import com.coloros16.liquidglass.hook.ButtonBackdropBlur
import com.coloros16.liquidglass.hook.ButtonBackdropWorker
import com.coloros16.liquidglass.config.Prefs
import com.coloros16.liquidglass.diagnostics.ComponentApkCatalog
import com.coloros16.liquidglass.glass.IosGlassPreset
import com.coloros16.liquidglass.hook.ParticleDissolveHook
import com.coloros16.liquidglass.hook.RecentsParticleHook
import com.coloros16.liquidglass.hook.KeyguardGlassHook
import com.coloros16.liquidglass.glass.GlassRegistry
import com.coloros16.liquidglass.liquidglass.LiquidGlassShader
import com.coloros16.liquidglass.log.Lg
import com.coloros16.liquidglass.log.LogCapture
import com.coloros16.liquidglass.root.RootGpuBoost

import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import io.github.libxposed.service.XposedService
import org.json.JSONObject
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * DreamGlass 分组参数界面，沿用既有配置绑定。
 *
 * 二级菜单结构：
 * - 一级 = 大类（总开关 / 液态玻璃材质 / 背景与抓屏 / 文字与可读性 / 遮罩 / 流体云 /
 *   锁屏 / 粒子 / 空间效果 / 日志与诊断），由主界面分类进入。
 * - 二级 = 各类内具体配置（开关 / 滑杆 / 下拉），点进大类后切换子视图。
 *   全部配置清单与接线状态见 doc/spec/34-配置开关清单.md。
 *
 * 配置读写模型（2026-08-11 修正）：
 * 本 Activity 运行在模块 APK 进程，必须把配置写入【框架侧存储】——
 * 经 [App.serviceRef]（XposedService）→ [Prefs.remote] → edit().apply()，
 * 底层写 LibXposed 框架存储（LSPosed 等框架的内部数据库）；
 * hook 端（SystemUI / Launcher / 锁屏时钟进程）经 XposedInterface.getRemotePreferences 读同一份。
 * 注意：框架 binder 注入晚于 onCreate（真机实测异步），写入/回显需等待 [App.addServiceStateListener] 就绪，
 * 不可直接降级本地 XML（hook 端读不到 XML）。
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var xmlPrefs: SharedPreferences
    private lateinit var contentFrame: FrameLayout
    private val frameworkListener = object : App.ServiceStateListener {
        override fun onServiceStateChanged(service: XposedService?) {
            runOnUiThread {
                if (!isDestroyed) {
                    if (service != null) bindCurrentPage() else showServiceLostNotice()
                }
            }
        }
    }

    /** 当前所在二级大类（null = 正在一级列表页）。 */
    private var currentCategory: String? = null

    /** [2026-09-17 升级提示] 本次启动是否已触发过检查（防重复起线程）。 */
    private var updateCheckStarted = false

    /** 二级大类定义。 */
    private data class Category(val id: String, val titleRes: Int, val descRes: Int, val layoutRes: Int)

    private val categories = listOf(
        Category("master", R.string.cat_master, R.string.cat_master_desc, R.layout.view_cat_master),
        Category("material", R.string.cat_material, R.string.cat_material_desc, R.layout.view_cat_material),
        Category("corner", R.string.cat_corner, R.string.cat_corner_desc, R.layout.view_cat_corner_radius),
        Category("background", R.string.cat_background, R.string.cat_background_desc, R.layout.view_cat_background),
        Category("text", R.string.cat_text, R.string.cat_text_desc, R.layout.view_cat_text),
        Category("mask", R.string.cat_mask, R.string.cat_mask_desc, R.layout.view_cat_mask),
        Category("seedling", R.string.cat_seedling, R.string.cat_seedling_desc, R.layout.view_cat_seedling),
        Category("particles", R.string.cat_particles, R.string.cat_particles_desc, R.layout.view_cat_particles),
        Category("keyguard", R.string.cat_keyguard, R.string.cat_keyguard_desc, R.layout.view_cat_keyguard),
        // [spec/65] iOS 动态倾斜/透视（实验性，默认关）
        Category("tilt", R.string.cat_tilt, R.string.cat_tilt_desc, R.layout.view_cat_tilt),
        Category("desktop", R.string.cat_desktop, R.string.cat_desktop_desc, R.layout.view_cat_desktop),
        Category("icons", R.string.cat_icon_glass, R.string.cat_icon_glass_desc, R.layout.view_cat_icon_glass),
        // 其他组件：相册、智能侧边栏、负一屏与通知菜单
        Category("components", R.string.cat_components, R.string.cat_components_desc, R.layout.view_cat_components),
        // [2026-09-17] 追踪器分类页已删除（追踪器整体移除，无存活控件）
        Category("log", R.string.cat_log, R.string.cat_log_desc, R.layout.view_cat_log),
        Category("config", R.string.cat_config, R.string.cat_config_desc, R.layout.view_cat_config),
        Category("about", R.string.cat_about, R.string.cat_about_desc, R.layout.view_cat_about),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.navigationIcon?.setTint(DreamUi.ink)
        // [spec/88] 导航图标 / 扩大热区（backHitOverlay）/ 手势与系统返回，三处共用同一套返回逻辑
        toolbar.setNavigationOnClickListener { navigateUp() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                navigateUp()
            }
        })

        xmlPrefs = Prefs.read(this)
        contentFrame = findViewById(R.id.settings_content)

        // [spec/88] 状态栏/挖孔避让 + 返回热区几何诊断（根因与实测数据见 doc/spec/88）
        setupWindowInsets(toolbar)

        // TEMP-VERIFY: 配置链路真机验证用（验证后移除）——带 auto_enable=true 启动时自动写总开关

        // 框架就绪后刷新回显（framework 侧为权威值；仅重新绑定当前大类控件）；
        // [2026-10-10] 服务死亡（null 回调）→ 提示用户自愈方式（binder 只在进程启动注入一次，无重连）。
        App.addServiceStateListener(frameworkListener, false)

        val entryCategory = savedInstanceState?.getString("dream_category") ?: intent?.getStringExtra("category")
        if(entryCategory in MembershipState.categories && !MembershipState.confirmed(this)) {
            startActivity(Intent(this,MembershipActivity::class.java).putExtra("destination",entryCategory))
            finish();return
        }
        if (entryCategory != null && categories.any { it.id == entryCategory }) {
            openCategory(entryCategory)
        } else {
            finish()
        }

        // [2026-09-17 升级提示] 应用启动即后台查一次最新版本，有新版本弹提示（不阻塞界面）
        // DreamGlass has its own release identity; do not offer upstream APK updates.
    }

    // ------------------------------------------------------------ [2026-09-17] 启动升级提示 ------------------------------------------------------------

    override fun onDestroy() {
        App.removeServiceStateListener(frameworkListener)
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("dream_category", currentCategory)
        super.onSaveInstanceState(outState)
    }

    private lateinit var toolbarTopSpacer: View
    private var insetTop = -1
    private var insetBottom = 0
    private var insetLeft = 0
    private var insetRight = 0
    private var appliedSpacerHeight = 0
    private var spacerAdjustCount = 0
    private var lastInsetLog = ""

    private fun setupWindowInsets(toolbar: View) {
        toolbarTopSpacer = findViewById(R.id.toolbarTopSpacer)
        val types = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content)) { _, insets ->
            val sys = insets.getInsets(types)
            insetTop = sys.top
            insetBottom = sys.bottom
            insetLeft = sys.left
            insetRight = sys.right
            applyToolbarInset(toolbar)
            applyContentInset()
            insets
        }
        // 首帧 insets 分发与 toolbar 落位先后不定，布局稳定后再量一次兜底
        toolbar.post {
            applyToolbarInset(toolbar)
            applyContentInset()
        }
    }

    /**
     * [spec/88] 按屏幕坐标算出 toolbar 需要的顶部占位高度并应用。
     *
     * 由 inset 监听与 toolbar 的 OnLayoutChangeListener 双路触发：改了 spacer 会在下一帧布局后再量一次，
     * [baseTop] 不变 → 算出的值必然相同 → 第二轮即停。
     */
    private fun applyToolbarInset(toolbar: View) {
        if (!toolbar.isAttachedToWindow || !::toolbarTopSpacer.isInitialized) return
        val loc = IntArray(2)
        toolbar.getLocationOnScreen(loc)
        // 无补偿基准 top = 当前屏幕 top − 已加的 spacer（spacer 只往下推 toolbar，故可精确反推）
        val baseTop = loc[1] - appliedSpacerHeight
        val need = if (insetTop < 0) 0 else (insetTop - baseTop).coerceAtLeast(0)
        if (need != appliedSpacerHeight) {
            spacerAdjustCount++
            if (spacerAdjustCount > MAX_SPACER_ADJUST) {
                Lg.e(TAG, "toolbar inset settle failed, keep spacer=$appliedSpacerHeight (baseTop=$baseTop insetTop=$insetTop)")
                return
            }
            appliedSpacerHeight = need
            toolbarTopSpacer.layoutParams = toolbarTopSpacer.layoutParams.apply { height = need }
            Lg.i(TAG, "toolbar inset adjust #$spacerAdjustCount: baseTop=$baseTop insetTop=$insetTop -> spacer=$need")
        }
        logInset(baseTop, need)
    }

    /** [spec/88] 内容区避开导航栏/手势条（左右一并处理）。用「到窗口边的既有空隙」做差，旧式已让位的形态补 0。 */
    private fun applyContentInset() {
        if (!::contentFrame.isInitialized) return
        val decor = window?.decorView ?: return
        val content = contentFrame
        if (!content.isAttachedToWindow) return
        val d = IntArray(2)
        decor.getLocationOnScreen(d)
        val c = IntArray(2)
        content.getLocationOnScreen(c)
        val gapLeft = c[0] - d[0]
        val gapRight = (d[0] + decor.width) - (c[0] + content.width)
        val gapBottom = (d[1] + decor.height) - (c[1] + content.height)
        val padL = (insetLeft - gapLeft).coerceAtLeast(0)
        val padR = (insetRight - gapRight).coerceAtLeast(0)
        val padB = (insetBottom - gapBottom).coerceAtLeast(0)
        if (padL != content.paddingLeft || padR != content.paddingRight || padB != content.paddingBottom) {
            content.setPadding(padL, 0, padR, padB)
            Lg.i(
                TAG,
                "content inset: inset=${insetLeft},${insetTop},${insetRight},${insetBottom} " +
                    "gap(L/R/B)=$gapLeft/$gapRight/$gapBottom -> pad(L/R/B)=$padL/$padR/$padB"
            )
        }
    }

    /** [spec/88] inset 诊断日志（只在数值变化时打印；真机根因判定依据，见 doc/spec/88）。 */
    private fun logInset(baseTop: Int, need: Int) {
        val msg = "toolbar inset: insetTop=$insetTop baseTop=$baseTop spacer=$need applied=$appliedSpacerHeight"
        if (msg != lastInsetLog) {
            lastInsetLog = msg
            Lg.i(TAG, msg)
        }
    }

    // ------------------------------------------------------------ 一级 / 二级导航 ------------------------------------------------------------

    /** 一级列表页：展示全部大类。 */
    private fun showCategories() {
        currentCategory = null
        supportActionBar?.title = getString(R.string.app_name)
        val listView = layoutInflater.inflate(R.layout.view_categories, contentFrame, false)
        contentFrame.removeAllViews()
        contentFrame.addView(listView)
        val list = listView.findViewById<LinearLayout>(R.id.categoryList)
        list.removeAllViews()
        for (cat in categories) {
            val row = layoutInflater.inflate(R.layout.item_category, list, false)
            row.findViewById<TextView>(R.id.catTitle).text = getString(cat.titleRes)
            row.findViewById<TextView>(R.id.catDesc).text = getString(cat.descRes)
            row.setOnClickListener { openCategory(cat.id) }
            list.addView(row)
        }
    }

    private fun presentParameters(view: View, title: String, detail: String) {
        supportActionBar?.title = title
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(DreamUi.canvas) }
        // The toolbar already names this page. Keep only a compact hint above the controls.
        wrap.addView(DreamUi.label(this, detail, 11f, DreamUi.muted).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(DreamUi.dp(context, 16), DreamUi.dp(context, 2), DreamUi.dp(context, 16), DreamUi.dp(context, 3))
        })
        wrap.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        contentFrame.removeAllViews(); contentFrame.addView(wrap)
    }

    /** 二级设置页：切换到大类子视图并绑定控件。 */
    private fun openCategory(catId: String) {
        val cat = categories.firstOrNull { it.id == catId } ?: return
        currentCategory = catId
        supportActionBar?.title = getString(cat.titleRes)
        val view = layoutInflater.inflate(cat.layoutRes, contentFrame, false)
        presentParameters(view, getString(cat.titleRes), getString(cat.descRes))
        bindCategory(catId)
    }

    /** 子页面返回 DreamGlass 主界面；不进入旧版分类列表。 */
    private fun navigateUp() { finish() }

    /** 框架连接恢复后，重新绑定当前分类。 */
    private fun bindCurrentPage() {
        if (contentFrame.childCount == 0) return
        currentCategory?.let { bindCategory(it) }
    }

    /** 绑定当前大类控件（首次进入 + 框架就绪后权威值刷新共用）。 */
    private fun bindCategory(catId: String) {
        val view = contentFrame.getChildAt(0) ?: return
        when (catId) {
            "master" -> bindMaster(view)
            "material" -> bindMaterial(view)
            "corner" -> bindCornerRadius(view)
            "background" -> bindBackground(view)
            "text" -> bindText(view)
            "mask" -> bindMask(view)
            "seedling" -> bindSeedling(view)
            "keyguard" -> bindKeyguard(view)
            "particles" -> bindParticles(view)
            "tilt" -> bindTilt(view)
            "desktop" -> bindDesktop(view)
            "icons" -> bindIconGlass(view)
            "components" -> bindComponents(view)
            "log" -> bindLog(view)
            "config" -> bindConfig(view)
            "about" -> bindAbout(view)
        }
    }

    // ------------------------------------------------------------ 各二级大类绑定 ------------------------------------------------------------

    /** 总开关。 */
    private fun bindMaster(view: View) {
        val switch = view.findViewById<Switch>(R.id.switchMaster)
        val switchListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writeMasterEnabled(checked)
        }
        switch.setOnCheckedChangeListener(switchListener)
        refreshMasterSwitch(switch, switchListener)
        // 玻璃渲染总开关（关=回退系统模糊，倾斜/飞入不受影响；hook 端 500ms TTL 直读）
        val switchGlass = view.findViewById<Switch>(R.id.switchGlass)
        val glassListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writePrefBoolean(Prefs.KEY_GLASS_ENABLE, checked)
        }
        switchGlass.setOnCheckedChangeListener(glassListener)
        refreshBooleanSwitch(switchGlass, glassListener, Prefs.KEY_GLASS_ENABLE, Prefs.DEFAULT_GLASS_ENABLE)
        bindGlassSwitch(view, R.id.switchShadeLockWallpaper,
            Prefs.KEY_SHADE_LOCK_WALLPAPER, Prefs.DEFAULT_SHADE_LOCK_WALLPAPER)
        bindGlassSwitch(view, R.id.switchStatusBarHardware,
            Prefs.KEY_STATUS_BAR_HARDWARE, Prefs.DEFAULT_STATUS_BAR_HARDWARE)
        view.findViewById<View>(R.id.batteryPowerCalibration).setOnClickListener { BatteryPowerDialog.show(this) }
    }

    /** 液态玻璃材质：内部轻模糊 / 鲜艳度 / 高光衰减 / 折射环带高度 / 折射强度。 */
    private fun bindMaterial(view: View) {
        // [spec/89] 顶部实时效果预览：滑杆拖动中即时刷新（落盘仍走 onStopTrackingTouch，配置写入时机不变）。
        // 视差 X/Y 不喂预览 —— 它会把采样区整体移出预览框，画面会变成空白玻璃（见 doc/spec/89）。
        val preview: LiquidGlassPreviewView? = view.findViewById(R.id.materialPreview)
        val opticsSwitch=view.findViewById<Switch>(R.id.switchCompactOptics)
        val opticsListener=CompoundButton.OnCheckedChangeListener { _,checked ->
            writePrefBoolean(Prefs.KEY_COMPACT_OPTICS,checked)
            preview?.let { it.compactOptics=checked;it.refresh() }
        }
        refreshBooleanSwitch(opticsSwitch,opticsListener,Prefs.KEY_COMPACT_OPTICS,Prefs.DEFAULT_COMPACT_OPTICS)
        preview?.compactOptics=opticsSwitch.isChecked

        val graySwitch=view.findViewById<Switch>(R.id.switchGrayBase)
        var shade=Prefs.DEFAULT_GRAY_BASE_SHADE
        fun updateGrayPreview() { preview?.let { it.grayBaseLuma=if(graySwitch.isChecked)0.9f-0.8f*shade else -1f;it.refresh() } }
        val grayListener=CompoundButton.OnCheckedChangeListener { _,checked ->
            writePrefBoolean(Prefs.KEY_GRAY_BASE,checked);updateGrayPreview()
        }
        refreshBooleanSwitch(graySwitch,grayListener,Prefs.KEY_GRAY_BASE,false)
        bindFloatSeekBar(seek=view.findViewById(R.id.seekGrayBaseShade),valueText=view.findViewById(R.id.grayBaseShadeValue),
            key=Prefs.KEY_GRAY_BASE_SHADE,default=Prefs.DEFAULT_GRAY_BASE_SHADE,
            fromProgress={it/100f},toProgress={(it*100).roundToInt().coerceIn(0,100)},format={"${(it*100).roundToInt()}%"},
            onChanged={shade=it;updateGrayPreview()})
        updateGrayPreview()

        // 顶栏预设：选中预设后下方滑杆改读/改写该预设的参数键，未设的键回落全局值
        val glassPresets = readGlassPresets()
        val presetId = normalizeSelectedPresetId(glassPresets)
        val presetParams: Map<String, Float>? = if (presetId == IosGlassPreset.ID) IosGlassPreset.values
            else if (presetId != null) IosGlassPreset.resolve(
                frameworkPrefs()?.getString(Prefs.KEY_BUILTIN_MATERIAL_PRESET, null), true,
                glassPresets.find { it.id == presetId }?.params)
            else null
        bindGlassPresetBar(view, glassPresets, presetId)

        // [doc/spec/101] 统一界面圆角：开关 + 半径滑杆（8~200px，默认 48）。
        // 开关关时滑杆整组隐藏（label/seek/value/desc 全 GONE）；预览不喂 —— 预览框是单个固定形状，
        // 统一圆角的语义是「跨元素对齐」，在单元素预览上没有可比对象（同 spec/89 视差不喂预览的理由）。
        val switchUnifiedCorner = view.findViewById<Switch>(R.id.switchUnifiedCorner)
        val unifiedPxLabel = view.findViewById<View>(R.id.unifiedCornerPxLabel)
        val unifiedPxSeek = view.findViewById<SeekBar>(R.id.seekUnifiedCornerPx)
        val unifiedPxValue = view.findViewById<TextView>(R.id.unifiedCornerPxValue)
        val unifiedPxDesc = view.findViewById<View>(R.id.unifiedCornerPxDesc)
        fun applyUnifiedCornerGroup(enabled: Boolean) {
            val vis = if (enabled) View.VISIBLE else View.GONE
            unifiedPxLabel.visibility = vis
            unifiedPxSeek.visibility = vis
            unifiedPxValue.visibility = vis
            unifiedPxDesc.visibility = vis
        }
        bindFloatSeekBar(
            seek = unifiedPxSeek, valueText = unifiedPxValue,
            key = Prefs.KEY_UNIFIED_CORNER_PX, default = Prefs.DEFAULT_UNIFIED_CORNER_PX,
            fromProgress = { p -> Prefs.UNIFIED_CORNER_PX_MIN + p },
            toProgress = { v -> (v - Prefs.UNIFIED_CORNER_PX_MIN).roundToInt().coerceIn(0, 192) },
            format = { v -> getString(R.string.settings_unified_corner_px_value, v.roundToInt()) },
        )
        val unifiedCornerListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writePrefBoolean(Prefs.KEY_UNIFIED_CORNER_ENABLE, checked)
            applyUnifiedCornerGroup(checked)
        }
        switchUnifiedCorner.setOnCheckedChangeListener(unifiedCornerListener)
        refreshBooleanSwitch(
            switchUnifiedCorner, unifiedCornerListener,
            Prefs.KEY_UNIFIED_CORNER_ENABLE, Prefs.DEFAULT_UNIFIED_CORNER_ENABLE,
        )
        // 先绑滑杆再刷开关：刷开关不触发监听器 → 这里手动按当前值应用一次显隐
        applyUnifiedCornerGroup(switchUnifiedCorner.isChecked)

        // [2026-09-16 恢复配置化] 模糊半径：0~32 px（默认 8）。原被硬编码 0（清晰透镜），
        // 用户反馈「横幅太透」。>0 时 shader 走 5×5 内部轻模糊（25 次采样，仅作用内部不糊折射环带）。
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekBlurRadius), valueText = view.findViewById(R.id.blurRadiusValue),
            key = Prefs.KEY_BLUR_RADIUS, default = Prefs.DEFAULT_BLUR_RADIUS,
            fromProgress = { p -> p.toFloat() },
            toProgress = { v -> v.roundToInt().coerceIn(0, Prefs.BLUR_RADIUS_UI_MAX) },
            format = { v -> getString(R.string.settings_blur_radius_value, v.roundToInt()) },
            onChanged = { v -> preview?.let { it.blurRadius = v; it.refresh() } },
            presetParams = presetParams, presetId = presetId,
        )
        // vibrancy：1.0~3.0（progress 0~100 → 1.0+2.0×p/100，默认 1.54）
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekVibrancy), valueText = view.findViewById(R.id.vibrancyValue),
            key = Prefs.KEY_VIBRANCY, default = Prefs.DEFAULT_VIBRANCY,
            fromProgress = { p -> 1.0f + p / 50f },
            toProgress = { v -> ((v - 1.0f) * 50f).roundToInt().coerceIn(0, 100) },
            format = { v -> getString(R.string.settings_vibrancy_value, v) },
            onChanged = { v -> preview?.let { it.vibrancy = v; it.refresh() } },
            presetParams = presetParams, presetId = presetId,
        )
        // highlightFalloff：1~4（默认 2，越大越聚光）
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekHighlightFalloff), valueText = view.findViewById(R.id.highlightFalloffValue),
            key = Prefs.KEY_HIGHLIGHT_FALLOFF, default = Prefs.DEFAULT_HIGHLIGHT_FALLOFF,
            presetParams = presetParams, presetId = presetId,
            fromProgress = { p -> 1f + p },
            toProgress = { v -> (v - 1f).roundToInt().coerceIn(0, 3) },
            format = { v -> getString(R.string.settings_highlight_falloff_value, v.roundToInt()) },
            onChanged = { v -> preview?.let { it.highlightFalloff = v; it.refresh() } },
        )
        // [doc/spec/95 2026-10-10] 折射区域（相对·短边比例）：0.10~1.00，默认 0.50 = 改动前「短边一半」。
        // progress 0~90 → 0.10~1.00，步进 0.01；落盘仍走 onStopTrackingTouch，渲染端 500ms TTL 重读。
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekRefractionHeightRatio), valueText = view.findViewById(R.id.refractionHeightRatioValue),
            key = Prefs.KEY_REFRACTION_HEIGHT_RATIO, default = Prefs.DEFAULT_REFRACTION_HEIGHT_RATIO,
            presetParams = presetParams, presetId = presetId,
            fromProgress = { p -> Prefs.REFRACTION_HEIGHT_RATIO_MIN + p / 100f },
            toProgress = { v -> ((v - Prefs.REFRACTION_HEIGHT_RATIO_MIN) * 100f).roundToInt().coerceIn(0, 90) },
            format = { v -> getString(R.string.settings_refraction_height_ratio_value, v) },
            onChanged = { v -> preview?.let { it.refractionHeightRatio = v; it.refresh() } },
        )
        // [doc/spec/96 2026-10-10] 折射区域（绝对·像素）：8~400 px，默认 64，步进 1。仅绝对模式下显示。
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekRefractionHeightPx), valueText = view.findViewById(R.id.refractionHeightPxValue),
            key = Prefs.KEY_REFRACTION_HEIGHT_PX, default = Prefs.DEFAULT_REFRACTION_HEIGHT_PX,
            presetParams = presetParams, presetId = presetId,
            fromProgress = { p -> Prefs.REFRACTION_HEIGHT_PX_MIN + p },
            toProgress = { v -> (v - Prefs.REFRACTION_HEIGHT_PX_MIN).roundToInt().coerceIn(0, 392) },
            format = { v -> getString(R.string.settings_refraction_height_px_value, v.roundToInt()) },
            onChanged = { v -> preview?.let { it.refractionHeightPx = v; it.refresh() } },
        )
        // [doc/spec/96] 模式切换（相对 ↔ 绝对）：两个滑杆互斥显示，切模式立即写 KEY_REFRACTION_HEIGHT_MODE。
        val modeChips = view.findViewById<ChipGroup>(R.id.refractionHeightModeChips)
        val ratioLabel = view.findViewById<View>(R.id.refractionHeightRatioLabel)
        val seekRatio = view.findViewById<SeekBar>(R.id.seekRefractionHeightRatio)
        val ratioValue = view.findViewById<View>(R.id.refractionHeightRatioValue)
        val ratioDesc = view.findViewById<View>(R.id.refractionHeightRatioDesc)
        val pxLabel = view.findViewById<View>(R.id.refractionHeightPxLabel)
        val seekPx = view.findViewById<SeekBar>(R.id.seekRefractionHeightPx)
        val pxValue = view.findViewById<View>(R.id.refractionHeightPxValue)
        val pxDesc = view.findViewById<View>(R.id.refractionHeightPxDesc)
        fun applyRefractionMode(mode: Int, persist: Boolean) {
            val abs = mode == Prefs.REFRACTION_HEIGHT_MODE_ABS
            val ratioVis = if (abs) View.GONE else View.VISIBLE
            val pxVis = if (abs) View.VISIBLE else View.GONE
            ratioLabel.visibility = ratioVis
            seekRatio.visibility = ratioVis
            ratioValue.visibility = ratioVis
            ratioDesc.visibility = ratioVis
            pxLabel.visibility = pxVis
            seekPx.visibility = pxVis
            pxValue.visibility = pxVis
            pxDesc.visibility = pxVis
            if (persist) writePrefInt(Prefs.KEY_REFRACTION_HEIGHT_MODE, mode)
            preview?.let { it.refractionHeightMode = mode; it.refresh() }
        }
        val currentMode = if (presetId == IosGlassPreset.ID) Prefs.REFRACTION_HEIGHT_MODE_RATIO else (frameworkPrefs()?.let {
            Prefs.readIntCompat(it, Prefs.KEY_REFRACTION_HEIGHT_MODE, Prefs.DEFAULT_REFRACTION_HEIGHT_MODE)
        } ?: Prefs.readIntCompat(xmlPrefs, Prefs.KEY_REFRACTION_HEIGHT_MODE, Prefs.DEFAULT_REFRACTION_HEIGHT_MODE))
        modeChips.removeAllViews()
        listOf(
            Prefs.REFRACTION_HEIGHT_MODE_RATIO to R.string.settings_refraction_height_ratio,
            Prefs.REFRACTION_HEIGHT_MODE_ABS to R.string.settings_refraction_height_px,
        ).forEach { (mode, labelRes) ->
            modeChips.addView(Chip(view.context).apply {
                id = View.generateViewId()
                text = getString(labelRes)
                isCheckable = true
                isChecked = mode == currentMode
                isEnabled = presetId != IosGlassPreset.ID
                setOnClickListener { applyRefractionMode(mode, persist = true) }
            })
        }
        applyRefractionMode(currentMode, persist = false)
        // refractionAmount：0~150 px（折射强度，默认 100）
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekRefractionAmount), valueText = view.findViewById(R.id.refractionAmountValue),
            key = Prefs.KEY_REFRACTION_AMOUNT, default = Prefs.DEFAULT_REFRACTION_AMOUNT,
            fromProgress = { p -> p.toFloat() },
            toProgress = { v -> v.roundToInt().coerceIn(0, Prefs.REFRACTION_AMOUNT_UI_MAX) },
            format = { v -> getString(R.string.settings_refraction_amount_value, v.roundToInt()) },
            onChanged = { v -> preview?.let { it.refractionAmount = v; it.refresh() } },
            presetParams = presetParams, presetId = presetId,
        )
        // [2026-08-15 材质参数控件补齐] 色散/深度/高光/高光宽度/光角度/视差（读 KEY_*，readMaterialParams
        // 已接线，改动约 1s 内生效）
        // dispersion：0~30 → 0.00~0.30（默认 0 = 关闭色散）
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekDispersion), valueText = view.findViewById(R.id.dispersionValue),
            key = Prefs.KEY_DISPERSION, default = Prefs.DEFAULT_DISPERSION,
            fromProgress = { p -> p / 100f },
            toProgress = { v -> (v * 100f).roundToInt().coerceIn(0, 30) },
            format = { v -> getString(R.string.settings_dispersion_value, v) },
            onChanged = { v -> preview?.let { it.dispersion = v; it.refresh() } },
            presetParams = presetParams, presetId = presetId,
        )
        // depth：0~100 → 0~15（默认 0.72）
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekDepth), valueText = view.findViewById(R.id.depthValue),
            key = Prefs.KEY_DEPTH, default = Prefs.DEFAULT_DEPTH,
            fromProgress = { p -> p / 100f * 15f },
            toProgress = { v -> (v / 15f * 100f).roundToInt().coerceIn(0, 100) },
            format = { v -> getString(R.string.settings_depth_value, v) },
            onChanged = { v -> preview?.let { it.depth = v; it.refresh() } },
            presetParams = presetParams, presetId = presetId,
        )
        // highlight：0~100 → 0~2（默认 0.5）
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekHighlight), valueText = view.findViewById(R.id.highlightValue),
            key = Prefs.KEY_HIGHLIGHT, default = Prefs.DEFAULT_HIGHLIGHT,
            fromProgress = { p -> p / 100f * 2f },
            toProgress = { v -> (v / 2f * 100f).roundToInt().coerceIn(0, 100) },
            format = { v -> getString(R.string.settings_highlight_value, v) },
            onChanged = { v -> preview?.let { it.highlight = v; it.refresh() } },
            presetParams = presetParams, presetId = presetId,
        )
        // highlightWidth：0~200 px（默认 12；2026-10-13 上限放开 60→200）
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekHighlightWidth), valueText = view.findViewById(R.id.highlightWidthValue),
            key = Prefs.KEY_HIGHLIGHT_WIDTH, default = Prefs.DEFAULT_HIGHLIGHT_WIDTH,
            presetParams = presetParams, presetId = presetId,
            fromProgress = { p -> p.toFloat() },
            toProgress = { v -> v.roundToInt().coerceIn(0, 200) },
            format = { v -> getString(R.string.settings_highlight_width_value, v.roundToInt()) },
            onChanged = { v -> preview?.let { it.highlightWidth = v; it.refresh() } },
        )
        // highlightFloor：0~100 → 0~1（默认 0.4）。[doc/spec/67] 弧线高光保底：
        // 0 = 纯方向性（圆角弧线因法线与光源垂直而偏暗）、1 = 整圈均匀一条亮线（等于"直接描一条边"）
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekHighlightFloor), valueText = view.findViewById(R.id.highlightFloorValue),
            key = Prefs.KEY_HIGHLIGHT_FLOOR, default = Prefs.DEFAULT_HIGHLIGHT_FLOOR,
            presetParams = presetParams, presetId = presetId,
            fromProgress = { p -> p / 100f },
            toProgress = { v -> (v * 100f).roundToInt().coerceIn(0, 100) },
            format = { v -> getString(R.string.settings_highlight_floor_value, (v * 100f).roundToInt()) },
            onChanged = { v -> preview?.let { it.highlightFloor = v; it.refresh() } },
        )
        // highlightInnerAtt：0~100 → 0~1（默认 0=现状）。内侧高光向玻璃深处再衰减。
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekHighlightInnerAtt), valueText = view.findViewById(R.id.highlightInnerAttValue),
            key = Prefs.KEY_HIGHLIGHT_INNER_ATT, default = Prefs.DEFAULT_HIGHLIGHT_INNER_ATT,
            presetParams = presetParams, presetId = presetId,
            fromProgress = { p -> p / 100f },
            toProgress = { v -> (v * 100f).roundToInt().coerceIn(0, 100) },
            format = { v -> getString(R.string.settings_highlight_inner_att_value, (v * 100f).roundToInt()) },
            onChanged = { v -> preview?.let { it.highlightInnerAtt = v; it.refresh() } },
        )
        // innerGlow：0~100 → 0~1（默认 0=关）。边缘向中心的全向发光（复用折射环带宽度）。
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekInnerGlow), valueText = view.findViewById(R.id.innerGlowValue),
            key = Prefs.KEY_INNER_GLOW, default = Prefs.DEFAULT_INNER_GLOW,
            fromProgress = { p -> p / 100f },
            toProgress = { v -> (v * 100f).roundToInt().coerceIn(0, 100) },
            format = { v -> getString(R.string.settings_inner_glow_value, (v * 100f).roundToInt()) },
            onChanged = { v -> preview?.let { it.innerGlow = v; it.refresh() } },
            presetParams = presetParams, presetId = presetId,
        )
        // 玻璃内压暗：0~100 → 0.00~1.00（默认 0=不压暗）：喂 shader uMaskAlpha，与遮罩开关/面板遮罩独立
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekMaskGlassDim), valueText = view.findViewById(R.id.maskGlassDimValue),
            key = Prefs.KEY_MASK_GLASS_DIM, default = Prefs.DEFAULT_MASK_GLASS_DIM,
            presetParams = presetParams, presetId = presetId,
            fromProgress = { p -> p / 100f },
            toProgress = { v -> (v * 100f).roundToInt().coerceIn(0, 100) },
            format = { v -> getString(R.string.settings_mask_glass_dim_value, v) },
            onChanged = { v -> preview?.let { it.maskGlassDim = v; it.refresh() } },
        )
        // lightAngle：0~360°（默认 45）
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekLightAngle), valueText = view.findViewById(R.id.lightAngleValue),
            key = Prefs.KEY_LIGHT_ANGLE, default = Prefs.DEFAULT_LIGHT_ANGLE,
            presetParams = presetParams, presetId = presetId,
            fromProgress = { p -> p.toFloat() },
            toProgress = { v -> v.roundToInt().coerceIn(0, 360) },
            format = { v -> getString(R.string.settings_light_angle_value, v.roundToInt()) },
            onChanged = { v -> preview?.let { it.lightAngle = v; it.refresh() } },
        )
        // parallaxX：-100~100 px（默认 0 = 关闭视差）——[spec/89] 不喂预览：视差会把采样区移出预览框
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekParallaxX), valueText = view.findViewById(R.id.parallaxXValue),
            key = Prefs.KEY_PARALLAX_X, default = Prefs.DEFAULT_PARALLAX_X,
            fromProgress = { p -> p - 100f },
            toProgress = { v -> (v + 100f).roundToInt().coerceIn(0, 200) },
            format = { v -> getString(R.string.settings_parallax_x_value, v.roundToInt()) },
            presetParams = presetParams, presetId = presetId,
        )
        // parallaxY：-100~100 px（默认 0 = 关闭视差）
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekParallaxY), valueText = view.findViewById(R.id.parallaxYValue),
            key = Prefs.KEY_PARALLAX_Y, default = Prefs.DEFAULT_PARALLAX_Y,
            fromProgress = { p -> p - 100f },
            toProgress = { v -> (v + 100f).roundToInt().coerceIn(0, 200) },
            format = { v -> getString(R.string.settings_parallax_y_value, v.roundToInt()) },
            presetParams = presetParams, presetId = presetId,
        )
        // A separate QS-button background blur; no View/shader alpha changes.
        val inheritedButtonBlur = presetParams?.get(Prefs.KEY_BLUR_RADIUS)
            ?: frameworkPrefs()?.getFloat(Prefs.KEY_BLUR_RADIUS, Prefs.DEFAULT_BLUR_RADIUS)
            ?: xmlPrefs.getFloat(Prefs.KEY_BLUR_RADIUS, Prefs.DEFAULT_BLUR_RADIUS)
        bindFloatSeekBar(
            seek = view.findViewById<SeekBar>(R.id.seekButtonBlurRadius).apply { max = Prefs.BUTTON_BLUR_RADIUS_MAX },
            valueText = view.findViewById(R.id.buttonBlurRadiusValue),
            key = Prefs.KEY_BUTTON_BLUR_RADIUS, default = inheritedButtonBlur,
            presetParams = presetParams, presetId = presetId,
            fromProgress = { it.toFloat() },
            toProgress = { QsSurfacePolicy.resolveButtonBlur(it, inheritedButtonBlur, true).roundToInt()
                .coerceIn(0, Prefs.BUTTON_BLUR_RADIUS_MAX) },
            format = { getString(R.string.settings_button_blur_value, it.roundToInt()) },
            onChanged = { v -> preview?.let { it.blurRadius = v; it.refresh() } },
        )
    }

    // ------------------------------------------------------------ 玻璃效果预设 ------------------------------------------------------------

    /** 会话内预设缓存：读改写都留在设置页进程内，避开远程存储读写往返取到旧值。 */
    private var glassPresetsCache: List<GlassRegistry.Preset>? = null

    /** 读框架侧预设列表；框架未就绪 → 空表且不入缓存（就绪后重新读）。 */
    private fun readGlassPresets(): List<GlassRegistry.Preset> {
        glassPresetsCache?.let { return it }
        val framework = frameworkPrefs() ?: return emptyList()
        val parsed = GlassRegistry.parsePresets(framework.getString(Prefs.KEY_GLASS_PRESETS, null))
        glassPresetsCache = parsed
        return parsed
    }

    /** 读探测到的玻璃类清单（类勾选对话框的数据源）。 */
    private fun detectedGlassClasses(): List<String> {
        val saved = GlassRegistry.parseClasses(frameworkPrefs()?.getString(Prefs.KEY_GLASS_CLASSES, null))
        val local = com.coloros16.liquidglass.diagnostics.RuntimeStore.local(this)
        val observed = com.coloros16.liquidglass.diagnostics.RuntimeStore.HOSTS.flatMap {
            GlassRegistry.parseClasses(local.getString("observed_" + it, null))
        }
        return (saved + observed).map { it.cls }.distinct().sorted()
    }

    /** 类清单行文案：标签（简单类名）— 位置描述；该类没登记位置时只显示标签行。 */
    private fun classDisplayText(cls: String): String {
        val base = GlassRegistry.classLabel(cls)
        val key = GlassRegistry.classLocationKey(cls) ?: return base
        val resId = resources.getIdentifier(key, "string", packageName)
        if (resId == 0) return base
        val loc = getString(resId)
        return if (loc.isEmpty()) base else "$base — $loc"
    }

    /** 改一次预设列表后写回框架侧；框架未就绪 → 提示并放弃（不用空表覆盖已有数据）。 */
    private fun editGlassPresets(block: (MutableList<GlassRegistry.Preset>) -> Unit): Boolean {
        val framework = frameworkPrefs()
        if (framework == null) {
            Toast.makeText(this, R.string.config_framework_not_ready, Toast.LENGTH_SHORT).show()
            return false
        }
        val list = readGlassPresets().toMutableList()
        block(list)
        glassPresetsCache = list
        Lg.i(TAG, "write glass_presets count=${list.size}")
        framework.edit().putString(Prefs.KEY_GLASS_PRESETS, GlassRegistry.encodePresets(list)).apply()
        return true
    }

    /** 顶栏选中态：选中 id 已不存在时回落默认并写回本地；null = 编辑全局参数。 */
    private fun normalizeSelectedPresetId(presets: List<GlassRegistry.Preset>): String? {
        val raw = xmlPrefs.getString(Prefs.KEY_UI_GLASS_PRESET, Prefs.GLASS_PRESET_DEFAULT_ID)
            ?: Prefs.GLASS_PRESET_DEFAULT_ID
        if (raw == IosGlassPreset.ID) return raw
        if (raw == Prefs.GLASS_PRESET_DEFAULT_ID) return null
        if (presets.any { it.id == raw }) return raw
        xmlPrefs.edit().putString(Prefs.KEY_UI_GLASS_PRESET, Prefs.GLASS_PRESET_DEFAULT_ID).apply()
        return null
    }

    private fun selectGlassPreset(id: String) {
        xmlPrefs.edit().putString(Prefs.KEY_UI_GLASS_PRESET, id).apply()
    }

    /** 新预设序号：取历史序号与现存 id 数字后缀的较大者再加一，保证 id 不与旧预设复用。 */
    private fun nextGlassPresetSeq(presets: List<GlassRegistry.Preset>): Int? {
        val framework = frameworkPrefs() ?: return null
        var max = Prefs.readIntCompat(framework, Prefs.KEY_GLASS_PRESET_SEQ, 0)
        for (p in presets) {
            val suffix = p.id.removePrefix("p").toIntOrNull() ?: continue
            if (suffix > max) max = suffix
        }
        val next = max + 1
        framework.edit().putInt(Prefs.KEY_GLASS_PRESET_SEQ, next).apply()
        return next
    }

    /** 新建预设（名字与 id 共用同一序号），建好即选中它。 */
    private fun createGlassPreset() {
        var created: GlassRegistry.Preset? = null
        val ok = editGlassPresets { list ->
            val seq = nextGlassPresetSeq(list) ?: return@editGlassPresets
            val preset = GlassRegistry.Preset(
                id = "p$seq",
                name = getString(R.string.glass_preset_name_fmt, seq),
                classes = emptyList(),
                params = if (xmlPrefs.getString(Prefs.KEY_UI_GLASS_PRESET, "") == IosGlassPreset.ID)
                    IosGlassPreset.values.filterKeys { it in GlassRegistry.PARAM_KEYS } else emptyMap(),
            )
            list.add(preset)
            created = preset
        }
        if (!ok) return
        val preset = created ?: return
        selectGlassPreset(preset.id)
        Toast.makeText(this, getString(R.string.glass_preset_created, preset.name), Toast.LENGTH_SHORT).show()
        bindCurrentPage()
    }

    /** 删除预设；被它占用的类自动回到默认效果，选中态若指向它则回落默认。 */
    private fun deleteGlassPreset(id: String) {
        var removed: String? = null
        val ok = editGlassPresets { list ->
            val idx = list.indexOfFirst { it.id == id }
            if (idx >= 0) {
                removed = list[idx].name
                list.removeAt(idx)
            }
        }
        if (!ok) return
        if (xmlPrefs.getString(Prefs.KEY_UI_GLASS_PRESET, Prefs.GLASS_PRESET_DEFAULT_ID) == id) {
            selectGlassPreset(Prefs.GLASS_PRESET_DEFAULT_ID)
        }
        removed?.let {
            Toast.makeText(this, getString(R.string.glass_preset_deleted, it), Toast.LENGTH_SHORT).show()
        }
        bindCurrentPage()
    }

    /** 勾选 / 取消某个玻璃类归属某预设。 */
    private fun toggleGlassPresetClass(presetId: String, cls: String, checked: Boolean) {
        editGlassPresets { list ->
            val i = list.indexOfFirst { it.id == presetId }
            if (i >= 0) {
                val preset = list[i]
                val classes = preset.classes.toMutableList()
                if (checked) {
                    if (!classes.contains(cls)) classes.add(cls)
                } else {
                    classes.remove(cls)
                }
                list[i] = preset.copy(classes = classes)
            }
        }
    }

    /** 写一个预设参数键（滑杆拖动结束时调用）。 */
    private fun writeGlassPresetParam(presetId: String, key: String, value: Float) {
        if (presetId == IosGlassPreset.ID) return
        editGlassPresets { list ->
            val i = list.indexOfFirst { it.id == presetId }
            if (i >= 0) {
                val preset = list[i]
                val params = preset.params.toMutableMap()
                params[key] = value
                list[i] = preset.copy(params = params)
            }
        }
    }

    /** 材质分类顶栏：预设横滑条 + 「配置」按钮。 */
    private fun bindGlassPresetBar(view: View, presets: List<GlassRegistry.Preset>, selectedId: String?) {
        val bar = view.findViewById<LinearLayout>(R.id.glassPresetBar)
        bar.removeAllViews()
        fun chip(text: String, checkable: Boolean, checked: Boolean): Chip = Chip(view.context).apply {
            this.text = text
            isCheckable = checkable
            isChecked = checkable && checked
            isCloseIconVisible = false
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            chipBackgroundColor = android.content.res.ColorStateList(states, intArrayOf(DreamUi.accent, DreamUi.raised))
            setTextColor(android.content.res.ColorStateList(states, intArrayOf(DreamUi.canvas, DreamUi.ink)))
            chipStrokeColor = android.content.res.ColorStateList.valueOf(DreamUi.line)
            chipStrokeWidth = resources.displayMetrics.density
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            isCheckedIconVisible = false
        }
        val defaultChip = chip(getString(R.string.glass_preset_default), true, selectedId == null)
        defaultChip.setOnClickListener {
            frameworkPrefs()?.edit()?.putString(Prefs.KEY_BUILTIN_MATERIAL_PRESET, Prefs.GLASS_PRESET_DEFAULT_ID)?.apply()
            selectGlassPreset(Prefs.GLASS_PRESET_DEFAULT_ID)
            bindCurrentPage()
        }
        bar.addView(defaultChip)
        val iosChip = chip(IosGlassPreset.NAME, true, selectedId == IosGlassPreset.ID)
        iosChip.contentDescription = "IOS风，内置材质预设；默认可恢复原参数，自定义类方案优先"
        iosChip.setOnClickListener {
            val framework = frameworkPrefs()
            framework?.edit()?.putString(Prefs.KEY_BUILTIN_MATERIAL_PRESET, IosGlassPreset.ID)?.apply()
            selectGlassPreset(IosGlassPreset.ID)
            bindCurrentPage()
            Snackbar.make(contentFrame, if (framework != null)
                "已启用 IOS风；原参数已保留，点默认恢复。自定义类方案及系统按钮模糊设置优先。"
                else "仅预览 IOS风：框架未连接，未修改系统材质。", Snackbar.LENGTH_LONG).show()
        }
        bar.addView(iosChip)
        presets.forEach { preset ->
            val presetChip = chip(preset.name, true, preset.id == selectedId)
            presetChip.setOnClickListener {
                selectGlassPreset(preset.id)
                bindCurrentPage()
            }
            presetChip.setOnLongClickListener {
                showPresetClassDialog(preset.id) { bindCurrentPage() }
                true
            }
            bar.addView(presetChip)
        }
        val addChip = chip(getString(R.string.glass_preset_add), false, false)
        addChip.setOnClickListener { createGlassPreset() }
        bar.addView(addChip)
        view.findViewById<View>(R.id.glassPresetConfigBtn).setOnClickListener { showPresetManageDialog() }
    }

    /** 对话框列表行：带水波纹背景，给了点击回调才可点。 */
    private fun glassPresetRow(text: String, onClick: (() -> Unit)?): TextView {
        val row = TextView(this)
        row.text = text
        row.textSize = 15f
        val pad = (12 * resources.displayMetrics.density).toInt()
        row.setPadding(0, pad, 0, pad)
        val ta = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
        val bg = ta.getDrawable(0)
        ta.recycle()
        if (bg != null) row.background = bg
        if (onClick != null) row.setOnClickListener { onClick() }
        return row
    }

    /** 预设管理页：逐条列出「预设名: 已应用类」，底部可新增预设。 */
    private fun showPresetManageDialog() {
        val root = layoutInflater.inflate(R.layout.view_dialog_preset_list, contentFrame, false)
        val container = root.findViewById<LinearLayout>(R.id.presetListContainer)
        fun rebuild() {
            container.removeAllViews()
            val presets = readGlassPresets()
            if (presets.isEmpty()) {
                container.addView(glassPresetRow(getString(R.string.glass_preset_empty), null))
            }
            presets.forEach { preset ->
                val detail = if (preset.classes.isEmpty()) {
                    getString(R.string.glass_preset_none_applied)
                } else {
                    preset.classes.joinToString(", ") { classDisplayText(it) }
                }
                container.addView(glassPresetRow("${preset.name}: $detail") {
                    showPresetClassDialog(preset.id) { rebuild() }
                })
            }
            container.addView(glassPresetRow(getString(R.string.glass_preset_add_row)) {
                createGlassPreset()
                rebuild()
            })
        }
        rebuild()
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.glass_preset_manage_title)
            .setView(root)
            .setPositiveButton(R.string.glass_preset_close, null)
            .create()
        dialog.setOnDismissListener { bindCurrentPage() }
        dialog.show()
    }

    /** 预设的玻璃类多选对话框：已被其他预设占用的类置灰不可勾，另附删除预设按钮。 */
    private fun showPresetClassDialog(presetId: String, onClosed: () -> Unit) {
        val presets = readGlassPresets()
        val target = presets.firstOrNull { it.id == presetId } ?: return
        val occupied = mutableSetOf<String>()
        presets.forEach { p -> if (p.id != presetId) occupied.addAll(p.classes) }
        val classes = detectedGlassClasses().toMutableList()
        target.classes.forEach { if (!classes.contains(it)) classes.add(it) }

        val root = layoutInflater.inflate(R.layout.view_dialog_preset_classes, contentFrame, false)
        val container = root.findViewById<LinearLayout>(R.id.presetClassContainer)
        val scroll = root.findViewById<ScrollView>(R.id.presetClassScroll)
        if (classes.isEmpty()) {
            container.addView(glassPresetRow(getString(R.string.glass_preset_class_empty), null))
        }
        val pad = (8 * resources.displayMetrics.density).toInt()
        classes.forEach { cls ->
            val box = CheckBox(this)
            box.text = classDisplayText(cls)
            box.textSize = 13f
            box.setPadding(0, pad, 0, pad)
            if (occupied.contains(cls)) {
                box.isChecked = false
                box.isEnabled = false
                box.alpha = 0.4f
            } else {
                box.isChecked = target.classes.contains(cls)
                box.setOnCheckedChangeListener { _, checked -> toggleGlassPresetClass(presetId, cls, checked) }
            }
            container.addView(box)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(target.name)
            .setView(root)
            .setPositiveButton(R.string.glass_preset_close, null)
            .setNeutralButton(R.string.glass_preset_delete) { _, _ -> deleteGlassPreset(presetId) }
            .create()
        dialog.setOnDismissListener { onClosed() }
        dialog.show()
        scroll.post {
            val max = (320 * resources.displayMetrics.density).toInt()
            if (scroll.height > max) {
                val lp = scroll.layoutParams
                lp.height = max
                scroll.layoutParams = lp
            }
        }
    }

    // ------------------------------------------------------------ 圆角独立（按类覆盖） ------------------------------------------------------------

    /** 圆角覆盖滑杆 UI 上限（dp）；渲染侧另按元素短边一半封顶。 */
    private val cornerOverrideMaxDp = 200

    /** 读框架侧圆角覆盖表；框架未就绪 → 空表。 */
    private fun readCornerOverrides(): Map<String, Float> =
        GlassRegistry.parseCornerOverrides(frameworkPrefs()?.getString(Prefs.KEY_CORNER_OVERRIDES, null))

    /** 写一个类的圆角覆盖（px）；0 = 移除覆盖（恢复跟随实测）。框架未就绪 → 提示并放弃。 */
    private fun writeCornerOverride(cls: String, px: Float) {
        val framework = frameworkPrefs()
        if (framework == null) {
            Toast.makeText(this, R.string.config_framework_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        val map = readCornerOverrides().toMutableMap()
        if (px > 0f) map[cls] = px else map.remove(cls)
        framework.edit().putString(Prefs.KEY_CORNER_OVERRIDES, GlassRegistry.encodeCornerOverrides(map)).apply()
        Lg.i(TAG, "write glass_corner_overrides count=${map.size}")
    }

    /** 圆角独立页：探测到的类逐行展示（标签 + 位置 + 当前值），点行弹滑杆编辑。 */
    private fun bindCornerRadius(view: View) {
        val list = view.findViewById<LinearLayout>(R.id.cornerClassList)
        list.removeAllViews()
        val overrides = readCornerOverrides()
        val classes = (detectedGlassClasses() + overrides.keys).distinct().sorted()
        if (classes.isEmpty()) {
            list.addView(glassPresetRow(getString(R.string.glass_preset_class_empty), null))
            return
        }
        val density = resources.displayMetrics.density
        classes.forEach { cls ->
            val px = overrides[cls]?.takeIf { it > 0f }
            val valueText = if (px == null) {
                getString(R.string.corner_follow_measured)
            } else {
                getString(R.string.corner_custom_value, (px / density).roundToInt())
            }
            list.addView(glassPresetRow("${classDisplayText(cls)}\n$valueText") {
                showCornerRadiusDialog(cls) { bindCurrentPage() }
            })
        }
    }

    /** 单类圆角编辑对话框：滑杆 0（跟随实测）~ 200dp，拖动结束即写；另附「恢复跟随实测」按钮。 */
    private fun showCornerRadiusDialog(cls: String, onClosed: () -> Unit) {
        val density = resources.displayMetrics.density
        val currentPx = readCornerOverrides()[cls]?.takeIf { it > 0f } ?: 0f
        val pad = (20 * density).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val valueText = TextView(this).apply { textSize = 16f }
        fun dpText(dp: Int): String =
            if (dp <= 0) getString(R.string.corner_follow_measured)
            else getString(R.string.corner_custom_value, dp)
        var currentDp = (currentPx / density).roundToInt().coerceIn(0, cornerOverrideMaxDp)
        valueText.text = dpText(currentDp)
        val seek = SeekBar(this).apply {
            max = cornerOverrideMaxDp
            progress = currentDp
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                currentDp = progress
                valueText.text = dpText(progress)
            }

            override fun onStartTrackingTouch(sb: SeekBar) {
            }

            override fun onStopTrackingTouch(sb: SeekBar) {
                writeCornerOverride(cls, currentDp * density)
            }
        })
        column.addView(valueText)
        column.addView(seek)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(GlassRegistry.classLabel(cls))
            .setView(column)
            .setPositiveButton(R.string.glass_preset_close, null)
            .setNeutralButton(R.string.corner_reset) { _, _ -> writeCornerOverride(cls, 0f) }
            .create()
        dialog.setOnDismissListener { onClosed() }
        dialog.show()
    }

    /** 背景与抓屏：模式 / 即时抓屏速率 / 最大抓屏间隔 / 清晰度 / 失败重试 / 区域级抓屏。 */
    private fun bindBackground(view: View) {
        bindGlassSwitch(view,R.id.switchSceneBackdropBlur,
            com.coloros16.liquidglass.hook.SceneBlurPolicy.KEY_ENABLED,false)
        bindIntSeekBarStep(seek=view.findViewById(R.id.seekSceneBackdropBlur),
            valueText=view.findViewById(R.id.sceneBackdropBlurValue),
            key=com.coloros16.liquidglass.hook.SceneBlurPolicy.KEY_STRENGTH,default=30,
            max=100,step=1,offset=0,
            format={v->getString(R.string.settings_scene_blur_value,v)})
        // 模式：0=即时抓屏 1=变化抓屏 2=静态（默认 1；仅变化抓屏显示最大抓屏间隔）
        val modeSpinner = view.findViewById<Spinner>(R.id.spinnerCaptureMode)
        modeSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, listOf(
                getString(R.string.settings_capture_mode_immediate),
                getString(R.string.settings_capture_mode_on_change),
                getString(R.string.settings_capture_mode_static),
            )
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        val maxIntervalGroup = listOf<View>(
            view.findViewById(R.id.periodicCaptureIntervalLabel),
            view.findViewById(R.id.seekPeriodicCaptureInterval),
            view.findViewById(R.id.periodicCaptureIntervalValue),
            view.findViewById(R.id.periodicCaptureIntervalDesc),
        )
        fun applyModeUi() {
            val visibility = View.GONE // Event mode has no periodic screenshot fallback.
            maxIntervalGroup.forEach { it.visibility = visibility }
        }
        val currentMode = (frameworkPrefs()?.let { Prefs.readIntCompat(it, Prefs.KEY_BG_CAPTURE_MODE, Prefs.DEFAULT_BG_CAPTURE_MODE) }
            ?: Prefs.readIntCompat(xmlPrefs, Prefs.KEY_BG_CAPTURE_MODE, Prefs.DEFAULT_BG_CAPTURE_MODE))
            .coerceIn(Prefs.BG_CAPTURE_MODE_IMMEDIATE, Prefs.BG_CAPTURE_MODE_STATIC)
        applyModeUi()
        modeSpinner.setSelection(currentMode)
        modeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                selView: View?,
                position: Int,
                id: Long,
            ) {
                val mode = position.coerceIn(Prefs.BG_CAPTURE_MODE_IMMEDIATE, Prefs.BG_CAPTURE_MODE_STATIC)
                writePrefInt(Prefs.KEY_BG_CAPTURE_MODE, mode)
                applyModeUi()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {
            }
        }

        // 即时抓屏速率：30~120Hz（默认 60），即时模式沿用此上限；变化模式另有 30/12Hz 节流
        bindIntSeekBarStep(
            seek = view.findViewById(R.id.seekPanelCaptureHz), valueText = view.findViewById(R.id.panelCaptureHzValue),
            key = Prefs.KEY_PANEL_CAPTURE_HZ, default = Prefs.DEFAULT_PANEL_CAPTURE_HZ,
            max = Prefs.PANEL_CAPTURE_HZ_MAX - Prefs.PANEL_CAPTURE_HZ_MIN, step = 1, offset = Prefs.PANEL_CAPTURE_HZ_MIN,
            format = { v -> getString(R.string.settings_panel_capture_hz_value, v) },
        )

        // Legacy 30..120Hz slider cannot exceed the central energy budget; hide misleading values.
        view.findViewById<View>(R.id.seekPanelCaptureHz).visibility = View.GONE
        view.findViewById<View>(R.id.panelCaptureHzValue).visibility = View.GONE

        // 最大抓屏间隔（仅变化抓屏显示）：100~5000ms（默认 500）
        bindIntSeekBarStep(
            seek = view.findViewById(R.id.seekPeriodicCaptureInterval), valueText = view.findViewById(R.id.periodicCaptureIntervalValue),
            key = Prefs.KEY_BG_PERIODIC_CAPTURE_INTERVAL_MS, default = Prefs.DEFAULT_BG_PERIODIC_CAPTURE_INTERVAL_MS,
            max = 4900, step = 1, offset = Prefs.BG_PERIODIC_CAPTURE_INTERVAL_MIN_MS,
            format = { ms -> getString(R.string.settings_periodic_capture_interval_value, ms) },
        )

        // 降采样档位 spinner（0.25/0.5/0.75/1.0，默认 0.5）
        bindScaleSpinner(view)

        bindGlassSwitch(view, R.id.switchLowLatencyCaptureExperimental,
            Prefs.KEY_BG_LOW_LATENCY_EXPERIMENTAL, Prefs.DEFAULT_BG_LOW_LATENCY_EXPERIMENTAL)
        val rootBoost = view.findViewById<Switch>(R.id.switchLowLatencyRootBoost)
        rootBoost.setOnCheckedChangeListener(null)
        rootBoost.isChecked = RootGpuBoost.enabled(this)
        rootBoost.setOnCheckedChangeListener { _, checked ->
            RootGpuBoost.setEnabled(this, checked)
            writePrefBoolean(Prefs.KEY_BG_LOW_LATENCY_ROOT_BOOST, checked)
        }
        view.findViewById<View>(R.id.requestLowLatencyRoot).setOnClickListener { button ->
            button.isEnabled = false
            val context = applicationContext
            Thread({
                val granted = runCatching { ComponentApkCatalog.requestRoot(context) }.getOrDefault(false)
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    button.isEnabled = true
                    Toast.makeText(this, if (granted) R.string.settings_bg_low_latency_root_granted
                        else R.string.settings_bg_low_latency_root_unavailable, Toast.LENGTH_LONG).show()
                }
            }, "DreamGlass-root-grant").apply { isDaemon = true }.start()
        }
        // 失败重试总开关（默认开）
        val switchRetry = view.findViewById<Switch>(R.id.switchCaptureRetryEnabled)
        val retryListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writePrefBoolean(Prefs.KEY_BG_CAPTURE_RETRY_ENABLED, checked)
        }
        switchRetry.setOnCheckedChangeListener(retryListener)
        refreshBooleanSwitch(
            switchRetry, retryListener,
            Prefs.KEY_BG_CAPTURE_RETRY_ENABLED, Prefs.DEFAULT_BG_CAPTURE_RETRY_ENABLED
        )

        // 区域级抓屏实验开关（默认关）
        val switchRegion = view.findViewById<Switch>(R.id.switchRegionCaptureExperimental)
        val regionListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writePrefBoolean(Prefs.KEY_BG_REGION_CAPTURE_EXPERIMENTAL, checked)
        }
        switchRegion.setOnCheckedChangeListener(regionListener)
        refreshBooleanSwitch(
            switchRegion, regionListener,
            Prefs.KEY_BG_REGION_CAPTURE_EXPERIMENTAL, Prefs.DEFAULT_BG_REGION_CAPTURE_EXPERIMENTAL
        )
        // 壁纸解码最大边长（512~8192，步进 8）
        bindIntSeekBarStep(
            seek = view.findViewById(R.id.seekWallpaperMaxDim), valueText = view.findViewById(R.id.wallpaperMaxDimValue),
            key = Prefs.KEY_BG_WALLPAPER_MAX_DIM, default = Prefs.DEFAULT_BG_WALLPAPER_MAX_DIM,
            max = 960, step = 8, offset = 512,
            format = { v -> getString(R.string.settings_bg_wallpaper_max_dim_value, v) },
        )

        // [spec/61] 系统控制中心模糊力度（0~200%，默认 100=系统原值；开启时阻止界面缩小）
        bindIntSeekBarStep(
            seek = view.findViewById(R.id.seekCcBlurStrength), valueText = view.findViewById(R.id.ccBlurStrengthValue),
            key = Prefs.KEY_CC_BLUR_STRENGTH, default = Prefs.DEFAULT_CC_BLUR_STRENGTH,
            max = 200, step = 1, offset = 0,
            format = { v -> getString(R.string.settings_cc_blur_strength_value, v) },
        )
        // 保留系统控制中心模糊（默认开）
        val switchButtonBlur = view.findViewById<Switch>(R.id.switchCcBlurOnButtons)
        val buttonBlurListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writePrefBoolean(Prefs.KEY_CC_BLUR_ON_BUTTONS, checked)
        }
        switchButtonBlur.setOnCheckedChangeListener(buttonBlurListener)
        refreshBooleanSwitch(switchButtonBlur, buttonBlurListener,
            Prefs.KEY_CC_BLUR_ON_BUTTONS, Prefs.DEFAULT_CC_BLUR_ON_BUTTONS)

        val switchKeepBlur = view.findViewById<Switch>(R.id.switchKeepSystemCcBlur)
        val keepBlurListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writePrefBoolean(Prefs.KEY_KEEP_SYSTEM_CC_BLUR, checked)
        }
        switchKeepBlur.setOnCheckedChangeListener(keepBlurListener)
        refreshBooleanSwitch(
            switchKeepBlur, keepBlurListener,
            Prefs.KEY_KEEP_SYSTEM_CC_BLUR, Prefs.DEFAULT_KEEP_SYSTEM_CC_BLUR
        )

        // [2026-09-16 面板材质底色] 移除系统面板背景那层 MixColor 灰底（默认开；模糊保留）
        val switchRemoveMixColor = view.findViewById<Switch>(R.id.switchRemovePanelMixColor)
        val removeMixColorListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writePrefBoolean(Prefs.KEY_REMOVE_PANEL_MIX_COLOR, checked)
        }
        switchRemoveMixColor.setOnCheckedChangeListener(removeMixColorListener)
        refreshBooleanSwitch(
            switchRemoveMixColor, removeMixColorListener,
            Prefs.KEY_REMOVE_PANEL_MIX_COLOR, Prefs.DEFAULT_REMOVE_PANEL_MIX_COLOR
        )
    }

    /** 文字与可读性：文字反色 / 弹出通知文字跟随。 */
    private fun bindText(view: View) {
        val switchIcons = view.findViewById<Switch>(R.id.switchQsIconContrast)
        val iconListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writePrefBoolean(Prefs.KEY_QS_ICON_CONTRAST, checked)
        }
        switchIcons.setOnCheckedChangeListener(iconListener)
        refreshBooleanSwitch(switchIcons, iconListener, Prefs.KEY_QS_ICON_CONTRAST, Prefs.DEFAULT_QS_ICON_CONTRAST)

        // 文字背景反转取色开关（doc/spec/21；改动需重启 SystemUI 生效）
        val switchTextContrast = view.findViewById<Switch>(R.id.switchTextContrast)
        val textContrastListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writePrefBoolean(Prefs.KEY_TEXT_CONTRAST_ENABLE, checked)
        }
        switchTextContrast.setOnCheckedChangeListener(textContrastListener)
        refreshBooleanSwitch(
            switchTextContrast, textContrastListener,
            Prefs.KEY_TEXT_CONTRAST_ENABLE, Prefs.DEFAULT_TEXT_CONTRAST_ENABLE
        )

        // [spec/47] 弹出通知文字跟随整体颜色（与遮罩无关，默认开）
        val switchHeadsUp = view.findViewById<Switch>(R.id.switchHeadsUpTextFollow)
        val headsUpListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writePrefBoolean(Prefs.KEY_HEADS_UP_TEXT_FOLLOW, checked)
        }
        switchHeadsUp.setOnCheckedChangeListener(headsUpListener)
        refreshBooleanSwitch(
            switchHeadsUp, headsUpListener,
            Prefs.KEY_HEADS_UP_TEXT_FOLLOW, Prefs.DEFAULT_HEADS_UP_TEXT_FOLLOW
        )

        // [spec/60] 文字周期强制刷新间隔（0~5000ms，默认 500；0=关闭周期刷新，仅事件触发；
        // tick 每次读最新值，改动即时生效）
        bindIntSeekBarStep(
            seek = view.findViewById(R.id.seekTextForceRefresh), valueText = view.findViewById(R.id.textForceRefreshValue),
            key = Prefs.KEY_TEXT_FORCE_REFRESH_INTERVAL_MS, default = Prefs.DEFAULT_TEXT_FORCE_REFRESH_INTERVAL_MS,
            max = 5000, step = 1, offset = 0,
            format = { v -> getString(R.string.settings_text_force_refresh_interval_value, v) },
        )
    }

    /** 遮罩：黑遮罩开关 / 不透明度 / 文字颜色。 */
    private fun bindMask(view: View) {
        // [spec/35+40+41] 黑遮罩开关（默认开；改动需重启 SystemUI 生效）
        val switchMask = view.findViewById<Switch>(R.id.switchMask)
        val maskListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writePrefBoolean(Prefs.KEY_MASK_ENABLE, checked)
        }
        switchMask.setOnCheckedChangeListener(maskListener)
        refreshBooleanSwitch(switchMask, maskListener, Prefs.KEY_MASK_ENABLE, Prefs.DEFAULT_MASK_ENABLE)

        // [spec/63 文字强制白独立开关 2026-08-26]（默认开；与遮罩独立，可只要白字不要压暗 / 单独关解决闪动；改动需重启 SystemUI 生效）
        val switchTextForceWhite = view.findViewById<Switch>(R.id.switchTextForceWhite)
        val textForceWhiteListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writePrefBoolean(Prefs.KEY_TEXT_FORCE_WHITE_ENABLE, checked)
        }
        switchTextForceWhite.setOnCheckedChangeListener(textForceWhiteListener)
        refreshBooleanSwitch(switchTextForceWhite, textForceWhiteListener, Prefs.KEY_TEXT_FORCE_WHITE_ENABLE, Prefs.DEFAULT_TEXT_FORCE_WHITE_ENABLE)

        // 遮罩不透明度滑杆（0~100 → 0.00~1.00，默认 0.45）：只管面板底层 scrim 黑 tint
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekMaskAlpha), valueText = view.findViewById(R.id.maskAlphaValue),
            key = Prefs.KEY_MASK_ALPHA, default = Prefs.DEFAULT_MASK_ALPHA,
            fromProgress = { p -> p / 100f },
            toProgress = { v -> (v * 100f).roundToInt().coerceIn(0, 100) },
            format = { v -> getString(R.string.settings_mask_alpha_value, v) },
        )

        // 遮罩下文字颜色 spinner（纯白/浅灰/灰 → ARGB int）
        bindMaskTextColorSpinner(view)
    }

    /** 流体云：展开卡片玻璃化 + 判定参数（spec/44）。 */
    private fun bindSeedling(view: View) {
        // 流体云展开卡片玻璃化开关（默认关；改动需重启 SystemUI 生效）
        val switchSeedling = view.findViewById<Switch>(R.id.switchSeedlingCardGlass)
        val seedlingListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writePrefBoolean(Prefs.KEY_SEEDLING_CARD_GLASS_ENABLE, checked)
        }
        switchSeedling.setOnCheckedChangeListener(seedlingListener)
        refreshBooleanSwitch(
            switchSeedling, seedlingListener,
            Prefs.KEY_SEEDLING_CARD_GLASS_ENABLE, Prefs.DEFAULT_SEEDLING_CARD_GLASS_ENABLE
        )

        // 展开大卡片判定高度系数（0.5~3.0，默认 1.2）
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekSeedlingExpandRatio), valueText = view.findViewById(R.id.seedlingExpandRatioValue),
            key = Prefs.KEY_SEEDLING_CARD_EXPAND_HEIGHT_RATIO, default = Prefs.DEFAULT_SEEDLING_CARD_EXPAND_HEIGHT_RATIO,
            fromProgress = { p -> 0.5f + p / 100f },
            toProgress = { v -> ((v - 0.5f) * 100f).roundToInt().coerceIn(0, 250) },
            format = { v -> getString(R.string.settings_seedling_expand_ratio_value, v) },
        )
        // 展开大卡片圆角启发式系数（0.05~0.50，默认 0.22）
        bindFloatSeekBar(
            seek = view.findViewById(R.id.seekSeedlingCornerRatio), valueText = view.findViewById(R.id.seedlingCornerRatioValue),
            key = Prefs.KEY_SEEDLING_CARD_CORNER_RATIO, default = Prefs.DEFAULT_SEEDLING_CARD_CORNER_RATIO,
            fromProgress = { p -> 0.05f + p / 1000f },
            toProgress = { v -> ((v - 0.05f) * 1000f).roundToInt().coerceIn(0, 450) },
            format = { v -> getString(R.string.settings_seedling_corner_ratio_value, v) },
        )
        // 透明宿主卡片 background（默认开：用户硬需求，透明让玻璃透出；关闭恢复系统半透明背景）
        val switchForceT = view.findViewById<Switch>(R.id.switchSeedlingForceTransparentBg)
        val forceListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writePrefBoolean(Prefs.KEY_SEEDLING_CARD_FORCE_TRANSPARENT_BG, checked)
        }
        switchForceT.setOnCheckedChangeListener(forceListener)
        refreshBooleanSwitch(
            switchForceT, forceListener,
            Prefs.KEY_SEEDLING_CARD_FORCE_TRANSPARENT_BG, Prefs.DEFAULT_SEEDLING_CARD_FORCE_TRANSPARENT_BG
        )
    }

    /** [doc/spec/66] 桌面大类：Dock 栏液态玻璃化（默认关；Launcher 侧 TTL 500ms 重读，改动无需重启桌面）。 */
    private fun bindDesktop(view: View) {
        val switchDock = view.findViewById<Switch>(R.id.switchDockGlass)
        val dockListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writePrefBoolean(Prefs.KEY_DOCK_GLASS_ENABLE, checked)
        }
        switchDock.setOnCheckedChangeListener(dockListener)
        refreshBooleanSwitch(
            switchDock, dockListener,
            Prefs.KEY_DOCK_GLASS_ENABLE, Prefs.DEFAULT_DOCK_GLASS_ENABLE
        )
        bindGlassSwitch(view, R.id.switchPageIndicatorGlass, Prefs.KEY_PAGE_INDICATOR_GLASS, Prefs.DEFAULT_PAGE_INDICATOR_GLASS)
        bindGlassSwitch(view, R.id.switchCardGlass, Prefs.KEY_CARD_GLASS_ENABLE, Prefs.DEFAULT_CARD_GLASS_ENABLE)
    }

    /** Member category; retain the enable guard if confirmation changes while open. */
    private fun bindIconGlass(view: View) {
        IconLibraryUi.bind(this,view)
        val mode=view.findViewById<Spinner>(R.id.spinnerIconGlassMode)
        mode.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_item,
            listOf(getString(R.string.icon_glass_mode_prefab),getString(R.string.icon_glass_mode_live)))
            .apply {setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)}
        val stored=(frameworkPrefs() ?: xmlPrefs).getString(Prefs.KEY_ICON_GLASS_MODE,Prefs.DEFAULT_ICON_GLASS_MODE)
        var requestedMode=if(stored=="live")"live" else "prefab"
        mode.setSelection(if(stored=="live")1 else 0)
        mode.onItemSelectedListener=object:AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent:AdapterView<*>?,selected:View?,position:Int,id:Long) {
                val value=if(position==1)"live" else "prefab"
                // Compare the last UI request too: while disconnected, remote prefs still
                // contain the old value and must not suppress a switch back to that value.
                if(requestedMode!=value) {
                    requestedMode=value
                    writePrefString(Prefs.KEY_ICON_GLASS_MODE,value)
                }
            }
            override fun onNothingSelected(parent:AdapterView<*>?) {}
        }
        val enabled = view.findViewById<Switch>(R.id.switchIconGlass)
        lateinit var listener: CompoundButton.OnCheckedChangeListener
        listener = CompoundButton.OnCheckedChangeListener { _, checked ->
            if (checked && !MembershipState.confirmed(this)) {
                enabled.setOnCheckedChangeListener(null)
                enabled.isChecked = false
                enabled.setOnCheckedChangeListener(listener)
                startActivity(Intent(this, MembershipActivity::class.java).putExtra("destination", "icons"))
                finish()
            } else writePrefBoolean(Prefs.KEY_ICON_GLASS_ENABLE, checked)
        }
        enabled.setOnCheckedChangeListener(listener)
        refreshBooleanSwitch(enabled, listener, Prefs.KEY_ICON_GLASS_ENABLE, Prefs.DEFAULT_ICON_GLASS_ENABLE)
        bindGlassSwitch(view, R.id.switchIconGlassKeepColor, Prefs.KEY_ICON_GLASS_KEEP_COLOR, Prefs.DEFAULT_ICON_GLASS_KEEP_COLOR)
        bindIntSeekBar(view.findViewById(R.id.seekIconGlassBlur), view.findViewById(R.id.iconGlassBlurValue),
            Prefs.KEY_ICON_GLASS_BLUR, Prefs.DEFAULT_ICON_GLASS_BLUR, 100) { "$it%" }
        bindIntSeekBar(view.findViewById(R.id.seekIconGlassClarity), view.findViewById(R.id.iconGlassClarityValue),
            Prefs.KEY_ICON_GLASS_CLARITY, Prefs.DEFAULT_ICON_GLASS_CLARITY, 100) { "$it%" }
        bindIntSeekBar(view.findViewById(R.id.seekIconGlassRefraction), view.findViewById(R.id.iconGlassRefractionValue),
            Prefs.KEY_ICON_GLASS_REFRACTION, Prefs.DEFAULT_ICON_GLASS_REFRACTION, 100) { "$it%" }
        bindIntSeekBar(view.findViewById(R.id.seekIconGlassThickness), view.findViewById(R.id.iconGlassThicknessValue),
            Prefs.KEY_ICON_GLASS_THICKNESS, Prefs.DEFAULT_ICON_GLASS_THICKNESS, 100) { "$it%" }
    }

    /** ColorOS 17 已适配组件，保留各宿主的独立开关。 */
    private fun bindComponents(view: View) {
        bindGlassSwitch(view, R.id.switchNotificationPopupGlass, Prefs.KEY_NOTIFICATION_POPUP_GLASS, Prefs.DEFAULT_NOTIFICATION_POPUP_GLASS)
        bindGlassSwitch(view, R.id.switchGalleryGlass, Prefs.KEY_GALLERY_GLASS, Prefs.DEFAULT_GALLERY_GLASS)
        bindGlassSwitch(view, R.id.switchSmartSidebarGlass, Prefs.KEY_SMART_SIDEBAR_GLASS, Prefs.DEFAULT_SMART_SIDEBAR_GLASS)
        bindGlassSwitch(view, R.id.switchAssistantScreenGlass, Prefs.KEY_ASSISTANT_SCREEN_GLASS, Prefs.DEFAULT_ASSISTANT_SCREEN_GLASS)
        bindGlassSwitch(view, R.id.switchWeatherGlass, Prefs.KEY_WEATHER_GLASS, Prefs.DEFAULT_WEATHER_GLASS)
    }

    /** 组件级玻璃开关绑定（写 Prefs + 按权威值刷新；hook 端 TTL 500ms 重读，改动即时生效）。 */
    private fun bindGlassSwitch(view: View, switchId: Int, key: String, default: Boolean) {
        val switch = view.findViewById<Switch>(switchId)
        val listener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writePrefBoolean(key, checked)
        }
        switch.setOnCheckedChangeListener(listener)
        refreshBooleanSwitch(switch, listener, key, default)
    }

    // ------------------------------------------------------------ [spec/65] iOS 动态倾斜/透视（实验性） ------------------------------------------------------------

    /** 倾斜与透视二级页：开关 + 倾斜强度 + 透视扭曲程度。改动需重启桌面进程生效。 */
    private fun bindKeyguard(view:View) {
        bindGlassSwitch(view,R.id.switchKeyguardGlass,KeyguardGlassHook.KEY_ENABLE,false)
        bindGlassSwitch(view,R.id.switchKeyguardText,KeyguardGlassHook.KEY_TEXT,true)
        bindGlassSwitch(view,R.id.switchKeyguardCards,KeyguardGlassHook.KEY_CARDS,true)
        bindGlassSwitch(view,R.id.switchKeyguardShortcuts,KeyguardGlassHook.KEY_SHORTCUTS,true)
        bindIntSeekBarStep(view.findViewById(R.id.seekKeyguardStrength),view.findViewById(R.id.keyguardStrengthValue),
            KeyguardGlassHook.KEY_STRENGTH,100,200,1,0,format={"$it%"})
        bindFloatSeekBar(view.findViewById(R.id.seekKeyguardBlur),view.findViewById(R.id.keyguardBlurValue),
            Prefs.KEY_LOCKSCREEN_CLOCK_BLUR,6f,fromProgress={it.toFloat()},toProgress={it.toInt().coerceIn(0,24)},format={"${it.toInt()} px"})
    }

    private fun bindParticles(view:View) {
        bindGlassSwitch(view,R.id.switchRecentsDissolve,RecentsParticleHook.KEY_ENABLED,false)
        bindIntSeekBarStep(
            seek=view.findViewById(R.id.seekRecentsDissolveSpeed),
            valueText=view.findViewById(R.id.recentsDissolveSpeedValue),
            key=RecentsParticleHook.KEY_SPEED,default=ParticleDissolveHook.DEFAULT_SPEED,
            max=ParticleDissolveHook.MAX_SPEED-ParticleDissolveHook.MIN_SPEED,step=1,
            offset=ParticleDissolveHook.MIN_SPEED,
            format={v->getString(R.string.settings_notification_dissolve_speed_value,v/100f)},
        )
        bindGlassSwitch(view, R.id.switchNotificationDissolve, ParticleDissolveHook.KEY_ENABLED, false)
        bindIntSeekBarStep(
            seek = view.findViewById(R.id.seekNotificationDissolveSpeed),
            valueText = view.findViewById(R.id.notificationDissolveSpeedValue),
            key = ParticleDissolveHook.KEY_SPEED, default = ParticleDissolveHook.DEFAULT_SPEED,
            max = ParticleDissolveHook.MAX_SPEED-ParticleDissolveHook.MIN_SPEED, step = 1,
            offset = ParticleDissolveHook.MIN_SPEED,
            format = { v -> getString(R.string.settings_notification_dissolve_speed_value, v/100f) },
        )

    }

    private fun bindTilt(view: View) {
        val appSwitch=view.findViewById<Switch>(R.id.switchAnimTilt)
        val appListener=CompoundButton.OnCheckedChangeListener { _,checked ->
            writePrefBoolean(Prefs.KEY_ANIM_TILT_ENABLED,checked)
        }
        appSwitch.setOnCheckedChangeListener(appListener)
        refreshBooleanSwitch(appSwitch,appListener,Prefs.KEY_ANIM_TILT_ENABLED,Prefs.DEFAULT_ANIM_TILT_ENABLED)
        bindIntSeekBarStep(
            seek=view.findViewById(R.id.seekAnimTiltStrength),valueText=view.findViewById(R.id.animTiltStrengthValue),
            key=Prefs.KEY_ANIM_TILT_STRENGTH,default=Prefs.DEFAULT_ANIM_TILT_STRENGTH,
            max=Prefs.ANIM_TILT_STRENGTH_MAX,step=1,offset=0,
            format={getString(R.string.settings_anim_tilt_strength_value,it)},
        )
        bindIntSeekBarStep(
            seek=view.findViewById(R.id.seekAnimTiltPerspective),valueText=view.findViewById(R.id.animTiltPerspectiveValue),
            key=Prefs.KEY_ANIM_TILT_PERSPECTIVE,default=Prefs.DEFAULT_ANIM_TILT_PERSPECTIVE,
            max=Prefs.ANIM_TILT_PERSPECTIVE_MAX,step=1,offset=0,
            format={getString(R.string.settings_anim_tilt_perspective_value,it)},
        )

        // ---- [doc/spec/112] 通知卡倾斜（弹出/收回驱动；hook 端 TTL ≤0.5s 自感知，改动立即生效）----
        val notifSwitch = view.findViewById<Switch>(R.id.switchNotifTilt)
        val notifListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writePrefBoolean(Prefs.KEY_NOTIF_TILT_ENABLE, checked)
        }
        notifSwitch.setOnCheckedChangeListener(notifListener)
        refreshBooleanSwitch(notifSwitch, notifListener, Prefs.KEY_NOTIF_TILT_ENABLE, Prefs.DEFAULT_NOTIF_TILT_ENABLE)
        // 角度：0~45°（默认 3；[用户 2026-10-13] 废 6° 安全档改自由调整；hook 端 TTL 0.5s 直读）
        bindIntSeekBarStep(
            seek = view.findViewById(R.id.seekNotifTiltStrength), valueText = view.findViewById(R.id.notifTiltStrengthValue),
            key = Prefs.KEY_NOTIF_TILT_DEG, default = Prefs.DEFAULT_NOTIF_TILT_DEG,
            max = Prefs.NOTIF_TILT_DEG_MAX, step = 1, offset = 0,
            format = { v -> getString(R.string.settings_notif_tilt_strength_value, v) },
        )
        // 飞入缩放幅度：0~80%（默认 75；hook 端 TTL 0.5s 直读，0=不缩放）
        bindIntSeekBarStep(
            seek = view.findViewById(R.id.seekNotifFlyScale), valueText = view.findViewById(R.id.notifFlyScaleValue),
            key = Prefs.KEY_NOTIF_FLY_SCALE, default = Prefs.DEFAULT_NOTIF_FLY_SCALE,
            max = 80, step = 1, offset = 0,
            format = { v -> getString(R.string.settings_notif_fly_scale_value, v) },
        )
    }

    // [2026-09-17] bindTracker 已删除：追踪器（通用运动追踪开关 + 三个遍历间隔 SeekBar）整体移除。

    /** 日志与诊断：运行日志开关 + logcat 流式抓取。 */
    private fun bindLog(view: View) {
        val bounds=view.findViewById<Switch>(R.id.switchDebugGlassBounds)
        val boundsListener=CompoundButton.OnCheckedChangeListener {_,checked ->
            writePrefBoolean(Prefs.KEY_DEBUG_GLASS_BOUNDS,checked)
        }
        bounds.setOnCheckedChangeListener(boundsListener)
        refreshBooleanSwitch(bounds,boundsListener,Prefs.KEY_DEBUG_GLASS_BOUNDS,false)
        // 运行日志开关（logcat 详细度门控：开=全量，关=仅 e 级；hook 侧需重启 SystemUI 生效）
        val switchLogs = view.findViewById<Switch>(R.id.switchEnableLogs)
        val logsListener = CompoundButton.OnCheckedChangeListener { _, checked ->
            writePrefBoolean(Prefs.KEY_ENABLE_LOGS, checked)
        }
        switchLogs.setOnCheckedChangeListener(logsListener)
        refreshBooleanSwitch(switchLogs, logsListener, Prefs.KEY_ENABLE_LOGS, Prefs.DEFAULT_ENABLE_LOGS)
        // 流式抓取：开始/停止 + 含全部开关 + 已抓文件列表
        captureStartRow = view.findViewById(R.id.captureStartRow)
        captureStopRow = view.findViewById(R.id.captureStopRow)
        val includeAllRow = view.findViewById<Switch>(R.id.switchCaptureAll)
        captureStatusRow = view.findViewById(R.id.captureStatusRow)
        captureListView = view.findViewById(R.id.captureList)
        captureStartRow?.setOnClickListener { startLogCapture(includeAllRow?.isChecked == true) }
        captureStopRow?.setOnClickListener {
            LogCapture.stop()
            refreshCaptureUi()
        }
        refreshCaptureUi()
    }

    private var captureStartRow: TextView? = null
    private var captureStopRow: TextView? = null
    private var captureStatusRow: TextView? = null
    private var captureListView: LinearLayout? = null

    /** 刷新抓取按钮态/状态行/文件列表。 */
    private fun refreshCaptureUi() {
        val running = LogCapture.isRunning()
        captureStartRow?.isEnabled = !running
        captureStopRow?.isEnabled = running
        captureStatusRow?.text = if (running) {
            getString(R.string.settings_capture_running, LogCapture.currentFile?.name ?: "?")
        } else {
            getString(R.string.settings_capture_idle)
        }
        val host = captureListView ?: return
        host.removeAllViews()
        val files = LogCapture.listCaptures(this)
        if (files.isEmpty()) {
            host.addView(TextView(this).apply {
                setText(R.string.settings_capture_empty)
                setPadding(0, 12, 0, 12)
            })
            return
        }
        for (f in files) {
            val row = TextView(this).apply {
                text = getString(R.string.settings_capture_item, f.name, f.length() / 1024)
                setBackgroundResource(android.R.drawable.list_selector_background)
                setPadding(0, 24, 0, 24)
                setOnClickListener { shareCaptureFile(f) }
            }
            host.addView(row)
        }
    }

    /** 后台探测 su → 起 logcat 子进程（不可用 Toast 提示）。 */
    private fun startLogCapture(includeAll: Boolean) {
        captureStartRow?.isEnabled = false
        captureStatusRow?.setText(R.string.settings_capture_probing)
        val logsOff = !(frameworkPrefs()?.getBoolean(Prefs.KEY_ENABLE_LOGS, Prefs.DEFAULT_ENABLE_LOGS)
            ?: xmlPrefs.getBoolean(Prefs.KEY_ENABLE_LOGS, Prefs.DEFAULT_ENABLE_LOGS))
        Thread {
            val su = LogCapture.probeSu()
            val ok = su && LogCapture.start(applicationContext, includeAll)
            runOnUiThread {
                if (!su) Toast.makeText(this, R.string.settings_capture_no_root, Toast.LENGTH_LONG).show()
                else if (!ok) Toast.makeText(this, R.string.settings_capture_failed, Toast.LENGTH_SHORT).show()
                if (ok && logsOff) {
                    Toast.makeText(this, R.string.settings_capture_logs_off_hint, Toast.LENGTH_LONG).show()

                }
                refreshCaptureUi()
            }
        }.start()
    }

    /** 分享单个抓取文件（FileProvider content uri → 系统分享面板）。 */
    private fun shareCaptureFile(file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, getString(R.string.settings_share_log)))
        } catch (t: Throwable) {
            Toast.makeText(this, getString(R.string.settings_share_log_failed, t.message ?: "error"), Toast.LENGTH_SHORT).show()
        }
    }


    /** 关于：TG/GitHub 完整网址点击跳转浏览器，QQ/开发者点击复制。 */
    // ------------------------------------------------------------ 配置导入导出 ------------------------------------------------------------

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri -> uri?.let { exportConfig(it) } }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let { confirmImport(it) } }

    /** 配置分类：导出/导入两行按钮。 */
    private fun bindConfig(view: View) {
        view.findViewById<View>(R.id.configExportRow).setOnClickListener {
            exportLauncher.launch("liquid-glass-config.json")
        }
        view.findViewById<View>(R.id.configImportRow).setOnClickListener {
            importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
    }

    /** 导出框架侧全部配置键为 JSON；按值类型分四桶，避免回读时 int/float 类型歧义。 */
    private fun exportConfig(uri: Uri) {
        val prefs = frameworkPrefs()
        if (prefs == null) {
            Toast.makeText(this, R.string.config_framework_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        Thread {
            try {
                val floats = JSONObject()
                val ints = JSONObject()
                val bools = JSONObject()
                val strs = JSONObject()
                for ((k, v) in prefs.all) when (v) {
                    is Float -> floats.put(k, v.toDouble())
                    is Int -> ints.put(k, v)
                    is Boolean -> bools.put(k, v)
                    is String -> strs.put(k, v)
                    else -> {}
                }
                val root = JSONObject()
                    .put("format", "lg-config")
                    .put("version", 1)
                    .put("float", floats)
                    .put("int", ints)
                    .put("boolean", bools)
                    .put("string", strs)
                val count = floats.length() + ints.length() + bools.length() + strs.length()
                val out = contentResolver.openOutputStream(uri, "w")
                    ?: throw IllegalStateException("openOutputStream 返回 null")
                out.use { it.write(root.toString(2).toByteArray(Charsets.UTF_8)) }
                runOnUiThread {
                    Toast.makeText(this, getString(R.string.config_export_done, count), Toast.LENGTH_SHORT).show()
                }
            } catch (t: Throwable) {
                Lg.w(TAG, "export config failed", t)
                runOnUiThread {
                    Toast.makeText(this, getString(R.string.config_export_failed, t.message ?: "error"), Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    /** 读所选文件、校验格式与项数，弹覆盖确认框；确认后走 [applyImport]。 */
    private fun confirmImport(uri: Uri) {
        Thread {
            try {
                val text = contentResolver.openInputStream(uri)
                    ?.use { it.readBytes().toString(Charsets.UTF_8) }
                    ?: throw IllegalStateException("openInputStream 返回 null")
                val root = JSONObject(text)
                if (root.optString("format") != "lg-config") {
                    runOnUiThread {
                        Toast.makeText(this, R.string.config_import_invalid, Toast.LENGTH_SHORT).show()
                    }
                    return@Thread
                }
                val floats = root.optJSONObject("float") ?: JSONObject()
                val ints = root.optJSONObject("int") ?: JSONObject()
                val bools = root.optJSONObject("boolean") ?: JSONObject()
                val strs = root.optJSONObject("string") ?: JSONObject()
                val count = floats.length() + ints.length() + bools.length() + strs.length()
                if (count == 0) {
                    runOnUiThread {
                        Toast.makeText(this, R.string.config_import_no_items, Toast.LENGTH_SHORT).show()
                    }
                    return@Thread
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.config_import_confirm_title)
                        .setMessage(getString(R.string.config_import_confirm_message, count))
                        .setPositiveButton(R.string.config_import_confirm_ok) { _, _ ->
                            applyImport(floats, ints, bools, strs, count)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            } catch (t: Throwable) {
                Lg.w(TAG, "import config parse failed", t)
                runOnUiThread {
                    Toast.makeText(this, getString(R.string.config_import_failed, t.message ?: "error"), Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    /** 覆盖写入框架侧（四桶批量一次 apply），成功后刷新当前分类控件值。 */
    private fun applyImport(floats: JSONObject, ints: JSONObject, bools: JSONObject, strs: JSONObject, count: Int) {
        val prefs = frameworkPrefs()
        if (prefs == null) {
            Toast.makeText(this, R.string.config_framework_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val editor = prefs.edit()
            var it1 = floats.keys()
            while (it1.hasNext()) { val k = it1.next(); editor.putFloat(k, floats.getDouble(k).toFloat()) }
            var it2 = ints.keys()
            while (it2.hasNext()) { val k = it2.next(); editor.putInt(k, ints.getInt(k)) }
            var it3 = bools.keys()
            while (it3.hasNext()) { val k = it3.next(); editor.putBoolean(k, bools.getBoolean(k)) }
            var it4 = strs.keys()
            while (it4.hasNext()) { val k = it4.next(); editor.putString(k, strs.getString(k)) }
            editor.apply()
            bindCurrentPage()
            Toast.makeText(this, getString(R.string.config_import_done, count), Toast.LENGTH_SHORT).show()
        } catch (t: Throwable) {
            Lg.w(TAG, "import config apply failed", t)
            Toast.makeText(this, getString(R.string.config_import_failed, t.message ?: "error"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun bindAbout(view: View) {
        view.findViewById<View>(R.id.aboutOpenLegal).setOnClickListener { startActivity(Intent(this, LicenseActivity::class.java)) }
        view.findViewById<View>(R.id.aboutOpenSource).setOnClickListener {
            DreamUi.openLink(this, "https://github.com/V0idream/DreamGlass")
        }
    }

    private fun frameworkPrefs(): SharedPreferences? =
        App.serviceRef?.let { Prefs.remote(it) }

    /** 按框架侧存储（权威值）刷新总开关回显；刷新不触发监听器写入。 */
    private fun refreshMasterSwitch(switch: Switch, listener: CompoundButton.OnCheckedChangeListener) {
        switch.setOnCheckedChangeListener(null)
        switch.isChecked = masterEnabled()
        switch.setOnCheckedChangeListener(listener)
    }

    /** 读总开关：优先框架侧存储，回退本地 XML。 */
    private fun masterEnabled(): Boolean =
        frameworkPrefs()?.getBoolean(Prefs.KEY_MASTER, false)
            ?: xmlPrefs.getBoolean(Prefs.KEY_MASTER, false)

    /** 写总开关：写入框架侧存储（hook 端可读）；框架未就绪时排队等待就绪后再写。 */
    private fun writeMasterEnabled(checked: Boolean) {
        val framework = frameworkPrefs()
        if (framework != null) {
            Lg.i(TAG, "write master_enabled=$checked -> framework prefs")
            framework.edit().putBoolean(Prefs.KEY_MASTER, checked).apply()
            return
        }
        Lg.w(TAG, "framework service not ready yet, queue write master_enabled=$checked")
        val pending = object : App.ServiceStateListener {
            override fun onServiceStateChanged(service: XposedService?) {
                if (service != null) {
                    App.removeServiceStateListener(this)
                    Lg.i(TAG, "queued write master_enabled=$checked -> framework prefs")
                    Prefs.remote(service).edit().putBoolean(Prefs.KEY_MASTER, checked).apply()
                }
            }
        }
        App.addServiceStateListener(pending, true)
    }

    // ------------------------------------------------------------ 通用布尔开关 ------------------------------------------------------------

    /** 按框架侧存储（权威值）刷新布尔开关回显；刷新不触发监听器写入。 */
    private fun refreshBooleanSwitch(
        switch: Switch,
        listener: CompoundButton.OnCheckedChangeListener,
        key: String,
        default: Boolean,
    ) {
        switch.setOnCheckedChangeListener(null)
        switch.isChecked = frameworkPrefs()?.getBoolean(key, default) ?: xmlPrefs.getBoolean(key, default)
        switch.setOnCheckedChangeListener(listener)
    }

    /** 写布尔配置到框架侧存储（hook 端可读）；框架未就绪时排队等待就绪后再写。 */
    private fun writePrefBoolean(key: String, value: Boolean) {
        val framework = frameworkPrefs()
        if (framework != null) {
            Lg.i(TAG, "write $key=$value -> framework prefs")
            framework.edit().putBoolean(key, value).apply()
            return
        }
        Lg.w(TAG, "framework service not ready yet, queue write $key=$value")
        val pending = object : App.ServiceStateListener {
            override fun onServiceStateChanged(service: XposedService?) {
                if (service != null) {
                    App.removeServiceStateListener(this)
                    Lg.i(TAG, "queued write $key=$value -> framework prefs")
                    Prefs.remote(service).edit().putBoolean(key, value).apply()
                }
            }
        }
        App.addServiceStateListener(pending, true)
    }

    // ------------------------------------------------------------ 通用 String 写入（背景档位） ------------------------------------------------------------

    /** 写 String 配置到框架侧存储；框架未就绪时排队等待就绪后再写。 */
    private fun writePrefString(key: String, value: String) {
        val framework = frameworkPrefs()
        if (framework != null) {
            Lg.i(TAG, "write $key=$value -> framework prefs")
            framework.edit().putString(key, value).apply()
            return
        }
        Lg.w(TAG, "framework service not ready yet, queue write $key=$value")
        val pending = object : App.ServiceStateListener {
            override fun onServiceStateChanged(service: XposedService?) {
                if (service != null) {
                    App.removeServiceStateListener(this)
                    Lg.i(TAG, "queued write $key=$value -> framework prefs")
                    Prefs.remote(service).edit().putString(key, value).apply()
                }
            }
        }
        App.addServiceStateListener(pending, true)
    }

    // ------------------------------------------------------------ 液态玻璃材质滑杆 ------------------------------------------------------------

    /**
     * 绑定单个 float 材质滑杆（回显 + 拖动结束写 framework prefs）。
     *
     * @param onChanged [spec/89] 拖动中（含初始回显）实时回调当前值，用于喂效果预览；
     *                  **落盘仍只在 onStopTrackingTouch**，不改变配置写入时机。
     * @param presetParams 预设编辑态：该键在预设里有值显示预设值，否则显示全局值。
     * @param presetId 非空时拖动结束写进该预设的参数键，空时写全局键。
     */
    private fun bindFloatSeekBar(
        seek: SeekBar,
        valueText: TextView,
        key: String,
        default: Float,
        fromProgress: (Int) -> Float,
        toProgress: (Float) -> Int,
        format: (Float) -> String,
        onChanged: ((Float) -> Unit)? = null,
        presetParams: Map<String, Float>? = null,
        presetId: String? = null,
    ) {
        val current = presetParams?.get(key)
            ?: frameworkPrefs()?.getFloat(key, default)
            ?: xmlPrefs.getFloat(key, default)
        seek.isEnabled = presetId != IosGlassPreset.ID
        seek.progress = toProgress(current)
        val initial = fromProgress(seek.progress)
        valueText.text = format(initial)
        onChanged?.invoke(initial)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                val v = fromProgress(progress)
                valueText.text = format(v)
                onChanged?.invoke(v)
            }

            override fun onStartTrackingTouch(sb: SeekBar) {
            }

            override fun onStopTrackingTouch(sb: SeekBar) {
                val v = fromProgress(sb.progress)
                if (presetId != null) writeGlassPresetParam(presetId, key, v) else writePrefFloat(key, v)
            }
        })
    }

    /** 写 float 配置到框架侧存储（hook 端可读）；框架未就绪时排队等待就绪后再写。 */
    private fun writePrefFloat(key: String, value: Float) {
        val framework = frameworkPrefs()
        if (framework != null) {
            Lg.i(TAG, "write $key=$value -> framework prefs")
            framework.edit().putFloat(key, value).apply()
            return
        }
        Lg.w(TAG, "framework service not ready yet, queue write $key=$value")
        val pending = object : App.ServiceStateListener {
            override fun onServiceStateChanged(service: XposedService?) {
                if (service != null) {
                    App.removeServiceStateListener(this)
                    Lg.i(TAG, "queued write $key=$value -> framework prefs")
                    Prefs.remote(service).edit().putFloat(key, value).apply()
                }
            }
        }
        App.addServiceStateListener(pending, true)
    }

    // ------------------------------------------------------------ [2026-10-10] 框架服务死亡提示

    /** 本会话是否已弹过「服务断开」提示（防刷）。 */
    private var serviceLostNoticeShown = false

    /**
     * 框架 binder 死亡提示：LibXposed 的 binder 只在模块进程启动时注入一次，死后**无重连机制** ——
     * 此后设置页读全走 XML 兜底（显示旧值/默认值）、写全部进队列永远发不出（真机实测 2026-10-10：
     * 「总开关打开退出就变关 / 参数重开回旧值」）。唯一自愈 = 完全关闭设置页（杀进程）后重开。
     */
    private fun showServiceLostNotice() {
        if (serviceLostNoticeShown) return
        if (!::contentFrame.isInitialized) return
        serviceLostNoticeShown = true
        runOnUiThread {
            try {
                Snackbar.make(
                    contentFrame,
                    "配置服务已断开，当前修改不会生效。请从最近任务划掉本页后重新打开。",
                    Snackbar.LENGTH_LONG,
                ).show()
            } catch (ignored: Throwable) {
            }
        }
    }

    // ------------------------------------------------------------ 通用 int 滑杆 ------------------------------------------------------------

    /** 绑定单个 int 滑杆（0~max，回显 + 拖动结束写 framework prefs）。 */
    private fun bindIntSeekBar(
        seek: SeekBar,
        valueText: TextView,
        key: String,
        default: Int,
        max: Int,
        format: (Int) -> String,
    ) {
        seek.max = max
        // [2026-08-13 类型修复] int 配置兼容读（存量 Float → getInt 抛；readIntCompat 回退 getFloat）
        val current = frameworkPrefs()?.let { Prefs.readIntCompat(it, key, default) }
            ?: Prefs.readIntCompat(xmlPrefs, key, default)
        seek.progress = current.coerceIn(0, max)
        valueText.text = format(seek.progress)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                valueText.text = format(progress)
            }

            override fun onStartTrackingTouch(sb: SeekBar) {
            }

            override fun onStopTrackingTouch(sb: SeekBar) {
                writePrefInt(key, sb.progress)
            }
        })
    }

    /** 带步进/偏移的 int 滑杆（progress → value = progress*step + offset，反向 value → progress）。
     *  [2026-08-13 类型修复] 替代 bindFloatSeekBar 写 int 配置（原 Float 写入 → 读端 getInt ClassCastException）。 */
    private fun bindIntSeekBarStep(
        seek: SeekBar,
        valueText: TextView,
        key: String,
        default: Int,
        max: Int,
        step: Int,
        offset: Int,
        format: (Int) -> String,
    ) {
        seek.max = max
        // [2026-08-13 类型修复] int 配置兼容读（存量 Float → getInt 抛；readIntCompat 回退 getFloat）
        val current = frameworkPrefs()?.let { Prefs.readIntCompat(it, key, default) }
            ?: Prefs.readIntCompat(xmlPrefs, key, default)
        val progress = ((current - offset) / step).coerceIn(0, max)
        seek.progress = progress
        valueText.text = format(progress * step + offset)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                valueText.text = format(progress * step + offset)
            }

            override fun onStartTrackingTouch(sb: SeekBar) {
            }

            override fun onStopTrackingTouch(sb: SeekBar) {
                writePrefInt(key, sb.progress * step + offset)
            }
        })
    }

    /** 写 int 配置到框架侧存储（hook 端可读）；框架未就绪时排队等待就绪后再写。 */
    private fun writePrefInt(key: String, value: Int) {
        val framework = frameworkPrefs()
        if (framework != null) {
            Lg.i(TAG, "write $key=$value -> framework prefs")
            framework.edit().putInt(key, value).apply()
            return
        }
        Lg.w(TAG, "framework service not ready yet, queue write $key=$value")
        val pending = object : App.ServiceStateListener {
            override fun onServiceStateChanged(service: XposedService?) {
                if (service != null) {
                    App.removeServiceStateListener(this)
                    Lg.i(TAG, "queued write $key=$value -> framework prefs")
                    Prefs.remote(service).edit().putInt(key, value).apply()
                }
            }
        }
        App.addServiceStateListener(pending, true)
    }

    // ------------------------------------------------------------ 降采样 spinner ------------------------------------------------------------

    /** 降采样档位 spinner 回显 + 写入（0.25/0.5/0.75/1.0；先 setSelection 再挂监听，避免回显触发写入）。 */
    private fun bindScaleSpinner(view: View) {
        val spinner = view.findViewById<Spinner>(R.id.spinnerCaptureScale)
        val scales = listOf(0.25f, 0.5f, 0.75f, 1.0f)
        val labels = scales.map { getString(R.string.settings_capture_scale_value, it) }
        spinner.adapter = ArrayAdapter(
            this@SettingsActivity, android.R.layout.simple_spinner_item, labels
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        val current = frameworkPrefs()?.getFloat(Prefs.KEY_BG_CAPTURE_SCALE, Prefs.DEFAULT_BG_CAPTURE_SCALE)
            ?: xmlPrefs.getFloat(Prefs.KEY_BG_CAPTURE_SCALE, Prefs.DEFAULT_BG_CAPTURE_SCALE)
        val idx = scales.indexOfFirst { Math.abs(it - current) < 0.01f }.coerceAtLeast(0)
        spinner.setSelection(idx)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long,
            ) {
                writePrefFloat(Prefs.KEY_BG_CAPTURE_SCALE, scales[position])
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {
            }
        }
    }

    /** [spec/35] 遮罩下文字颜色 spinner 回显 + 写入（纯白/浅灰/灰 → ARGB int；先 setSelection 再挂监听，避免回显触发写入）。
     *  改动需重启 SystemUI 生效（hook 端 install 时读取并缓存）。 */
    private fun bindMaskTextColorSpinner(view: View) {
        val spinner = view.findViewById<Spinner>(R.id.spinnerMaskTextColor)
        val colors = listOf(
            0xFFFFFFFF.toInt(),   // 纯白
            0xFFE6E6E6.toInt(),   // 浅灰（90% 白）
            0xFFB3B3B3.toInt(),   // 灰（70% 白）
        )
        val labels = listOf(
            getString(R.string.settings_mask_text_color_white),
            getString(R.string.settings_mask_text_color_lightgray),
            getString(R.string.settings_mask_text_color_gray),
        )
        spinner.adapter = ArrayAdapter(
            this@SettingsActivity, android.R.layout.simple_spinner_item, labels
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        val current = frameworkPrefs()?.getInt(Prefs.KEY_MASK_TEXT_COLOR, Prefs.DEFAULT_MASK_TEXT_COLOR)
            ?: xmlPrefs.getInt(Prefs.KEY_MASK_TEXT_COLOR, Prefs.DEFAULT_MASK_TEXT_COLOR)
        val idx = colors.indexOfFirst { it == current }.coerceAtLeast(0)
        spinner.setSelection(idx)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long,
            ) {
                writePrefInt(Prefs.KEY_MASK_TEXT_COLOR, colors[position])
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {
            }
        }
    }

    companion object {
        private const val TAG = "LiquidGlassSettings"

        /** [spec/88] 单轮 inset settle 内 spacer 允许的最大连续调整次数（正常第 1 次就收敛）。 */
        private const val MAX_SPACER_ADJUST = 4

        /** [2026-09-17] 已「忽略此版本」的版本号（本地 XML 存储，不写框架侧——纯 UI 本地状态）。 */
        private const val XML_KEY_IGNORED_UPDATE = "ignored_update_version"
    }
}

// ============================================================ [spec/89] 材质参数页实时效果预览 ============================================================

/**
 * 「液态玻璃材质」参数页顶部的效果预览。
 *
 * 用与 hook 端**同一份 AGSL**（[LiquidGlassShader]）实时渲染一块示例玻璃：下面垫一张本 View 自绘的
 * 高对比背景样图（对角渐变 + 柔光色块 + 白色网格），样图做水平往复滚动 —— 折射环带、色散、内部模糊、
 * vibrancy、边缘高光都能在滚动中看出差别；网格线是观察折射扭曲的参照。
 *
 * 纯 UI 展示，与 hook 零耦合：
 * - 参数由 [SettingsActivity.bindMaterial] 从滑杆当前值经 `onChanged` 喂入，本类**不读不写 Prefs、
 *   不新增配置键**（视差 X/Y 不喂 —— 会把采样区移出预览框，见 doc/spec/89）；
 * - 背景样图是自己画的位图，不抓屏、不碰任何 hook 状态。
 *
 * 坐标约定（BlurDrawHook.kt 4017-4025 实证）：`main(coord)` 拿到的是 canvas 当前变换下的**本地坐标**，
 * 所以先 `canvas.translate(cardLeft, cardTop)` 再 `drawRoundRect(0,0,w,h)`，并把 `uViewport` 设成
 * 卡片自身尺寸 —— 几何中心正好落在 coord=(w/2,h/2)，`srcCoord` 也退化为 `srcRect.xy + coord` 1:1。
 *
 * 降级：API < 33（`RuntimeShader` 最低要求）或 AGSL 编译/下发失败时画一块半透明圆角，不崩、不留白。
 */
class LiquidGlassPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    /** 下列 12 项由 `bindFloatSeekBar(onChanged=...)` 实时喂入（见 [SettingsActivity.bindMaterial]）；
     *  折射区域**模式**由模式 Chip 组喂入（[refractionHeightMode]）。 */
    var compactOptics = Prefs.DEFAULT_COMPACT_OPTICS
    var grayBaseLuma = -1f
    var blurRadius = Prefs.DEFAULT_BLUR_RADIUS
    var vibrancy = Prefs.DEFAULT_VIBRANCY
    var highlightFalloff = Prefs.DEFAULT_HIGHLIGHT_FALLOFF
    /** [doc/spec/95] 折射区域·相对模式：refractionHeight = 短边 × 本值，默认 0.5 = 短边一半。 */
    var refractionHeightRatio = Prefs.DEFAULT_REFRACTION_HEIGHT_RATIO
    /** [doc/spec/96] 折射区域·模式：0=相对（短边比例）1=绝对（像素）。 */
    var refractionHeightMode = Prefs.DEFAULT_REFRACTION_HEIGHT_MODE
    /** [doc/spec/96] 折射区域·绝对模式像素值（仅 [refractionHeightMode]=1 时生效）。 */
    var refractionHeightPx = Prefs.DEFAULT_REFRACTION_HEIGHT_PX
    var refractionAmount = Prefs.DEFAULT_REFRACTION_AMOUNT
    var dispersion = Prefs.DEFAULT_DISPERSION
    var depth = Prefs.DEFAULT_DEPTH
    var highlight = Prefs.DEFAULT_HIGHLIGHT
    var highlightWidth = Prefs.DEFAULT_HIGHLIGHT_WIDTH
    var highlightFloor = Prefs.DEFAULT_HIGHLIGHT_FLOOR
    var highlightInnerAtt = Prefs.DEFAULT_HIGHLIGHT_INNER_ATT
    var innerGlow = Prefs.DEFAULT_INNER_GLOW
    var maskGlassDim = Prefs.DEFAULT_MASK_GLASS_DIM
    var lightAngle = Prefs.DEFAULT_LIGHT_ANGLE

    /** 参数变了由外部调 [refresh] 重绘；背景滚动则由 [onDraw] 自续帧驱动。 */
    fun refresh() = invalidate()

    private val density = resources.displayMetrics.density
    private val bgPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var shader: RuntimeShader? = null
    private var shaderBroken = false
    private val qualityBlur by lazy {
        ButtonBackdropWorker({ postInvalidateOnAnimation() }, { Lg.w("DreamGlass-preview", "F16 backdrop not ready; retain fallback", it) })
    }
    private var bg: Bitmap? = null
    private var bgLow: Bitmap? = null
    private var bgShader: BitmapShader? = null
    private var bgLowShader: BitmapShader? = null

    /** 背景样图横向取景偏移 px（0~[travel]）。 */
    private var scrollX = 0f

    /** 样图比视图宽出的滚动行程 px。 */
    private var travel = 0f

    private var startTimeMs = SystemClock.uptimeMillis()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        buildBackground(w, h)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, CORNER_RATIO * minOf(view.width, view.height))
            }
        }
        clipToOutline = true
        scrollX = 0f
        startTimeMs = SystemClock.uptimeMillis()
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width
        val h = height
        val backdrop = bg
        if (w > 0 && h > 0 && backdrop != null) {
            // 背景往复滚动：按系统时钟取相位，重复 invalidate 不会加速/变相
            if (travel > 0f) {
                val t = (SystemClock.uptimeMillis() - startTimeMs) / 1000.0
                scrollX = (travel * (0.5 - 0.5 * cos(2.0 * PI * t / SCROLL_PERIOD_SEC))).toFloat()
            }
            canvas.drawBitmap(backdrop, -scrollX, 0f, bgPaint)

            val pad = (CARD_PADDING_DP * density).toInt()
            val cw = w - pad * 2
            val ch = h - pad * 2
            if (cw > 0 && ch > 0) drawGlass(canvas, pad, cw, ch)
        }
        // 只在可见时续帧：切走/脱离窗口后链条自动断开，动画即停，无泄漏
        if (isShown && hasWindowFocus() && windowVisibility == View.VISIBLE) postInvalidateDelayed(FRAME_INTERVAL_MS)
    }

    override fun onWindowFocusChanged(hasWindowFocus:Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if(hasWindowFocus)postInvalidate()
    }
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE) postInvalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (bg == null && width > 0 && height > 0) buildBackground(width, height)
        postInvalidate()
    }

    override fun onDetachedFromWindow() {
        bgShader = null
        bgLowShader = null
        bg = null
        bgLow = null
        shader = null
        super.onDetachedFromWindow()
    }

    /** 渲染示例玻璃；shader 不可用时降级为半透明圆角。 */
    private fun drawGlass(canvas: Canvas, pad: Int, cw: Int, ch: Int) {
        val sh = ensureShader()
        val src = bgShader
        if (sh == null || src == null) {
            drawFallback(canvas, pad, cw, ch)
            return
        }
        val shortSide = minOf(cw, ch).toFloat()
        val cornerR = shortSide * CORNER_RATIO
        val cardLeft = pad.toFloat()
        val cardTop = pad.toFloat()
        val params = LiquidGlassShader.Params(
            viewportWidth = cw.toFloat(),
            viewportHeight = ch.toFloat(),
            cornerRadius = cornerR,
            blurRadius = blurRadius,
            // [doc/spec/95 + spec/96] 与 hook 端统一出口 Prefs.refractionHeightPx **同一恒等式**：
            // 相对 = 短边 × 短边比例（默认 0.5）；绝对 = 固定像素。预览与装机后的真实变化一致。
            refractionHeight = if (refractionHeightMode == Prefs.REFRACTION_HEIGHT_MODE_ABS) {
                refractionHeightPx
            } else {
                shortSide * refractionHeightRatio
            },
            refractionAmount = refractionAmount,
            depth = depth,
            dispersion = dispersion,
            highlight = highlight,
            highlightWidth = highlightWidth,
            highlightFalloff = highlightFalloff,
            highlightFloor = highlightFloor,
            highlightInnerAtt = highlightInnerAtt,
            innerGlow = innerGlow,
            vibrancy = vibrancy,
            lightAngleDegrees = lightAngle,
            parallaxX = 0f,
            parallaxY = 0f,
            surfacePolish = true,
            compactOptics = compactOptics,
            grayBaseLuma = grayBaseLuma,
        )
        // 卡片窗口在样图中的区域（bitmap 坐标）；AGSL 侧 srcCoord = srcRect.xy + coord/uViewport * srcRect.zw
        var srcRect = RectF(cardLeft + scrollX, cardTop, cardLeft + scrollX + cw, cardTop + ch)
        var qualityParams = params
        var qualitySource: Shader = src
        var qualityLow: Shader? = bgLowShader
        val raw = bg
        val sigma = ButtonBackdropBlur.materialSigma(blurRadius, true)
        val filtered = if (raw != null && sigma > 0f) qualityBlur.resolve(raw,
            RectF(0f, 0f, raw.width.toFloat(), raw.height.toFloat()), sigma) else null
        if (raw != null && filtered != null) {
            val sx = filtered.width.toFloat() / raw.width; val sy = filtered.height.toFloat() / raw.height
            srcRect = RectF(srcRect.left*sx, srcRect.top*sy, srcRect.right*sx, srcRect.bottom*sy)
            qualitySource = LiquidGlassShader.createSourceBitmapShader(filtered)
            qualityLow = qualitySource
            qualityParams = params.copy(sourcePreblurred = true)
        }
        val lowRect = if (filtered != null) srcRect else RectF(
            srcRect.left / LOW_SCALE, srcRect.top / LOW_SCALE,
            srcRect.right / LOW_SCALE, srcRect.bottom / LOW_SCALE,
        )
        try {
            LiquidGlassShader.setUniforms(
                sh, qualityParams, qualitySource, qualityLow,
                sourceRect = srcRect, lowResSourceRect = lowRect,
                maskAlpha = maskGlassDim,
            )
        } catch (t: Throwable) {
            shaderBroken = true
            Lg.e(TAG, "preview setUniforms failed, fallback", t)
            drawFallback(canvas, pad, cw, ch)
            return
        }
        glassPaint.shader = sh
        val save = canvas.save()
        try {
            // 与 hook 同一套坐标约定：先平移到卡片原点，再画本地 (0,0,w,h)
            canvas.translate(cardLeft, cardTop)
            canvas.drawRoundRect(0f, 0f, cw.toFloat(), ch.toFloat(), cornerR, cornerR, glassPaint)
        } finally {
            glassPaint.shader = null
            canvas.restoreToCount(save)
        }
    }

    /** 降级：不透明度约 1/8 的白圆角，起码能看出「这里是一块玻璃」。 */
    private fun drawFallback(canvas: Canvas, pad: Int, cw: Int, ch: Int) {
        val r = minOf(cw, ch) * CORNER_RATIO
        glassPaint.shader = null
        glassPaint.color = 0x32FFFFFF
        canvas.drawRoundRect(
            pad.toFloat(), pad.toFloat(), (pad + cw).toFloat(), (pad + ch).toFloat(),
            r, r, glassPaint,
        )
    }

    /** 懒编译 AGSL（只编一次）；失败后置 [shaderBroken]，后续直接走降级，不再反复抛。 */
    private fun ensureShader(): RuntimeShader? {
        shader?.let { return it }
        if (shaderBroken || Build.VERSION.SDK_INT < 33) return null
        return try {
            LiquidGlassShader.create().also { shader = it }
        } catch (t: Throwable) {
            shaderBroken = true
            Lg.e(TAG, "preview AGSL compile failed", t)
            null
        }
    }

    /** 程序生成背景样图：对角高饱和渐变 + 柔光色块 + 白色网格（网格用于观察折射扭曲）。 */
    private fun buildBackground(w: Int, h: Int) {
        travel = (w / 2).toFloat()
        val bw = (w + travel).toInt()
        val bmp = Bitmap.createBitmap(bw, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)

        val base = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, bw.toFloat(), h.toFloat(),
                intArrayOf(
                    0xFF1D4ED8.toInt(), 0xFFDB2777.toInt(),
                    0xFFF59E0B.toInt(), 0xFF059669.toInt(),
                ),
                null, Shader.TileMode.CLAMP,
            )
        }
        c.drawRect(0f, 0f, bw.toFloat(), h.toFloat(), base)

        val blobs = intArrayOf(
            0xFFFF3B7F.toInt(), 0xFF22D3EE.toInt(),
            0xFFEAB308.toInt(), 0xFFA78BFA.toInt(),
        )
        blobs.forEachIndexed { i, col ->
            val cx = bw * (i + 0.5f) / blobs.size
            val cy = h * (if (i % 2 == 0) 0.34f else 0.7f)
            val r = h * 0.45f
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(cx, cy, r, col, col and 0x00FFFFFF, Shader.TileMode.CLAMP)
            }
            c.drawCircle(cx, cy, r, p)
        }

        val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66FFFFFF
            strokeWidth = 2f
        }
        val step = (h * 0.25f).coerceAtLeast(8f)
        var x = step
        while (x < bw) {
            c.drawLine(x, 0f, x, h.toFloat(), grid)
            x += step
        }
        var y = step
        while (y < h) {
            c.drawLine(0f, y, bw.toFloat(), y, grid)
            y += step
        }

        bg = bmp
        bgLow = Bitmap.createScaledBitmap(
            bmp, (bw / 4).coerceAtLeast(1), (h / 4).coerceAtLeast(1), true
        )
        bgShader = LiquidGlassShader.createSourceBitmapShader(bmp)
        bgLowShader = bgLow?.let { LiquidGlassShader.createLowResSourceBitmapShader(it) }
    }

    private companion object {
        const val TAG = "LiquidGlassPreview"

        /** 背景往复滚动周期（秒）。 */
        const val SCROLL_PERIOD_SEC = 7.0

        /** 绘制帧间隔 ms（≈30fps，预览够用且省电）。 */
        const val FRAME_INTERVAL_MS = 33L

        /** 玻璃卡片四周留白 dp（露出原背景做前后对比）。 */
        const val CARD_PADDING_DP = 14f

        /** 预览圆角 = 短边 ×此比例（纯审美固定值，不接配置）。 */
        const val CORNER_RATIO = 0.3f

        /** uSourceLowRes 相对 uSource 的降采样比（与 hook 一致 1/4）。 */
        const val LOW_SCALE = 4f
    }
}
