package com.meshtrx.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import com.meshtrx.app.R

/**
 * A custom PTT button with an animation of expanding circles during TX/RX.
 * States: IDLE (green), TX (red + circles), RX (blue + pulse), VOX (green with the VOX label)
 */
class PttButtonView @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null
) : View(ctx, attrs) {

    enum class State { IDLE, TX, RX, VOX_IDLE, VOX_TX, SENDING }

    var state: State = State.IDLE
        set(value) { field = value; invalidate() }

    var rmsLevel: Float = 0f  // 0.0 - 1.0, for the circle animation
        set(value) { field = value.coerceIn(0f, 1f); invalidate() }

    var label: String = "TALK"
    var subLabel: String = "hold"

    /** How many seconds of speech are left; null — no countdown. Drawn right on
     *  the button: the person must see that the transmission is about to stop by itself. */
    var secondsLeft: Int? = null
        set(value) { field = value; invalidate() }

    private val paintRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
    private val paintInner = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val paintInnerBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f }
    private val paintText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val paintWave = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f }
    private val paintShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val paintGloss = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glossRect = RectF()

    /** A lighter (k > 1) or darker (k < 1) color — for the button's 3D look. */
    private fun shade(c: Int, k: Float): Int {
        fun ch(v: Int) = (v * k).toInt().coerceIn(0, 255)
        return Color.argb(Color.alpha(c), ch(Color.red(c)), ch(Color.green(c)), ch(Color.blue(c)))
    }

    // Waves (expanding circles)
    private data class Wave(var radius: Float, var alpha: Int, var startTime: Long)
    private val waves = mutableListOf<Wave>()
    private var lastWaveTime = 0L

    // Pulse animator for continuous animation
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 16 // ~60fps
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { updateWaves(); invalidate() }
    }

    init {
        animator.start()
    }

    private fun updateWaves() {
        val now = System.currentTimeMillis()

        // Add new waves during TX/VOX_TX based on RMS
        if ((state == State.TX || state == State.VOX_TX) && rmsLevel > 0.05f) {
            val interval = (300 - (rmsLevel * 200)).toLong().coerceAtLeast(80)
            if (now - lastWaveTime > interval) {
                waves.add(Wave(0f, (rmsLevel * 200).toInt().coerceIn(40, 200), now))
                lastWaveTime = now
            }
        }

        // Update the waves
        val maxRadius = width / 2f * 1.5f
        val iterator = waves.iterator()
        while (iterator.hasNext()) {
            val w = iterator.next()
            val age = now - w.startTime
            val progress = age / 1500f // 1.5 s wave lifetime
            w.radius = progress * maxRadius
            w.alpha = ((1f - progress) * w.alpha).toInt().coerceAtLeast(0)
            if (progress > 1f) iterator.remove()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val outerR = minOf(cx, cy) - 4f
        val innerR = outerR - 8f

        // Colors by state
        val (bgColor, borderColor, ringColor, textColor, mainLabel, subLbl, waveColor) = when (state) {
            // At rest the button is the main accent: yellow (ochre in "Khaki") with a dark label
            State.IDLE -> Scheme(Colors.accent, Colors.accent, Colors.bgBorder, Colors.onAccent, resources.getString(R.string.ptt_talk), resources.getString(R.string.ptt_hold), 0)
            State.TX -> Scheme(Colors.redTxBg, Colors.redTxBorder, Colors.redBorder, Colors.redTx, resources.getString(R.string.ptt_transmit), resources.getString(R.string.ptt_release), Colors.redTx)
            State.RX -> Scheme(Color.parseColor("#0a2a4a"), Colors.blueBorder, Color.parseColor("#1a3a6b"), Colors.blueAccent, resources.getString(R.string.ptt_receive), "", Colors.blueAccent)
            State.VOX_IDLE -> Scheme(Colors.accent, Colors.accent, Colors.bgBorder, Colors.onAccent, "VOX", resources.getString(R.string.ptt_vox_auto), 0)
            State.VOX_TX -> Scheme(Colors.redTxBg, Colors.redTxBorder, Colors.redBorder, Colors.redTx, "VOX TX", "", Colors.redTx)
            State.SENDING -> Scheme(Colors.textDim, Color.parseColor("#777777"), Colors.textDim, Colors.text2, resources.getString(R.string.ptt_sending), "", 0)
        }

        // Waves (behind the button)
        if (waveColor != 0) {
            for (w in waves) {
                paintWave.color = waveColor
                paintWave.alpha = w.alpha
                canvas.drawCircle(cx, cy, outerR + w.radius, paintWave)
            }
        }

        // Outer ring
        paintRing.color = ringColor
        canvas.drawCircle(cx, cy, outerR, paintRing)

        // Inner circle — a "glass" button: a dark rim, a light disc
        // with a thin light border and an oval highlight at the top
        val d = resources.displayMetrics.density
        paintShadow.shader = RadialGradient(cx, cy + 5f * d, innerR + 9f * d,
            intArrayOf(0x55000000, 0x00000000), floatArrayOf(0.85f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy + 5f * d, innerR + 9f * d, paintShadow)
        // rim: lighter at the top, darker at the bottom
        paintInner.shader = LinearGradient(cx, cy - innerR, cx, cy + innerR,
            shade(bgColor, 1.02f), shade(bgColor, 0.70f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, innerR, paintInner)
        // disc: light center, the main color toward the edge
        val discR = innerR * 0.88f
        paintInner.shader = RadialGradient(cx, cy + discR * 0.25f, discR * 1.05f,
            shade(bgColor, 1.10f), shade(bgColor, 0.92f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, discR, paintInner)
        paintInner.shader = null
        // thin light border of the disc
        val lc = shade(bgColor, 1.35f)
        paintInnerBorder.color = Color.argb(170, Color.red(lc), Color.green(lc), Color.blue(lc))
        paintInnerBorder.strokeWidth = 1.5f * d
        canvas.drawCircle(cx, cy, discR, paintInnerBorder)
        // highlight — an oval in the upper part, brighter at the top, fading downward
        val gTop = cy - discR * 0.92f; val gBot = cy - discR * 0.22f
        paintGloss.shader = LinearGradient(cx, gTop, cx, gBot,
            0x70FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        glossRect.set(cx - discR * 0.62f, gTop, cx + discR * 0.62f, gBot)
        canvas.drawOval(glossRect, paintGloss)

        // Text
        paintText.color = textColor
        paintText.textSize = 17f * resources.displayMetrics.density
        paintText.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        canvas.drawText(mainLabel, cx, cy + 6f, paintText)

        // The countdown in large type under the label — instead of the usual hint
        val left = secondsLeft
        if (left != null && (state == State.TX || state == State.VOX_TX)) {
            paintText.textSize = 22f * resources.displayMetrics.density
            paintText.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            paintText.color = if (left <= 3) Colors.amberAccent else textColor
            canvas.drawText("$left", cx, cy + 34f * resources.displayMetrics.density, paintText)
            return
        }

        if (subLbl.isNotEmpty()) {
            paintText.textSize = 11f * resources.displayMetrics.density
            paintText.typeface = Typeface.DEFAULT
            val subColor = when (state) {
                State.IDLE, State.VOX_IDLE -> Colors.onAccent
                State.TX, State.VOX_TX -> Colors.redBorder
                State.RX -> Color.parseColor("#1a3a6b")
                State.SENDING -> Colors.textDim
            }
            paintText.color = subColor
            canvas.drawText(subLbl, cx, cy + 28f * resources.displayMetrics.density / 2f, paintText)
        }
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    private data class Scheme(
        val bg: Int, val border: Int, val ring: Int,
        val text: Int, val label: String, val sub: String,
        val wave: Int
    )
}
