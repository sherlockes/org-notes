package es.tejelonsos.orgnotes

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Grafo de notas nativo en Canvas, como el de la PWA (graph.js/vis.js):
 * nodos punto con borde #38bdf8 y fondo #1e293b, tamaño según conexiones,
 * aristas índigo #6366f1 semitransparentes con flecha y etiquetas blancas.
 * Layout de fuerzas de GraphLayout, animado por pasos hasta estabilizar.
 *
 * Interacción: arrastrar desplaza, pellizcar hace zoom, tocar un nodo lo
 * resalta con sus vecinos (aristas moradas/rosa como la PWA) y avisa por
 * [onSelect]; tocar el nodo ya resaltado o doble toque lo abre
 * ([onOpen]). Tocar el vacío quita la selección.
 */
class GraphView(context: Context) : View(context) {

    var onSelect: ((GraphNode?) -> Unit)? = null
    var onOpen: ((GraphNode) -> Unit)? = null

    private var data: GraphData = GraphData(emptyList(), emptyList())
    private var simulation: ForceSimulation? = null
    private var positions: List<GraphPoint> = emptyList()
    private var selected: Int = -1
    private var selectedNeighbors: Set<Int> = emptySet()

    // Transformación mundo -> pantalla (GraphCamera, probada en JVM).
    private val camera = GraphCamera()
    private val scale: Float get() = camera.scale
    private val offsetX: Float get() = camera.offsetX
    private val offsetY: Float get() = camera.offsetY
    private var fitted = false
    private var userMoved = false

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity

    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(153, 99, 102, 241) // #6366f1 al 60%
    }
    private val edgeHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(235, 168, 85, 247) // highlight morado PWA
    }
    private val edgeDimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(38, 99, 102, 241)
    }
    private val nodeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#1e293b")
    }
    private val nodeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#38bdf8")
    }
    private val nodeSelectedFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#3b82f6") // highlight PWA
    }
    private val nodeSelectedStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#f472b6") // highlight PWA
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
    }
    private val labelDimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 255, 255, 255)
        textAlign = Paint.Align.CENTER
    }
    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#64748b")
        textAlign = Paint.Align.CENTER
        textSize = 15f * scaledDensity
    }

    /** Carga un grafo nuevo y arranca la animación de estabilización. */
    fun setData(newData: GraphData, keepSelectionPath: String? = null) {
        data = newData
        simulation = ForceSimulation(newData.nodes.size, newData.edges)
        positions = simulation!!.positions()
        selected = newData.nodes.indexOfFirst { it.path == keepSelectionPath }
        selectedNeighbors =
            if (selected >= 0) newData.neighbors(selected) else emptySet()
        fitted = false
        userMoved = false
        if (width > 0 && height > 0) fitToView()
        invalidate()
    }

    fun selectedPath(): String? = data.nodes.getOrNull(selected)?.path

    /** Encuadra todo el grafo en la vista (botón recentrar). */
    fun fitToView() {
        if (positions.isEmpty() || width == 0 || height == 0) return
        var minX = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE
        var minY = Double.MAX_VALUE
        var maxY = -Double.MAX_VALUE
        for (p in positions) {
            minX = min(minX, p.x); maxX = max(maxX, p.x)
            minY = min(minY, p.y); maxY = max(maxY, p.y)
        }
        val worldW = max(80.0, maxX - minX)
        val worldH = max(80.0, maxY - minY)
        val margin = 56.0 * density
        val fitScale = min(
            ((width - margin) / worldW).toFloat(),
            ((height - margin) / worldH).toFloat()
        ).coerceIn(0.05f, 3.0f)
        camera.set(
            fitScale,
            (width / 2.0 - (minX + maxX) / 2.0 * fitScale).toFloat(),
            (height / 2.0 - (minY + maxY) / 2.0 * fitScale).toFloat()
        )
        fitted = true
        // No se toca userMoved: encuadrar a mano no debe reactivar el
        // autoencuadre de la animación.
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!fitted || !userMoved) fitToView()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.parseColor("#0f172a"))
        if (data.nodes.isEmpty()) {
            canvas.drawText(
                "No hay notas disponibles para graficar.",
                width / 2f, height / 2f, emptyPaint
            )
            return
        }
        // Avanza la física unos pasos por fotograma hasta estabilizar;
        // mientras tanto, si el usuario no ha movido la vista, se mantiene
        // encuadrada. Con cientos de notas los pasos por fotograma bajan.
        val sim = simulation
        if (sim != null && !sim.finished) {
            val steps = when {
                data.nodes.size <= 120 -> 8
                data.nodes.size <= 300 -> 4
                else -> 2
            }
            sim.step(steps)
            positions = sim.positions()
            if (!userMoved) fitToView()
            postInvalidateOnAnimation()
        }
        if (!fitted) fitToView()

        drawEdges(canvas)
        drawNodes(canvas)
    }

    private fun screenX(p: GraphPoint): Float = (p.x * scale + offsetX).toFloat()
    private fun screenY(p: GraphPoint): Float = (p.y * scale + offsetY).toFloat()

    private fun nodeScreenRadius(node: GraphNode): Float =
        max(4f * density, (GraphLayout.nodeRadius(node.degree) * scale).toFloat())

    private fun drawEdges(canvas: Canvas) {
        // Aristas y flechas proporcionales al zoom (GraphStyle).
        edgePaint.strokeWidth = GraphStyle.edgeWidthPx(scale, density)
        edgeDimPaint.strokeWidth = edgePaint.strokeWidth
        edgeHighlightPaint.strokeWidth = edgePaint.strokeWidth * 1.8f
        for (edge in data.edges) {
            val from = positions.getOrNull(edge.from) ?: continue
            val to = positions.getOrNull(edge.to) ?: continue
            val x1 = screenX(from)
            val y1 = screenY(from)
            val x2 = screenX(to)
            val y2 = screenY(to)
            // Fuera de pantalla: no dibujar (cientos de aristas).
            if (max(x1, x2) < -40 || min(x1, x2) > width + 40 ||
                max(y1, y2) < -40 || min(y1, y2) > height + 40
            ) continue
            val highlighted = selected >= 0 &&
                (edge.from == selected || edge.to == selected)
            val paint = when {
                highlighted -> edgeHighlightPaint
                selected >= 0 -> edgeDimPaint
                else -> edgePaint
            }
            canvas.drawLine(x1, y1, x2, y2, paint)
            // Punta de flecha junto al nodo destino (arrows.to de la PWA).
            val angle = atan2(y2 - y1, x2 - x1)
            val r = nodeScreenRadius(data.nodes[edge.to]) + 2f * density
            val tipX = x2 - cos(angle) * r
            val tipY = y2 - sin(angle) * r
            val head = GraphStyle.arrowHeadPx(scale, density)
            for (spread in doubleArrayOf(2.65, -2.65)) {
                canvas.drawLine(
                    tipX, tipY,
                    tipX + cos(angle + spread).toFloat() * head,
                    tipY + sin(angle + spread).toFloat() * head,
                    paint
                )
            }
        }
    }

    private fun drawNodes(canvas: Canvas) {
        // Borde y etiqueta proporcionales al zoom (GraphStyle): con el
        // zoom muy alejado, borde fino y letra pequeña en proporción a
        // los círculos; al acercar crecen con los nodos. Con mucho
        // zoom-out solo se rotulan los nodos con más conexiones (y el
        // seleccionado y sus vecinos), para no empastar.
        val labelSize = GraphStyle.labelTextPx(scale, scaledDensity)
        labelPaint.textSize = labelSize
        labelDimPaint.textSize = labelSize
        val showAllLabels = scale >= 0.55f || data.nodes.size <= 40
        nodeStrokePaint.strokeWidth = GraphStyle.nodeBorderPx(scale, density)
        nodeSelectedStrokePaint.strokeWidth = nodeStrokePaint.strokeWidth * 1.4f

        // Primero los no seleccionados; el seleccionado, encima.
        val order = data.nodes.indices.sortedBy { if (it == selected) 1 else 0 }
        for (index in order) {
            val node = data.nodes[index]
            val p = positions.getOrNull(index) ?: continue
            val x = screenX(p)
            val y = screenY(p)
            if (x < -80 || x > width + 80 || y < -80 || y > height + 80) continue
            val r = nodeScreenRadius(node)
            val isSelected = index == selected
            val isNeighbor = index in selectedNeighbors
            canvas.drawCircle(
                x, y, r,
                if (isSelected) nodeSelectedFillPaint else nodeFillPaint
            )
            canvas.drawCircle(
                x, y, r,
                if (isSelected) nodeSelectedStrokePaint else nodeStrokePaint
            )
            val showLabel = showAllLabels || isSelected || isNeighbor ||
                node.degree >= 4
            if (showLabel) {
                val paint = if (selected >= 0 && !isSelected && !isNeighbor) {
                    labelDimPaint
                } else {
                    labelPaint
                }
                val title = if (node.title.length > 26) {
                    node.title.take(25) + "…"
                } else {
                    node.title
                }
                canvas.drawText(
                    title, x,
                    y + r + labelSize + GraphStyle.labelGapPx(scale, density),
                    paint
                )
            }
        }
    }

    // ------------------------------------------------------------ gestos

    private val dragAnchor = DragAnchor()

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                // El toque manda: desde aquí el autoencuadre de la
                // animación ya no mueve la cámara.
                userMoved = true
                dragAnchor.release()
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                camera.pinch(detector.focusX, detector.focusY, detector.scaleFactor)
                userMoved = true
                invalidate()
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                // Al soltar no se toca la transformación: la vista queda
                // exactamente donde terminó el zoom.
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                handleTap(e.x, e.y)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val hit = hitNode(e.x, e.y)
                if (hit >= 0) {
                    select(hit)
                    onOpen?.invoke(data.nodes[hit])
                }
                return true
            }
        }
    )

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Cualquier toque detiene el autoencuadre: la cámara ya
                // solo la mueve el usuario.
                userMoved = true
                dragAnchor.anchor(event.getPointerId(0), event.x, event.y)
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                userMoved = true
                dragAnchor.release()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!scaleDetector.isInProgress && event.pointerCount == 1) {
                    val delta = dragAnchor.delta(
                        event.getPointerId(0), event.x, event.y
                    )
                    if (delta != null && (delta[0] != 0f || delta[1] != 0f)) {
                        camera.pan(delta[0], delta[1])
                        userMoved = true
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // Transición 2 dedos -> 1: reanclar en el dedo que
                // queda, en su posición actual, para que el siguiente
                // movimiento no desplace la vista de golpe.
                if (event.pointerCount == 2) {
                    val remaining = if (event.actionIndex == 0) 1 else 0
                    dragAnchor.anchor(
                        event.getPointerId(remaining),
                        event.getX(remaining),
                        event.getY(remaining)
                    )
                } else {
                    dragAnchor.release()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragAnchor.release()
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    /** Nodo bajo el dedo (radio mínimo táctil), el más cercano si hay varios. */
    private fun hitNode(x: Float, y: Float): Int {
        var best = -1
        var bestDist = Float.MAX_VALUE
        for (index in data.nodes.indices) {
            val p = positions.getOrNull(index) ?: continue
            val dist = hypot(x - screenX(p), y - screenY(p))
            val reach = max(nodeScreenRadius(data.nodes[index]), 24f * density)
            if (dist <= reach && dist < bestDist) {
                best = index
                bestDist = dist
            }
        }
        return best
    }

    private fun handleTap(x: Float, y: Float) {
        val hit = hitNode(x, y)
        when {
            hit < 0 -> select(-1)
            hit == selected -> onOpen?.invoke(data.nodes[hit])
            else -> select(hit)
        }
    }

    private fun select(index: Int) {
        selected = index
        selectedNeighbors =
            if (index >= 0) data.neighbors(index) else emptySet()
        onSelect?.invoke(data.nodes.getOrNull(index))
        invalidate()
    }
}
