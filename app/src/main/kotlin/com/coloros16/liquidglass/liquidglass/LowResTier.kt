package com.coloros16.liquidglass.liquidglass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RectF
import com.coloros16.liquidglass.log.Lg
import java.lang.ref.WeakReference

/**
 * σ 分档降采样源四件套（SystemUI / Launcher 两 hook 各持独立进程实例，零状态串扰）：
 * [tierOf] σ→档位、[prebuild] 发布链逐级预构建、[tierShaderOf] 档位 shader、[divRectOf] 轻量折算。
 * 同一帧的档位一起发布。按位图实例匹配，避免旧帧和新帧混用。
 */
object LowResTier {

    private const val TAG = "LiquidGlass"

    /** prebuild 预构建日志门控（与 hook 进程「运行日志」开关同步）。 */
    @Volatile
    var logEnabled: Boolean = false

    private const val MAX_SLOTS = 4
    private class Chain(val source: WeakReference<Bitmap>, val quarter: Bitmap?,
        val eighth: Bitmap?, val sixteenth: Bitmap?)

    // Draws may still be consuming the previous frame while the capture thread publishes the next.
    @Volatile private var chains = emptyList<Chain>()

    /** 档位降采样 shader + 折算后的低分辨率 srcRect。 */
    data class Result(
        val shader: BitmapShader,
        val lowResSrcRect: RectF,
    )

    /**
     * σ_viewport（=0.807×blurRadius，视口 px）三档降采样源选择（texel = 2×tier 视口 px，抓屏 0.5 scale）。
     * 金发姑娘带：texel ∈ [0.83σ, 1.33σ] 且 tap 间距 ≤0.7 纹理 px——texel 偏细则核在纹理空间过窄
     * （亚 texel 文字笔画残留小点），偏粗则 tap 间距 ≥1（晶格点阵）。
     * /4 texel=8vp：σ<10；/8 texel=16vp：10≤σ<20；/16 texel=32vp：σ≥20。
     */
    fun tierOf(sigmaViewport: Float): Int = when {
        sigmaViewport < 10f -> 4
        sigmaViewport < 20f -> 8
        else -> 16
    }

    /** 按档位取预构建缓存（源实例不匹配或未预构建 → null，调用方回退现状源）。 */
    fun tierBitmapOf(source: Bitmap, tier: Int): Bitmap? {
        val chain = chains.firstOrNull { it.source.get() === source } ?: return null
        return when (tier) {
            4 -> chain.quarter
            8 -> chain.eighth
            16 -> chain.sixteenth
            else -> null
        }
    }

    /** 档位 shader：取预构建位图 → BitmapShader + srcRect ÷ 实际缩放比折算（无写死比例）。 */
    fun tierShaderOf(source: Bitmap, srcRect: RectF, tier: Int): Result? {
        val low = tierBitmapOf(source, tier) ?: return null
        return try {
            val scaleX = source.width.toFloat() / low.width
            val scaleY = source.height.toFloat() / low.height
            Result(
                shader = LiquidGlassShader.sharedSourceBitmapShader(low),
                lowResSrcRect = RectF(
                    srcRect.left / scaleX,
                    srcRect.top / scaleY,
                    srcRect.right / scaleX,
                    srcRect.bottom / scaleY,
                ),
            )
        } catch (t: Throwable) {
            Lg.e(TAG, "render: tierShaderOf failed tier=$tier", t)
            null
        }
    }

    /** 已绑档位时按当前 srcRect 折算低分辨率 rect（轻量 uniform 分支用；缓存 miss → null）。 */
    fun divRectOf(source: Bitmap, srcRect: RectF, tier: Int): RectF? {
        val low = tierBitmapOf(source, tier) ?: return null
        val scaleX = source.width.toFloat() / low.width
        val scaleY = source.height.toFloat() / low.height
        return RectF(srcRect.left / scaleX, srcRect.top / scaleY, srcRect.right / scaleX, srcRect.bottom / scaleY)
    }

    /**
     * 发布链预构建三档降采样源：逐级 1/2 降采样（等效 mipmap 区域平均），
     * step==2 存 /4、step==3 存 /8、step==4 存 /16；中间产物回收，档位产物入缓存不回收
     * （可能仍被已绑 shader 引用）。挂 worker/抓屏线程，渲染线程只取引用零缩放。
     * 同一 source 已预构建过则直接返回（壁纸平移等只换 region 的路径零重算）。
     */
    fun prebuild(source: Bitmap) {
        try {
            if (chains.any { it.source.get() === source }) return
            var cur = source
            var step = 0
            var quarter: Bitmap? = null
            var eight: Bitmap? = null
            while (step < 4) {
                val nw = (cur.width / 2).coerceAtLeast(1)
                val nh = (cur.height / 2).coerceAtLeast(1)
                if (nw >= cur.width && nh >= cur.height) break
                val next = Bitmap.createScaledBitmap(cur, nw, nh, true)
                if (cur !== source && cur !== quarter && cur !== eight && next !== cur) cur.recycle()
                cur = next
                step++
                if (step == 2) quarter = cur
                if (step == 3) eight = cur
            }
            val sixteenth = cur.takeIf { step >= 4 }
            val chain = Chain(WeakReference(source), quarter, eight, sixteenth)
            synchronized(this) {
                if (chains.any { it.source.get() === source }) return
                chains = listOf(chain) + chains.take(MAX_SLOTS - 1)
            }
            if (logEnabled) {
                Lg.i(
                    TAG,
                    "render: lowRes chain prebuilt " +
                        "/4=${quarter?.width}x${quarter?.height} " +
                        "/8=${eight?.width}x${eight?.height} " +
                        "/16=${sixteenth?.let { "${it.width}x${it.height}" } ?: "skip"} " +
                        "(src ${source.width}x${source.height})"
                )
            }
        } catch (t: Throwable) {
            Lg.e(TAG, "render: lowRes prebuild failed", t)
        }
    }

    /** 全部档位缓存清空（省电切换等状态复位用）。 */
    @Synchronized
    fun clear() {
        chains = emptyList()
    }
}
