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
 * Iconos flat monocromos dibujados como vectores en código, para
 * sustituir los emojis de colores de la barra de nota y de la toolbar
 * del editor. Formas simples y trazo grueso (2,4 sobre una rejilla de
 * 24) con rellenos donde ayudan: a 18-22dp en el móvil los detalles
 * finos se empastaban y no se distinguía la función (v0.4.6).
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
        paint.strokeWidth = 2.4f * scale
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

    private fun fillPath(canvas: Canvas, build: Path.() -> Unit) {
        val p = Path()
        p.build()
        p.close()
        canvas.drawPath(p, fillPaint)
    }

    private fun drawIcon(canvas: Canvas) {
        when (icon) {
            FlatIcon.NOTE -> {
                // Hoja con esquina doblada, sin líneas de texto.
                path(canvas) {
                    moveTo(6f, 3f); lineTo(14.5f, 3f); lineTo(19f, 7.5f)
                    lineTo(19f, 21f); lineTo(6f, 21f); close()
                }
                fillPath(canvas) {
                    moveTo(14.5f, 3f); lineTo(14.5f, 7.5f); lineTo(19f, 7.5f)
                }
            }
            FlatIcon.PENCIL -> {
                // Lápiz diagonal relleno con la punta recortada en blanco
                // óptico: silueta maciza, se lee de un vistazo.
                fillPath(canvas) {
                    moveTo(17.2f, 3.4f); lineTo(20.6f, 6.8f); lineTo(10f, 17.4f)
                    lineTo(4.6f, 19.4f); lineTo(6.6f, 14f)
                }
            }
            FlatIcon.INFO -> {
                canvas.drawCircle(12f, 12f, 9f, paint)
                canvas.drawCircle(12f, 7.6f, 1.5f, fillPaint)
                line(canvas, 12f, 11.2f, 12f, 16.6f)
            }
            FlatIcon.SAVE -> {
                // Disquete: contorno, ventana superior y etiqueta macizas.
                path(canvas) {
                    moveTo(4.5f, 3.5f); lineTo(16.5f, 3.5f); lineTo(19.5f, 6.5f)
                    lineTo(19.5f, 20.5f); lineTo(4.5f, 20.5f); close()
                }
                canvas.drawRect(RectF(8f, 3.5f, 15f, 9f), fillPaint)
                canvas.drawRect(RectF(7.5f, 14f, 16.5f, 20.5f), fillPaint)
            }
            FlatIcon.WRENCH -> {
                // Llave inglesa: boca abierta gruesa y mango macizo.
                path(canvas) {
                    arcTo(RectF(3.5f, 3f, 14f, 13.5f), 50f, 260f)
                }
                val w = paint.strokeWidth
                paint.strokeWidth = w * 1.7f
                line(canvas, 11.5f, 11.5f, 19.5f, 19.5f)
                paint.strokeWidth = w
            }
            FlatIcon.TOC -> {
                // Lista con puntos macizos.
                for ((y, x2) in listOf(5.5f to 20f, 12f to 20f, 18.5f to 15f)) {
                    canvas.drawCircle(5f, y, 1.6f, fillPaint)
                    line(canvas, 9.5f, y, x2, y)
                }
            }
            FlatIcon.CODE -> {
                path(canvas) { moveTo(9f, 5.5f); lineTo(3.5f, 12f); lineTo(9f, 18.5f) }
                path(canvas) { moveTo(15f, 5.5f); lineTo(20.5f, 12f); lineTo(15f, 18.5f) }
            }
            FlatIcon.TASK -> {
                canvas.drawRoundRect(RectF(4f, 4f, 20f, 20f), 3f, 3f, paint)
                path(canvas) {
                    moveTo(7.8f, 12.6f); lineTo(10.8f, 15.8f); lineTo(16.6f, 8.2f)
                }
            }
            FlatIcon.GLOBE -> {
                canvas.drawCircle(12f, 12f, 9f, paint)
                line(canvas, 3.2f, 12f, 20.8f, 12f)
                val w = paint.strokeWidth
                paint.strokeWidth = w * 0.75f
                canvas.drawOval(RectF(7.8f, 3.2f, 16.2f, 20.8f), paint)
                paint.strokeWidth = w
            }
            FlatIcon.LINK -> {
                // Dos eslabones gruesos unidos por la diagonal.
                path(canvas) {
                    arcTo(RectF(2.8f, 10.8f, 13.2f, 21.2f), 45f, 270f)
                }
                path(canvas) {
                    arcTo(RectF(10.8f, 2.8f, 21.2f, 13.2f), 225f, 270f)
                }
                line(canvas, 8.8f, 15.2f, 15.2f, 8.8f)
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
        val iconSize = (22f * density).toInt()
        val chevronSpace = if (withChevron) (10f * density).toInt() else 0
        val left = (width - chevronSpace - iconSize) / 2
        val top = (height - iconSize) / 2
        val drawable = FlatIconDrawable(icon, iconColor, iconSize)
        drawable.setBounds(left, top, left + iconSize, top + iconSize)
        drawable.draw(canvas)
        if (withChevron) {
            val cx = left + iconSize + 5f * density
            val cy = height / 2f
            val w = 3.2f * density
            val h = 2f * density
            chevronPaint.strokeWidth = 2.2f * density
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
