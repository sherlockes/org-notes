package es.tejelonsos.orgnotes

import kotlin.math.pow

/**
 * Tamaños de dibujo del grafo según el zoom de la cámara.
 *
 * El borde de los nodos, las etiquetas, las aristas y las flechas
 * escalan con la escala de la cámara (factor sublineal, para que el
 * cambio se note sin dispararse) con límites: con el zoom muy alejado
 * (todas las notas visibles) el borde es fino y la letra pequeña, en
 * proporción a los círculos; al acercar crecen con los nodos, sin
 * llegar a tamaños desproporcionados. Lógica pura, probada en JVM.
 */
object GraphStyle {

    /** Factor de zoom: 1 a escala 1, decrece al alejar y crece al acercar. */
    fun zoomFactor(scale: Float): Float =
        scale.coerceAtLeast(0.01f).toDouble().pow(0.65).toFloat()

    /** Grosor del borde del círculo, en píxeles. */
    fun nodeBorderPx(scale: Float, density: Float): Float =
        (2f * density * zoomFactor(scale)).coerceIn(0.6f * density, 3f * density)

    /** Tamaño de letra de la etiqueta, en píxeles. */
    fun labelTextPx(scale: Float, scaledDensity: Float): Float =
        (12f * scaledDensity * zoomFactor(scale))
            .coerceIn(7f * scaledDensity, 16f * scaledDensity)

    /** Grosor de las aristas, en píxeles. */
    fun edgeWidthPx(scale: Float, density: Float): Float =
        (1.5f * density * zoomFactor(scale)).coerceIn(0.5f * density, 2.25f * density)

    /** Longitud de la punta de flecha, en píxeles. */
    fun arrowHeadPx(scale: Float, density: Float): Float =
        (7f * density * zoomFactor(scale)).coerceIn(3f * density, 10f * density)

    /** Hueco entre el círculo y su etiqueta, en píxeles. */
    fun labelGapPx(scale: Float, density: Float): Float =
        (2f * density * zoomFactor(scale)).coerceIn(1f * density, 4f * density)
}
