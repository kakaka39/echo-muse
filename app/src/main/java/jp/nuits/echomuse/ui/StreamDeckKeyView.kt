package jp.nuits.echomuse.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.roundToInt

/**
 * Flat matte-black Stream Deck key view: icon-only, steady border,
 * press depression, and icon-preserving pulse confirmation on success.
 */
class StreamDeckKeyView(
    context: Context,
    iconDrawable: Drawable?,
    description: String = "",
    private val tintWhite: Boolean = true,
) : View(context) {
    private val isEmptySlot = iconDrawable == null

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val keyRect = RectF()
    private val keyClipPath = Path()
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val icon: Drawable? = iconDrawable?.mutate()?.apply {
        if (tintWhite) setTint(Color.WHITE)
    }

    private var pressedVisual = false
    private var pulseFraction = 0f
    private var pulseAnimator: ValueAnimator? = null

    init {
        isClickable = !isEmptySlot
        isFocusable = !isEmptySlot
        if (description.isNotEmpty()) {
            contentDescription = description
        }
    }

    fun flashSuccess() {
        if (isEmptySlot) return
        pulseAnimator?.cancel()
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f, 0f).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                pulseFraction = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        keyRect.set(1f, 1f, w - 1f, h - 1f)
        keyClipPath.rewind()
        keyClipPath.addRoundRect(keyRect, CORNER_RADIUS, CORNER_RADIUS, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        if (isEmptySlot) {
            fillPaint.color = 0xFF111216.toInt()
            canvas.drawRoundRect(keyRect, CORNER_RADIUS, CORNER_RADIUS, fillPaint)
            strokePaint.color = 0xFF1F2127.toInt()
            canvas.drawRoundRect(keyRect, CORNER_RADIUS, CORNER_RADIUS, strokePaint)
            return
        }

        if (!tintWhite) {
            fillPaint.color = 0xFF1A1B1F.toInt()
            canvas.drawRoundRect(keyRect, CORNER_RADIUS, CORNER_RADIUS, fillPaint)

            canvas.save()
            canvas.clipPath(keyClipPath)
            if (pulseFraction > 0f) {
                val scale = 1f + 0.08f * pulseFraction
                canvas.scale(scale, scale, width / 2f, height / 2f)
            }
            icon?.setBounds(0, 0, width, height)
            icon?.draw(canvas)
            canvas.restore()

            if (pressedVisual || pulseFraction > 0f) {
                canvas.save()
                canvas.clipPath(keyClipPath)
                if (pressedVisual) {
                    scrimPaint.color = 0x28000000
                    canvas.drawRect(keyRect, scrimPaint)
                }
                if (pulseFraction > 0f) {
                    scrimPaint.color = Color.argb((pulseFraction * 45f).roundToInt(), 255, 255, 255)
                    canvas.drawRect(keyRect, scrimPaint)
                }
                canvas.restore()
            }

            strokePaint.color = 0xFF2A2C33.toInt()
            canvas.drawRoundRect(keyRect, CORNER_RADIUS, CORNER_RADIUS, strokePaint)
            return
        }

        fillPaint.color = when {
            pressedVisual -> 0xFF26282F.toInt()
            pulseFraction > 0f -> blendColor(0xFF1A1B1F.toInt(), 0xFF2E323C.toInt(), pulseFraction)
            else -> 0xFF1A1B1F.toInt()
        }
        canvas.drawRoundRect(keyRect, CORNER_RADIUS, CORNER_RADIUS, fillPaint)

        strokePaint.color = 0xFF2A2C33.toInt()
        canvas.drawRoundRect(keyRect, CORNER_RADIUS, CORNER_RADIUS, strokePaint)

        val iconSize = (54f * (1f + 0.14f * pulseFraction)).roundToInt()
        val l = ((width - iconSize) / 2f).roundToInt()
        val t = ((height - iconSize) / 2f).roundToInt()
        icon?.setBounds(l, t, l + iconSize, t + iconSize)
        icon?.draw(canvas)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isEmptySlot) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressedVisual = true
                invalidate()
                animate().cancel()
                animate().scaleX(0.94f).scaleY(0.94f).setDuration(50L).start()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pressedVisual = false
                invalidate()
                animate().cancel()
                animate().scaleX(1f).scaleY(1f).setDuration(90L).start()
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        super.onDetachedFromWindow()
    }

    private fun blendColor(a: Int, b: Int, ratio: Float): Int {
        val inv = 1f - ratio
        val r = (Color.red(a) * inv + Color.red(b) * ratio).roundToInt().coerceIn(0, 255)
        val g = (Color.green(a) * inv + Color.green(b) * ratio).roundToInt().coerceIn(0, 255)
        val bl = (Color.blue(a) * inv + Color.blue(b) * ratio).roundToInt().coerceIn(0, 255)
        return Color.rgb(r, g, bl)
    }

    companion object {
        private const val CORNER_RADIUS = 18f
    }
}
