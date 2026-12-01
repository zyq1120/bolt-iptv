package io.opentv.live.ui

import android.graphics.Bitmap
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.View
import android.widget.ImageView
import androidx.annotation.RequiresApi

/**
 * 液态玻璃背景：以当前频道的首帧作为背景，玻璃面板（半透明 + 高光 + 发丝描边）透出它。
 * - Android 12（API 31）及以上：背景层使用 RenderEffect 做真高斯模糊。
 * - Android 6–11（minSdk 23）：先缩小再放大得到近似模糊。
 */
object GlassBackdrop {

    private const val BLUR_RADIUS = 28f
    private const val SHRINK = 16

    /**
     * 显示 channelId 对应的首帧作为背景；没有首帧时隐藏背景，回落到 bg_main 渐变。
     * 切换时做淡入淡出，避免硬切。
     */
    fun show(backdrop: ImageView, scrim: View, channelId: String?) {
        val source = channelId?.let { PreviewStore.get(it) }
        if (source == null) {
            backdrop.animate().cancel()
            backdrop.setImageDrawable(null)
            backdrop.visibility = View.GONE
            scrim.visibility = View.GONE
            return
        }

        val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            applyRealBlur(backdrop)
            source
        } else {
            softBlur(source)
        }

        backdrop.visibility = View.VISIBLE
        scrim.visibility = View.VISIBLE
        backdrop.animate().cancel()
        backdrop.animate().alpha(0f).setDuration(120).withEndAction {
            backdrop.setImageBitmap(bitmap)
            backdrop.animate().alpha(1f).setDuration(280).start()
        }.start()
    }

    /** 真实模糊只在 API 31+ 可用，单独放在带注解的方法里，避免低版本误调用 */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun applyRealBlur(view: View) {
        view.setRenderEffect(
            RenderEffect.createBlurEffect(BLUR_RADIUS, BLUR_RADIUS, Shader.TileMode.CLAMP)
        )
    }

    /** 缩小到 1/16 再双线性放大，得到柔和的近似高斯模糊（所有系统版本可用） */
    private fun softBlur(source: Bitmap): Bitmap {
        val w = (source.width / SHRINK).coerceAtLeast(4)
        val h = (source.height / SHRINK).coerceAtLeast(4)
        val small = Bitmap.createScaledBitmap(source, w, h, true)
        return Bitmap.createScaledBitmap(small, source.width, source.height, true)
    }
}
