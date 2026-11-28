package com.example.wbaccount

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

class AuroraDrawable : Drawable() {
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = android.content.res.Resources.getSystem().displayMetrics.density

    override fun draw(canvas: Canvas) {
        val width = bounds.width().toFloat()
        val height = bounds.height().toFloat()
        if (width <= 0f || height <= 0f) return

        backgroundPaint.shader = LinearGradient(
            0f, 0f, width, height,
            Color.rgb(245, 248, 252), Color.rgb(226, 237, 250),
            Shader.TileMode.CLAMP
        )
        backgroundPaint.style = Paint.Style.FILL
        canvas.drawRect(bounds, backgroundPaint)

        blobPaint.maskFilter = BlurMaskFilter(dp(70f), BlurMaskFilter.Blur.NORMAL)
        val size = minOf(width, height)
        drawBlob(canvas, width * 0.12f, height * 0.02f, size * 0.42f, Color.argb(105, 96, 165, 250))
        drawBlob(canvas, width * 0.88f, height * 0.18f, size * 0.38f, Color.argb(85, 45, 212, 191))
        drawBlob(canvas, width * 0.28f, height * 0.62f, size * 0.46f, Color.argb(70, 129, 140, 248))
        drawBlob(canvas, width * 0.92f, height * 0.82f, size * 0.40f, Color.argb(65, 244, 114, 182))
        blobPaint.maskFilter = null
    }

    private fun drawBlob(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int) {
        blobPaint.shader = RadialGradient(cx, cy, radius, color, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, radius, blobPaint)
    }

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private fun dp(value: Float): Float = value * density
}

class GlassDrawable(private val selected: Boolean = false) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = android.content.res.Resources.getSystem().displayMetrics.density

    override fun draw(canvas: Canvas) {
        val rect = RectF(bounds)
        if (rect.width() <= 0f || rect.height() <= 0f) return
        val radius = minOf(rect.width(), rect.height()) * 0.08f

        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.maskFilter = BlurMaskFilter(dp(10f), BlurMaskFilter.Blur.NORMAL)
        paint.color = Color.argb(if (selected) 90 else 52, 87, 133, 222)
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.maskFilter = null

        val top = Color.argb(if (selected) 222 else 190, 255, 255, 255)
        val bottom = Color.argb(if (selected) 178 else 132, 231, 240, 252)
        paint.shader = LinearGradient(
            rect.left, rect.top, rect.left, rect.bottom,
            top, bottom, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radius, radius, paint)

        val inset = RectF(rect.left + dp(1f), rect.top + dp(1f), rect.right - dp(1f), rect.bottom - dp(1f))
        paint.shader = LinearGradient(
            inset.left, inset.top, inset.right, inset.bottom,
            Color.argb(96, 255, 255, 255), Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(inset, radius, radius, paint)

        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1f)
        paint.color = Color.argb(if (selected) 210 else 130, 255, 255, 255)
        canvas.drawRoundRect(inset, radius, radius, paint)
        paint.style = Paint.Style.FILL
    }

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private fun dp(value: Float): Float = value * density
}
