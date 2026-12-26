package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.Animatable2
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import jp.nuits.echomuse.R

/**
 * Lightweight animated-WebP peek-a-boo view for Echo Show 5 (API 30+ native ImageDecoder + AnimatedImageDrawable).
 * Zero WebGL overhead. Supports tapping mid-peek to trigger a startled shy retreat.
 */
internal class MioPeekView(context: Context) : ImageView(context) {

    var isActive: Boolean = false
        private set

    private var retreating: Boolean = false
    private var currentEdge: PeekEdge = PeekEdge.LEFT
    private var animDrawable: AnimatedImageDrawable? = null
    private var finishCallback: (() -> Unit)? = null

    private val endCallback = object : Animatable2.AnimationCallback() {
        override fun onAnimationEnd(drawable: Drawable?) {
            post {
                if (animDrawable === drawable && !retreating) {
                    completeAndHide()
                }
            }
        }
    }

    init {
        visibility = View.GONE
        scaleType = ScaleType.FIT_END
        isClickable = true
        isFocusable = true
    }

    fun startPeek(edge: PeekEdge, onFinished: () -> Unit) {
        hideImmediately()
        currentEdge = edge
        finishCallback = onFinished
        retreating = false

        val decoded = try {
            val source = ImageDecoder.createSource(resources, R.drawable.mio_peek_wave)
            ImageDecoder.decodeDrawable(source) as? AnimatedImageDrawable
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to decode mio_peek_wave", e)
            null
        } ?: run {
            onFinished()
            return
        }

        decoded.repeatCount = 0
        decoded.registerAnimationCallback(endCallback)
        animDrawable = decoded
        isActive = true

        scaleX = if (edge == PeekEdge.LEFT) 1f else -1f
        translationX = 0f
        translationY = 0f
        rotation = 0f
        alpha = 1f
        colorFilter = null

        setImageDrawable(decoded)
        visibility = View.VISIBLE
        decoded.start()
    }

    fun triggerShyRetreat() {
        if (!isActive || retreating) return
        retreating = true
        animDrawable?.let {
            it.unregisterAnimationCallback(endCallback)
            it.stop()
        }
        animate().cancel()
        colorFilter = PorterDuffColorFilter(0x38FF5E8A, PorterDuff.Mode.SRC_ATOP)

        val tilt = if (currentEdge == PeekEdge.LEFT) -6f else 6f
        val offX = if (currentEdge == PeekEdge.LEFT) -width.toFloat().coerceAtLeast(348f) else width.toFloat().coerceAtLeast(348f)

        animate()
            .translationY(-14f)
            .rotation(tilt)
            .setDuration(130L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                if (!retreating) return@withEndAction
                animate()
                    .translationX(offX)
                    .translationY(0f)
                    .alpha(0.92f)
                    .setDuration(260L)
                    .setInterpolator(AccelerateInterpolator())
                    .withEndAction { completeAndHide() }
                    .start()
            }
            .start()
    }

    fun hideImmediately() {
        animate().cancel()
        animDrawable?.let {
            it.unregisterAnimationCallback(endCallback)
            it.stop()
        }
        animDrawable = null
        setImageDrawable(null)
        colorFilter = null
        translationX = 0f
        translationY = 0f
        rotation = 0f
        alpha = 1f
        visibility = View.GONE
        isActive = false
        retreating = false
        finishCallback = null
    }

    private fun completeAndHide() {
        val cb = finishCallback
        hideImmediately()
        cb?.invoke()
    }

    override fun onDetachedFromWindow() {
        hideImmediately()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val TAG = "MioPeekView"
    }
}
