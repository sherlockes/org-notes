package es.tejelonsos.orgnotes

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import kotlin.math.min

/**
 * Iconos flat monocromos dibujados como vectores en código: mismo trazo
 * (1,8 sobre una rejilla de 24), extremos redondeados y un solo color,
 * para sustituir los emojis de colores de la barra de nota y de la
 * toolbar del editor.
 */
enum class FlatIcon {
    NOTE, PENCIL, INFO, SAVE, WRENCH, TOC, CODE, TASK, GLOBE, LINK
}

class FlatIconDrawable(
    private val icon: FlatIcon,
    color: Int,
    private val sizePx: Int
) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        this.color = color
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }

    override fun getIntrinsicWidth(): Int = sizePx
    override fun getIntrinsicHeight(): Int = sizePx

    override fun draw(canvas: Canvas) {
        val b = bounds
        val side = min(b.width(), b.height()).toFloat()
        if (side <= 0f) return
        val scale = side / 24f
        paint.strokeWidth = 1.8f * scale
        canvas.save()
        canvas.translate(
            b.left + (b.width() - side) / 2f,
            b.top + (b.height() - side) / 2f
        )
        canvas.scale(scale, scale)
        drawIcon(canvas)
        canvas.restore()
    }

    private fun line(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float) =
        canvas.drawLine(x1, y1, x2, y2, paint)

    private fun path(canvas: Canvas, close: Boolean = false, build: Path.() -> Unit) {
        val p = Path()
        p.build()
        if (close) p.close()
        canvas.drawPath(p, paint)
    }

    private fun drawIcon(canvas: Canvas) {
        when (icon) {
            FlatIcon.NOTE -> {
                // Hoja con esquina doblada y dos líneas de texto.
                path(canvas) {
                    moveTo(6f, 3.5f); lineTo(14.5f, 3.5f); lineTo(18.5f, 7.5f)
                    lineTo(18.5f, 20.5f); lineTo(6f, 20.5f); close()
                }
                path(canvas) {
                    moveTo(14.5f, 3.5f); lineTo(14.5f, 7.5f); lineTo(18.5f, 7.5f)
                }
                line(canvas, 9f, 12f, 15.5f, 12f)
                line(canvas, 9f, 15.5f, 13.5f, 15.5f)
            }
            FlatIcon.PENCIL -> {
                // Lápiz diagonal con punta.
                path(canvas) {
                    moveTo(16.8f, 4.2f); lineTo(19.8f, 7.2f); lineTo(9.5f, 17.5f)
                    lineTo(5.2f, 18.8f); lineTo(6.5f, 14.5f); close()
                }
                line(canvas, 14.8f, 6.2f, 17.8f, 9.2f)
            }
            FlatIcon.INFO -> {
                canvas.drawCircle(12f, 12f, 8.5f, paint)
                line(canvas, 12f, 11f, 12f, 16f)
                canvas.drawCircle(12f, 7.8f, 1.1f, fillPaint)
            }
            FlatIcon.SAVE -> {
                // Disquete.
                path(canvas) {
                    moveTo(5f, 4f); lineTo(16.5f, 4f); lineTo(19f, 6.5f)
                    lineTo(19f, 20f); lineTo(5f, 20f); close()
                }
                path(canvas) {
                    moveTo(8f, 4f); lineTo(8f, 9f); lineTo(15.5f, 9f); lineTo(15.5f, 4f)
                }
                canvas.drawRect(RectF(8.5f, 13.5f, 15.5f, 20f), paint)
            }
            FlatIcon.WRENCH -> {
                // Llave inglesa: boca abierta y mango diagonal.
                path(canvas) {
                    arcTo(RectF(4.5f, 4f, 13.5f, 13f), 55f, 250f)
                }
                line(canvas, 11.8f, 11.8f, 19.5f, 19.5f)
                line(canvas, 17.2f, 21f, 21f, 17.2f)
            }
            FlatIcon.TOC -> {
                // Lista con puntos.
                for ((y, x2) in listOf(6f to 19f, 12f to 19f, 18f to 15f)) {
                    canvas.drawCircle(5.5f, y, 1.1f, fillPaint)
                    line(canvas, 9f, y, x2, y)
                }
            }
            FlatIcon.CODE -> {
                path(canvas) { moveTo(8.5f, 7f); lineTo(4f, 12f); lineTo(8.5f, 17f) }
                path(canvas) { moveTo(15.5f, 7f); lineTo(20f, 12f); lineTo(15.5f, 17f) }
                line(canvas, 13.5f, 5f, 10.5f, 19f)
            }
            FlatIcon.TASK -> {
                canvas.drawRoundRect(RectF(4.5f, 4.5f, 19.5f, 19.5f), 2.5f, 2.5f, paint)
                path(canvas) {
                    moveTo(8f, 12.5f); lineTo(11f, 15.5f); lineTo(16.5f, 8.5f)
                }
            }
            FlatIcon.GLOBE -> {
                canvas.drawCircle(12f, 12f, 8.5f, paint)
                canvas.drawOval(RectF(8f, 3.5f, 16f, 20.5f), paint)
                line(canvas, 3.8f, 12f, 20.2f, 12f)
            }
            FlatIcon.LINK -> {
                // Dos eslabones diagonales.
                path(canvas) {
                    arcTo(RectF(3.5f, 10.5f, 13.5f, 20.5f), 45f, 270f)
                }
                path(canvas) {
                    arcTo(RectF(10.5f, 3.5f, 20.5f, 13.5f), 225f, 270f)
                }
                line(canvas, 9f, 15f, 15f, 9f)
            }
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        fillPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        fillPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Botón de icono flat para la barra de nota: icono centrado y, si es un
 * desplegable, un chevron ▾/▴ monocromo a la derecha. El fondo lo pone
 * quien lo crea (acento o gris), igual en lector y editor.
 */
class FlatIconButton(
    context: Context,
    private val icon: FlatIcon,
    private val iconColor: Int,
    private val withChevron: Boolean = false
) : View(context) {

    var expanded: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = iconColor
    }

    init {
        isClickable = true
        isFocusable = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val iconSize = (18f * density).toInt()
        val chevronSpace = if (withChevron) (11f * density).toInt() else 0
        val left = (width - chevronSpace - iconSize) / 2
        val top = (height - iconSize) / 2
        val drawable = FlatIconDrawable(icon, iconColor, iconSize)
        drawable.setBounds(left, top, left + iconSize, top + iconSize)
        drawable.draw(canvas)
        if (withChevron) {
            val cx = left + iconSize + 5.5f * density
            val cy = height / 2f
            val w = 3.2f * density
            val h = 2f * density
            chevronPaint.strokeWidth = 1.6f * density
            val p = Path()
            if (expanded) {
                p.moveTo(cx - w, cy + h); p.lineTo(cx, cy - h); p.lineTo(cx + w, cy + h)
            } else {
                p.moveTo(cx - w, cy - h); p.lineTo(cx, cy + h); p.lineTo(cx + w, cy - h)
            }
            canvas.drawPath(p, chevronPaint)
        }
    }
}
