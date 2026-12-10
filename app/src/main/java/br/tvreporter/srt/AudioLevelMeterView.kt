package br.tvreporter.srt

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.max

/**
 * Medidor de áudio no estilo das câmeras Blackmagic: dois canais horizontais em dBFS,
 * escala de -60 a 0, verde/amarelo/vermelho, queda suave e marcador de pico.
 * (O microfone é mono, então os dois canais mostram o mesmo sinal.)
 */
class AudioLevelMeterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var muted = false
        set(value) { field = value; invalidate() }

    private val floor = AudioLevelMonitor.FLOOR_DB
    private val scale = listOf(0, -6, -12, -18, -24, -36, -48)
    private val releaseDbPerSecond = 24f
    private val holdMillis = 1500L

    private var shownDb = floor
    private var peakDb = floor
    private var peakTime = 0L
    private var lastTime = SystemClock.uptimeMillis()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 255, 255, 255)
        textAlign = Paint.Align.RIGHT
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val density = resources.displayMetrics.density

    fun setLevelDb(db: Float) {
        val now = SystemClock.uptimeMillis()
        val dt = (now - lastTime).coerceAtMost(500) / 1000f
        lastTime = now
        shownDb = max(db, shownDb - releaseDbPerSecond * dt).coerceIn(floor, 0f)
        if (db >= peakDb) {
            peakDb = db
            peakTime = now
        } else if (now - peakTime > holdMillis) {
            peakDb = max(shownDb, peakDb - releaseDbPerSecond * dt)
        }
        invalidate()
    }

    private fun yFor(db: Float, top: Float, bottom: Float): Float =
        bottom - (db - floor) / (0f - floor) * (bottom - top)

    private fun colorFor(db: Float): Int = when {
        db >= -6f -> Color.rgb(244, 67, 54)
        db >= -18f -> Color.rgb(255, 193, 7)
        else -> Color.rgb(76, 217, 100)
    }

    private fun xFor(db: Float, left: Float, right: Float): Float =
        left + (db - floor) / (0f - floor) * (right - left)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val labelWidth = 12 * density
        val scaleHeight = 12 * density
        val left = labelWidth
        val right = width - 6 * density
        val barHeight = 9 * density
        val gap = 5 * density
        textPaint.textSize = 9 * density

        // Escala em cima
        textPaint.textAlign = Paint.Align.CENTER
        for (mark in scale) {
            val x = xFor(mark.toFloat(), left, right)
            canvas.drawText(mark.toString(), x, 9 * density, textPaint)
            paint.color = Color.argb(70, 255, 255, 255)
            canvas.drawRect(x - 0.5f * density, scaleHeight, x + 0.5f * density, scaleHeight + 2 * (barHeight + gap), paint)
        }

        for (channel in 0..1) {
            val top = scaleHeight + gap / 2 + channel * (barHeight + gap)
            val bottom = top + barHeight

            textPaint.textAlign = Paint.Align.LEFT
            canvas.drawText((channel + 1).toString(), 0f, bottom - 1 * density, textPaint)

            paint.color = Color.argb(90, 255, 255, 255)
            canvas.drawRect(left, top, right, bottom, paint)

            // Preenchimento em faixas de 1 dB, com a cor de cada faixa
            var db = floor
            while (db < shownDb) {
                val next = minOf(db + 1f, shownDb)
                paint.color = colorFor(db)
                canvas.drawRect(xFor(db, left, right), top, xFor(next, left, right), bottom, paint)
                db = next
            }

            // Marcador de pico
            if (peakDb > floor + 1) {
                val x = xFor(peakDb, left, right)
                paint.color = colorFor(peakDb)
                canvas.drawRect(x - 1.5f * density, top, x + 1.5f * density, bottom, paint)
            }
        }

        if (muted) {
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.color = Color.rgb(244, 67, 54)
            textPaint.textSize = 12 * density
            canvas.drawText("MUTE", (left + right) / 2, scaleHeight + barHeight + gap + 4 * density, textPaint)
            textPaint.color = Color.argb(200, 255, 255, 255)
        }
        textPaint.textAlign = Paint.Align.RIGHT
    }
}
