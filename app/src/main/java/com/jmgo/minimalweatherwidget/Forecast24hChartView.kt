package com.jmgo.minimalweatherwidget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Gráfico ligero nativo de las próximas 24 horas:
 * curva suave de temperatura + barras azules de precipitación (l/m²).
 */
class Forecast24hChartView(context: Context) : View(context) {

    data class HourPoint(
        val hourLabel: String,
        val tempC: Float,
        val rainMm: Float
    )

    private var points: List<HourPoint> = emptyList()

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2E8F0")
        strokeWidth = dp(1f)
    }

    private val tempLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DD6B20")
        strokeWidth = dp(2.4f)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val tempFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val pointDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DD6B20")
        style = Paint.Style.FILL
    }

    private val pointDotBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val rainBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#63B3ED")
        style = Paint.Style.FILL
    }

    private val rainLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1D4ED8")
        textSize = dp(9.5f)
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    private val tempLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2D3748")
        textSize = dp(10.5f)
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    private val axisTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#718096")
        textSize = dp(10f)
        textAlign = Paint.Align.CENTER
    }

    private val barRect = RectF()
    private val linePath = Path()
    private val fillPath = Path()
    private var lastShaderTop = -1f
    private var lastShaderBottom = -1f

    fun setData(newPoints: List<HourPoint>) {
        points = newPoints.take(24)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val desiredH = dp(148f).roundToInt()
        setMeasuredDimension(w, resolveSize(desiredH, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (points.size < 2) return

        val padLeft = dp(16f)
        val padRight = dp(16f)
        val padTop = dp(24f)
        val padBottom = dp(22f)

        val chartW = (width - padLeft - padRight).coerceAtLeast(1f)
        val chartH = (height - padTop - padBottom).coerceAtLeast(1f)
        val bottomY = padTop + chartH

        // Líneas horizontales suaves
        canvas.drawLine(padLeft, padTop, padLeft + chartW, padTop, gridPaint)
        canvas.drawLine(padLeft, padTop + chartH * 0.5f, padLeft + chartW, padTop + chartH * 0.5f, gridPaint)
        canvas.drawLine(padLeft, bottomY, padLeft + chartW, bottomY, gridPaint)

        val minT = points.minOf { it.tempC }
        val maxT = points.maxOf { it.tempC }
        val rangeT = max(2f, maxT - minT)
        val maxRain = max(2f, points.maxOf { it.rainMm })
        val stepX = chartW / (points.size - 1).toFloat()

        // 1. Barras de lluvia en el tercio inferior
        val barWidth = (stepX * 0.58f).coerceIn(dp(4f), dp(14f))
        val rainMaxHeight = chartH * 0.42f
        for (i in points.indices) {
            val r = points[i].rainMm
            if (r > 0f) {
                val cx = padLeft + i * stepX
                val bh = ((r / maxRain) * rainMaxHeight).coerceAtLeast(dp(4f))
                barRect.set(cx - barWidth / 2f, bottomY - bh, cx + barWidth / 2f, bottomY)
                canvas.drawRoundRect(barRect, dp(3f), dp(3f), rainBarPaint)
            }
        }

        // 2. Curva suave de temperatura + degradado inferior
        val xs = FloatArray(points.size)
        val ys = FloatArray(points.size)
        for (i in points.indices) {
            xs[i] = padLeft + i * stepX
            val norm = (points[i].tempC - minT) / rangeT
            ys[i] = bottomY - dp(6f) - norm * (chartH - dp(14f))
        }

        linePath.reset()
        linePath.moveTo(xs[0], ys[0])
        for (i in 0 until points.size - 1) {
            val midX = (xs[i] + xs[i + 1]) * 0.5f
            linePath.cubicTo(midX, ys[i], midX, ys[i + 1], xs[i + 1], ys[i + 1])
        }

        fillPath.reset()
        fillPath.addPath(linePath)
        fillPath.lineTo(xs.last(), bottomY)
        fillPath.lineTo(xs.first(), bottomY)
        fillPath.close()

        if (lastShaderTop != padTop || lastShaderBottom != bottomY) {
            lastShaderTop = padTop
            lastShaderBottom = bottomY
            tempFillPaint.shader = LinearGradient(
                0f, padTop, 0f, bottomY,
                Color.parseColor("#44F6AD55"),
                Color.parseColor("#05F6AD55"),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(fillPath, tempFillPaint)
        canvas.drawPath(linePath, tempLinePaint)

        // 3. Puntos destacados: actual (0), máxima y mínima
        val maxIdx = points.indices.maxByOrNull { points[it].tempC } ?: 0
        val minIdx = points.indices.minByOrNull { points[it].tempC } ?: 0
        val keyIndices = linkedSetOf(0, maxIdx, minIdx)
        for (idx in keyIndices) {
            val cx = xs[idx]
            val cy = ys[idx]
            canvas.drawCircle(cx, cy, dp(4.5f), pointDotBorderPaint)
            canvas.drawCircle(cx, cy, dp(3.2f), pointDotPaint)

            val label = "${points[idx].tempC.roundToInt()}°"
            val labelY = if (idx == minIdx && idx != maxIdx) {
                min(bottomY - dp(4f), cy + dp(14f))
            } else {
                max(dp(13f), cy - dp(8f))
            }
            val safeX = cx.coerceIn(padLeft + dp(10f), width - padRight - dp(10f))
            canvas.drawText(label, safeX, labelY, tempLabelPaint)
        }

        // Etiqueta lluvia máxima si llueve
        val maxRainIdx = points.indices.maxByOrNull { points[it].rainMm } ?: -1
        if (maxRainIdx >= 0 && points[maxRainIdx].rainMm >= 0.1f) {
            val r = points[maxRainIdx].rainMm
            val rText = if (r >= 10f) "${r.roundToInt()}l" else String.format(java.util.Locale.US, "%.1fl", r)
            val rx = xs[maxRainIdx].coerceIn(padLeft + dp(14f), width - padRight - dp(14f))
            val bh = ((r / maxRain) * rainMaxHeight).coerceAtLeast(dp(4f))
            canvas.drawText("☂$rText", rx, bottomY - bh - dp(3f), rainLabelPaint)
        }

        // 4. Etiquetas del eje X (cada ~4 horas)
        val tickStep = max(1, points.size / 6)
        for (i in points.indices step tickStep) {
            val tx = xs[i].coerceIn(padLeft + dp(10f), width - padRight - dp(10f))
            canvas.drawText(points[i].hourLabel, tx, height - dp(5f), axisTextPaint)
        }
    }
}
