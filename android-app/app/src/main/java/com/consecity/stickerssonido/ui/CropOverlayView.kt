package com.consecity.stickerssonido.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class NormalizedCropRect(
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float
)

/** Overlay interactivo 1:1 para mover o redimensionar el área de recorte sobre el video. */
class CropOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val maskPaint = Paint().apply {
        color = Color.argb(145, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CFCFC2")
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 2f
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(95, 245, 245, 220)
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 0.8f
    }
    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F5F5DC")
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 3.5f
        strokeCap = Paint.Cap.ROUND
    }

    private val videoBounds = RectF()
    private val cropBox = RectF()
    private var videoW = 0
    private var videoH = 0

    private enum class DragMode { NONE, MOVE, TL, TR, BL, BR }
    private var dragMode = DragMode.NONE
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    private val handleRadiusPx = resources.displayMetrics.density * 24f
    private val minSidePx = resources.displayMetrics.density * 56f

    var onCropChanged: (() -> Unit)? = null

    fun setVideoAspect(width: Int, height: Int, resetBox: Boolean = true) {
        videoW = width.coerceAtLeast(1)
        videoH = height.coerceAtLeast(1)
        recomputeVideoBounds()
        if (resetBox || cropBox.isEmpty) {
            resetCrop()
        } else {
            clampCropBox()
            invalidate()
        }
    }

    fun resetCrop() {
        recomputeVideoBounds()
        if (videoBounds.isEmpty) return
        val side = min(videoBounds.width(), videoBounds.height())
        val cx = videoBounds.centerX()
        val cy = videoBounds.centerY()
        cropBox.set(cx - side / 2f, cy - side / 2f, cx + side / 2f, cy + side / 2f)
        invalidate()
        onCropChanged?.invoke()
    }

    fun getNormalizedCropRect(): NormalizedCropRect? {
        if (videoBounds.width() <= 1f || videoBounds.height() <= 1f || cropBox.isEmpty) return null
        val nx = ((cropBox.left - videoBounds.left) / videoBounds.width()).coerceIn(0f, 1f)
        val ny = ((cropBox.top - videoBounds.top) / videoBounds.height()).coerceIn(0f, 1f)
        val nw = (cropBox.width() / videoBounds.width()).coerceIn(0.05f, 1f - nx)
        val nh = (cropBox.height() / videoBounds.height()).coerceIn(0.05f, 1f - ny)
        return NormalizedCropRect(nx, ny, nw, nh)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recomputeVideoBounds()
        if (cropBox.isEmpty) {
            resetCrop()
        } else {
            clampCropBox()
        }
    }

    private fun recomputeVideoBounds() {
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return
        if (videoW <= 0 || videoH <= 0) {
            videoBounds.set(0f, 0f, vw, vh)
            return
        }
        val scale = min(vw / videoW.toFloat(), vh / videoH.toFloat())
        val dw = videoW * scale
        val dh = videoH * scale
        val left = (vw - dw) / 2f
        val top = (vh - dh) / 2f
        videoBounds.set(left, top, left + dw, top + dh)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (cropBox.isEmpty || videoBounds.isEmpty) return

        canvas.drawRect(0f, 0f, width.toFloat(), cropBox.top, maskPaint)
        canvas.drawRect(0f, cropBox.bottom, width.toFloat(), height.toFloat(), maskPaint)
        canvas.drawRect(0f, cropBox.top, cropBox.left, cropBox.bottom, maskPaint)
        canvas.drawRect(cropBox.right, cropBox.top, width.toFloat(), cropBox.bottom, maskPaint)

        val thirdW = cropBox.width() / 3f
        val thirdH = cropBox.height() / 3f
        for (i in 1..2) {
            canvas.drawLine(
                cropBox.left + thirdW * i, cropBox.top,
                cropBox.left + thirdW * i, cropBox.bottom, gridPaint
            )
            canvas.drawLine(
                cropBox.left, cropBox.top + thirdH * i,
                cropBox.right, cropBox.top + thirdH * i, gridPaint
            )
        }

        canvas.drawRect(cropBox, borderPaint)

        val len = min(resources.displayMetrics.density * 16f, cropBox.width() * 0.25f)
        canvas.drawLine(cropBox.left, cropBox.top, cropBox.left + len, cropBox.top, cornerPaint)
        canvas.drawLine(cropBox.left, cropBox.top, cropBox.left, cropBox.top + len, cornerPaint)
        canvas.drawLine(cropBox.right - len, cropBox.top, cropBox.right, cropBox.top, cornerPaint)
        canvas.drawLine(cropBox.right, cropBox.top, cropBox.right, cropBox.top + len, cornerPaint)
        canvas.drawLine(cropBox.left, cropBox.bottom - len, cropBox.left, cropBox.bottom, cornerPaint)
        canvas.drawLine(cropBox.left, cropBox.bottom, cropBox.left + len, cropBox.bottom, cornerPaint)
        canvas.drawLine(cropBox.right - len, cropBox.bottom, cropBox.right, cropBox.bottom, cornerPaint)
        canvas.drawLine(cropBox.right, cropBox.bottom - len, cropBox.right, cropBox.bottom, cornerPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || cropBox.isEmpty) return false
        val x = event.x
        val y = event.y

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragMode = detectDragMode(x, y)
                if (dragMode == DragMode.NONE) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                lastTouchX = x
                lastTouchY = y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragMode == DragMode.NONE) return false
                val dx = x - lastTouchX
                val dy = y - lastTouchY
                lastTouchX = x
                lastTouchY = y
                applyDelta(dx, dy)
                invalidate()
                onCropChanged?.invoke()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragMode = DragMode.NONE
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun detectDragMode(x: Float, y: Float): DragMode {
        fun near(px: Float, py: Float) = abs(x - px) <= handleRadiusPx && abs(y - py) <= handleRadiusPx
        return when {
            near(cropBox.left, cropBox.top) -> DragMode.TL
            near(cropBox.right, cropBox.top) -> DragMode.TR
            near(cropBox.left, cropBox.bottom) -> DragMode.BL
            near(cropBox.right, cropBox.bottom) -> DragMode.BR
            cropBox.contains(x, y) -> DragMode.MOVE
            else -> DragMode.NONE
        }
    }

    private fun applyDelta(dx: Float, dy: Float) {
        val maxSide = min(videoBounds.width(), videoBounds.height())
        val minSide = min(minSidePx, maxSide)

        when (dragMode) {
            DragMode.MOVE -> {
                val nx = (cropBox.left + dx).coerceIn(videoBounds.left, videoBounds.right - cropBox.width())
                val ny = (cropBox.top + dy).coerceIn(videoBounds.top, videoBounds.bottom - cropBox.height())
                cropBox.offsetTo(nx, ny)
            }
            DragMode.TL -> {
                val anchorX = cropBox.right
                val anchorY = cropBox.bottom
                val delta = if (abs(dx) >= abs(dy)) dx else dy
                val newSide = (cropBox.width() - delta)
                    .coerceIn(minSide, min(anchorX - videoBounds.left, anchorY - videoBounds.top))
                cropBox.set(anchorX - newSide, anchorY - newSide, anchorX, anchorY)
            }
            DragMode.TR -> {
                val anchorX = cropBox.left
                val anchorY = cropBox.bottom
                val delta = if (abs(dx) >= abs(dy)) dx else -dy
                val newSide = (cropBox.width() + delta)
                    .coerceIn(minSide, min(videoBounds.right - anchorX, anchorY - videoBounds.top))
                cropBox.set(anchorX, anchorY - newSide, anchorX + newSide, anchorY)
            }
            DragMode.BL -> {
                val anchorX = cropBox.right
                val anchorY = cropBox.top
                val delta = if (abs(dx) >= abs(dy)) -dx else dy
                val newSide = (cropBox.width() + delta)
                    .coerceIn(minSide, min(anchorX - videoBounds.left, videoBounds.bottom - anchorY))
                cropBox.set(anchorX - newSide, anchorY, anchorX, anchorY + newSide)
            }
            DragMode.BR -> {
                val anchorX = cropBox.left
                val anchorY = cropBox.top
                val delta = if (abs(dx) >= abs(dy)) dx else dy
                val newSide = (cropBox.width() + delta)
                    .coerceIn(minSide, min(videoBounds.right - anchorX, videoBounds.bottom - anchorY))
                cropBox.set(anchorX, anchorY, anchorX + newSide, anchorY + newSide)
            }
            DragMode.NONE -> Unit
        }
    }

    private fun clampCropBox() {
        if (videoBounds.isEmpty) return
        val maxSide = min(videoBounds.width(), videoBounds.height())
        val side = cropBox.width().coerceIn(min(minSidePx, maxSide), maxSide)
        val left = cropBox.left.coerceIn(videoBounds.left, videoBounds.right - side)
        val top = cropBox.top.coerceIn(videoBounds.top, videoBounds.bottom - side)
        cropBox.set(left, top, left + side, top + side)
    }
}
