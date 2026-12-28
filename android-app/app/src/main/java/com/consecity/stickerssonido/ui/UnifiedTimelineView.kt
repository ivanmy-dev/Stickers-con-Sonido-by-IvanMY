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
import kotlin.math.roundToInt

/** Línea de tiempo unificada con rango de recorte [startSec..endSec] y aguja de reproducción. */
class UnifiedTimelineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val d = resources.displayMetrics.density

    private val trackBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2F2F2F")
        style = Paint.Style.FILL
    }
    private val rangePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#7C7C72")
        style = Paint.Style.FILL
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F5F5DC")
        style = Paint.Style.FILL
    }
    private val playheadLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#028C2D")
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * d
        strokeCap = Paint.Cap.ROUND
    }
    private val playheadKnobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#028C2D")
        style = Paint.Style.FILL
    }
    private val playheadKnobBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F5F5DC")
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * d
    }

    var totalDurationSec: Float = 10f
        private set
    var startSec: Float = 0f
        private set
    var endSec: Float = 6f
        private set
    var playheadSec: Float = 0f
        private set

    var onRangeChanged: ((start: Float, end: Float, activeThumb: Int, fromUser: Boolean) -> Unit)? = null
    var onPlayheadChanged: ((sec: Float, fromUser: Boolean) -> Unit)? = null
    var onScrubStart: (() -> Unit)? = null
    var onScrubStop: ((wasPlayhead: Boolean, targetSec: Float) -> Unit)? = null

    private enum class DragTarget { NONE, START, END, PLAYHEAD }
    private var dragTarget = DragTarget.NONE

    private val horizPad = 14f * d
    private val trackHeight = 10f * d
    private val handleWidth = 4.5f * d
    private val handleHeight = 26f * d
    private val knobRadius = 6.5f * d
    private val hitSlop = 22f * d
    private val minRangeSec = 0.5f
    private val maxRangeSec = 60f

    private val trackRect = RectF()
    private val activeRect = RectF()
    private val startHandleRect = RectF()
    private val endHandleRect = RectF()

    fun configure(totalSec: Float, start: Float, end: Float, playhead: Float = start) {
        totalDurationSec = max(1f, totalSec)
        val s = start.coerceIn(0f, max(0f, totalDurationSec - minRangeSec))
        val e = end.coerceIn(s + minRangeSec, min(totalDurationSec, s + maxRangeSec))
        startSec = roundTenth(s)
        endSec = roundTenth(e)
        playheadSec = playhead.coerceIn(0f, totalDurationSec)
        invalidate()
    }

    fun setRange(start: Float, end: Float, notify: Boolean = false) {
        val s = roundTenth(start.coerceIn(0f, max(0f, totalDurationSec - minRangeSec)))
        val e = roundTenth(end.coerceIn(s + minRangeSec, min(totalDurationSec, s + maxRangeSec)))
        startSec = s
        endSec = e
        invalidate()
        if (notify) onRangeChanged?.invoke(startSec, endSec, 0, false)
    }

    fun setPlayhead(sec: Float) {
        playheadSec = sec.coerceIn(0f, totalDurationSec)
        invalidate()
    }

    private fun secToX(sec: Float): Float {
        val usable = max(1f, width - horizPad * 2f)
        val frac = (sec / totalDurationSec).coerceIn(0f, 1f)
        return horizPad + frac * usable
    }

    private fun xToSec(x: Float): Float {
        val usable = max(1f, width - horizPad * 2f)
        val frac = ((x - horizPad) / usable).coerceIn(0f, 1f)
        return roundTenth(frac * totalDurationSec)
    }

    private fun roundTenth(v: Float): Float = (v * 10f).roundToInt() / 10f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        val cy = height * 0.56f
        val left = horizPad
        val right = width - horizPad

        trackRect.set(left, cy - trackHeight / 2f, right, cy + trackHeight / 2f)
        canvas.drawRoundRect(trackRect, trackHeight / 2f, trackHeight / 2f, trackBgPaint)

        val sx = secToX(startSec)
        val ex = secToX(endSec)
        activeRect.set(sx, cy - trackHeight / 2f, ex, cy + trackHeight / 2f)
        canvas.drawRoundRect(activeRect, trackHeight / 2f, trackHeight / 2f, rangePaint)

        startHandleRect.set(sx - handleWidth / 2f, cy - handleHeight / 2f, sx + handleWidth / 2f, cy + handleHeight / 2f)
        endHandleRect.set(ex - handleWidth / 2f, cy - handleHeight / 2f, ex + handleWidth / 2f, cy + handleHeight / 2f)
        canvas.drawRoundRect(startHandleRect, handleWidth / 2f, handleWidth / 2f, handlePaint)
        canvas.drawRoundRect(endHandleRect, handleWidth / 2f, handleWidth / 2f, handlePaint)

        val px = secToX(playheadSec)
        val knobY = cy - handleHeight / 2f - 4f * d
        val lineBottom = cy + handleHeight / 2f + 2f * d
        canvas.drawLine(px, knobY + knobRadius, px, lineBottom, playheadLinePaint)
        canvas.drawCircle(px, knobY, knobRadius, playheadKnobPaint)
        canvas.drawCircle(px, knobY, knobRadius, playheadKnobBorderPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || width <= 0) return false
        val x = event.x
        val y = event.y

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragTarget = pickTarget(x, y)
                parent?.requestDisallowInterceptTouchEvent(true)
                onScrubStart?.invoke()
                if (dragTarget == DragTarget.PLAYHEAD) {
                    updatePlayheadFromTouch(x)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                when (dragTarget) {
                    DragTarget.PLAYHEAD -> updatePlayheadFromTouch(x)
                    DragTarget.START -> updateStartFromTouch(x)
                    DragTarget.END -> updateEndFromTouch(x)
                    DragTarget.NONE -> Unit
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val target = dragTarget
                dragTarget = DragTarget.NONE
                parent?.requestDisallowInterceptTouchEvent(false)
                val sec = when (target) {
                    DragTarget.START -> startSec
                    DragTarget.END -> endSec
                    DragTarget.PLAYHEAD, DragTarget.NONE -> playheadSec
                }
                onScrubStop?.invoke(target == DragTarget.PLAYHEAD, sec)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun pickTarget(x: Float, y: Float): DragTarget {
        val sx = secToX(startSec)
        val ex = secToX(endSec)
        val px = secToX(playheadSec)
        val cy = height * 0.56f

        val dPlay = abs(x - px)
        val dStart = abs(x - sx)
        val dEnd = abs(x - ex)

        if (y < cy - handleHeight * 0.3f && dPlay <= hitSlop * 1.2f) {
            return DragTarget.PLAYHEAD
        }
        if (dPlay <= hitSlop && dPlay <= dStart && dPlay <= dEnd) {
            return DragTarget.PLAYHEAD
        }
        if (dStart <= hitSlop && dStart <= dEnd) {
            return DragTarget.START
        }
        if (dEnd <= hitSlop) {
            return DragTarget.END
        }
        return DragTarget.PLAYHEAD
    }

    private fun updatePlayheadFromTouch(x: Float) {
        playheadSec = xToSec(x)
        invalidate()
        onPlayheadChanged?.invoke(playheadSec, true)
    }

    private fun updateStartFromTouch(x: Float) {
        var s = xToSec(x).coerceIn(0f, max(0f, endSec - minRangeSec))
        var e = endSec
        if (e - s > maxRangeSec) {
            e = roundTenth(min(totalDurationSec, s + maxRangeSec))
        }
        startSec = s
        endSec = e
        invalidate()
        onRangeChanged?.invoke(startSec, endSec, 0, true)
    }

    private fun updateEndFromTouch(x: Float) {
        var e = xToSec(x).coerceIn(min(totalDurationSec, startSec + minRangeSec), totalDurationSec)
        var s = startSec
        if (e - s > maxRangeSec) {
            s = roundTenth(max(0f, e - maxRangeSec))
        }
        startSec = s
        endSec = e
        invalidate()
        onRangeChanged?.invoke(startSec, endSec, 1, true)
    }
}
