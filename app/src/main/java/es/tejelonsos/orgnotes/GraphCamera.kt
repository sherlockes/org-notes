package es.tejelonsos.orgnotes

/**
 * Cámara del grafo (mundo -> pantalla: pantalla = mundo * scale + offset)
 * y ancla de arrastre, en lógica pura para poder probarla en JVM.
 *
 * La causa del salto al soltar el pellizco (v0.7.0): el arrastre con un
 * dedo seguía anclado a la posición que tenía el dedo principal antes
 * del pellizco. Al levantar un dedo, el restante pasa a ser el puntero 0
 * en otra posición, y el primer ACTION_MOVE calculaba el desplazamiento
 * desde el ancla vieja: la vista pegaba un salto. Aquí el ancla se
 * repone siempre al cambiar el conjunto de dedos, así la transición
 * 2 dedos -> 1 dedo no desplaza nada y la cámara queda exactamente
 * donde terminó el zoom.
 */
class GraphCamera {
    var scale = 1f
        private set
    var offsetX = 0f
        private set
    var offsetY = 0f
        private set

    fun set(scale: Float, offsetX: Float, offsetY: Float) {
        this.scale = scale
        this.offsetX = offsetX
        this.offsetY = offsetY
    }

    /** Zoom manteniendo fijo el punto del mundo bajo el foco. */
    fun pinch(focusX: Float, focusY: Float, factor: Float) {
        if (!factor.isFinite() || factor <= 0f) return
        val newScale = (scale * factor).coerceIn(0.05f, 6f)
        val ratio = newScale / scale
        offsetX = focusX - (focusX - offsetX) * ratio
        offsetY = focusY - (focusY - offsetY) * ratio
        scale = newScale
    }

    fun pan(dx: Float, dy: Float) {
        offsetX += dx
        offsetY += dy
    }
}

/**
 * Ancla del dedo que arrastra. Solo da desplazamiento para el mismo
 * puntero que se ancló; si el puntero cambia (se levantó el otro dedo
 * del pellizco) se reancla en su posición actual y no desplaza.
 */
class DragAnchor {
    private var pointerId = -1
    private var x = 0f
    private var y = 0f

    fun anchor(pointerId: Int, x: Float, y: Float) {
        this.pointerId = pointerId
        this.x = x
        this.y = y
    }

    fun release() {
        pointerId = -1
    }

    /** Desplazamiento desde el último evento de este puntero, o null si
     *  el puntero no es el anclado (se reancla sin desplazar). */
    fun delta(pointerId: Int, x: Float, y: Float): FloatArray? {
        if (pointerId != this.pointerId) {
            anchor(pointerId, x, y)
            return null
        }
        val dx = x - this.x
        val dy = y - this.y
        this.x = x
        this.y = y
        return floatArrayOf(dx, dy)
    }
}
