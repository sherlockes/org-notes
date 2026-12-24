package es.tejelonsos.orgnotes

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Nodo del grafo: una nota de la caché. [degree] = vecinos distintos. */
data class GraphNode(
    val path: String,
    val title: String,
    val degree: Int
)

/** Arista dirigida entre índices de [GraphData.nodes] (from enlaza a to). */
data class GraphEdge(val from: Int, val to: Int)

/** Grafo completo listo para dibujar: nodos (también huérfanas) y aristas. */
data class GraphData(
    val nodes: List<GraphNode>,
    val edges: List<GraphEdge>
) {
    /** Vecinos (entrantes y salientes) de cada nodo, para resaltar. */
    fun neighbors(index: Int): Set<Int> {
        val result = HashSet<Int>()
        for (edge in edges) {
            if (edge.from == index) result.add(edge.to)
            if (edge.to == index) result.add(edge.from)
        }
        return result
    }
}

data class GraphPoint(val x: Double, val y: Double)

/**
 * Construcción del grafo y layout de fuerzas, sin Android: lógica pura y
 * probable en JVM, como TreeLogic/OrgRenderer.
 *
 * El layout es Fruchterman-Reingold (repulsión entre todos los nodos,
 * muelles en las aristas, gravedad central suave) con enfriamiento
 * lineal, en la línea del forceAtlas2 de la PWA (graph.js). Posiciones
 * iniciales en círculo con jitter de una semilla fija (LCG propio, no
 * Random de plataforma): mismo grafo y misma semilla, mismo dibujo, sin
 * saltos caóticos entre aperturas.
 */
object GraphLayout {

    /**
     * Grafo desde las notas indexadas: aristas = enlaces [[id:]]/[[file:]]
     * resueltos (TreeLogic.graph, los mismos de árbol/backlinks), sin
     * duplicados ni autoenlaces. Las notas sin enlaces quedan como nodos
     * sueltos (huérfanas visibles). Orden estable: por título.
     */
    fun build(notes: List<TreeNoteInfo>): GraphData {
        val sorted = notes.sortedWith(
            compareBy<TreeNoteInfo> { it.title.lowercase() }.thenBy { it.path }
        )
        val indexByPath = HashMap<String, Int>()
        sorted.forEachIndexed { index, note -> indexByPath[note.path] = index }
        val links = TreeLogic.graph(notes)
        val edges = mutableListOf<GraphEdge>()
        val seen = HashSet<Long>()
        val neighbors = Array(sorted.size) { HashSet<Int>() }
        for (note in sorted) {
            val from = indexByPath[note.path] ?: continue
            for (targetPath in links[note.path].orEmpty()) {
                val to = indexByPath[targetPath] ?: continue
                if (to == from) continue
                val key = from.toLong() * 1_000_003L + to
                if (!seen.add(key)) continue
                edges.add(GraphEdge(from, to))
                neighbors[from].add(to)
                neighbors[to].add(from)
            }
        }
        val nodes = sorted.mapIndexed { index, note ->
            GraphNode(note.path, note.title, neighbors[index].size)
        }
        return GraphData(nodes, edges)
    }

    /** Radio del nodo en unidades del mundo, según grado (PWA: 12..35). */
    fun nodeRadius(degree: Int): Double =
        10.0 + min(20.0, 5.0 * sqrt(degree.toDouble()))

    /**
     * Iteraciones según tamaño: con ~60 notas sobra para estabilizar;
     * con cientos se acota para no bloquear (el coste es O(n²) por paso).
     */
    fun iterationsFor(nodeCount: Int): Int = when {
        nodeCount <= 1 -> 0
        nodeCount <= 120 -> 350
        nodeCount <= 300 -> 200
        nodeCount <= 600 -> 90
        else -> 40
    }

    /**
     * Layout completo de una vez (para pruebas y grafos pequeños). La
     * vista usa [ForceSimulation] por pasos para animar la estabilización.
     * Coordenadas del mundo centradas en (0,0); la vista encuadra.
     */
    fun compute(
        nodeCount: Int,
        edges: List<GraphEdge>,
        seed: Long = DEFAULT_SEED,
        iterations: Int = iterationsFor(nodeCount)
    ): List<GraphPoint> {
        val sim = ForceSimulation(nodeCount, edges, seed, iterations)
        sim.step(iterations)
        return sim.positions()
    }

    const val DEFAULT_SEED = 20261224L
}

/**
 * Simulación de fuerzas por pasos: la vista la avanza unos pasos por
 * fotograma hasta estabilizar (animación corta) y luego deja de gastar.
 * Determinista para una semilla dada.
 */
class ForceSimulation(
    private val nodeCount: Int,
    edges: List<GraphEdge>,
    seed: Long = GraphLayout.DEFAULT_SEED,
    private val totalIterations: Int = GraphLayout.iterationsFor(nodeCount)
) {
    private val xs = DoubleArray(nodeCount)
    private val ys = DoubleArray(nodeCount)
    private val edges: List<GraphEdge> = edges.filter {
        it.from in 0 until nodeCount && it.to in 0 until nodeCount && it.from != it.to
    }
    private var done = 0

    val finished: Boolean get() = done >= totalIterations

    init {
        // Círculo inicial (radio según tamaño) + jitter determinista para
        // romper simetrías sin caos entre aperturas.
        var state = seed
        fun nextJitter(): Double {
            // LCG de Numerical Recipes: estable entre JVM y Android.
            state = state * 6364136223846793005L + 1442695040888963407L
            val unit = ((state ushr 33) and 0xFFFFFF).toDouble() / 0x1000000
            return (unit - 0.5) * 2.0
        }
        val radius = max(50.0, 20.0 * sqrt(nodeCount.toDouble()))
        for (i in 0 until nodeCount) {
            val angle = 2.0 * PI * i / max(1, nodeCount)
            xs[i] = radius * cos(angle) + nextJitter() * 8.0
            ys[i] = radius * sin(angle) + nextJitter() * 8.0
        }
        if (nodeCount == 1) {
            xs[0] = 0.0
            ys[0] = 0.0
        }
    }

    fun positions(): List<GraphPoint> =
        (0 until nodeCount).map { GraphPoint(xs[it], ys[it]) }

    /** Avanza [steps] iteraciones (o las que queden). */
    fun step(steps: Int) {
        var remaining = min(steps, totalIterations - done)
        while (remaining > 0) {
            iterate()
            done++
            remaining--
        }
    }

    private fun iterate() {
        if (nodeCount <= 1) return
        val n = nodeCount
        // Distancia ideal entre nodos conectados (muelle en reposo).
        val k = 65.0
        val fx = DoubleArray(n)
        val fy = DoubleArray(n)

        // Repulsión entre todos los pares: k²/d, con suelo para no explotar
        // si dos nodos caen casi en el mismo punto.
        for (i in 0 until n) {
            for (j in i + 1 until n) {
                var dx = xs[i] - xs[j]
                var dy = ys[i] - ys[j]
                var distSq = dx * dx + dy * dy
                if (distSq < 1.0) {
                    // Separación determinista según índices.
                    dx = if ((i + j) % 2 == 0) 1.0 else -1.0
                    dy = if ((i * 31 + j) % 2 == 0) 0.5 else -0.5
                    distSq = dx * dx + dy * dy
                }
                val dist = sqrt(distSq)
                val force = k * k / dist
                val ux = dx / dist
                val uy = dy / dist
                fx[i] += ux * force
                fy[i] += uy * force
                fx[j] -= ux * force
                fy[j] -= uy * force
            }
        }

        // Muelles en las aristas: d²/k hacia el vecino.
        for (edge in edges) {
            val dx = xs[edge.from] - xs[edge.to]
            val dy = ys[edge.from] - ys[edge.to]
            val dist = max(1.0, sqrt(dx * dx + dy * dy))
            val force = dist * dist / k
            val ux = dx / dist
            val uy = dy / dist
            fx[edge.from] -= ux * force
            fy[edge.from] -= uy * force
            fx[edge.to] += ux * force
            fy[edge.to] += uy * force
        }

        // Gravedad central suave + frontera blanda: sin muelles que las
        // sujeten, las huérfanas saldrían despedidas por la repulsión;
        // la frontera las retiene en un anillo alrededor del grafo sin
        // aplastar el interior conectado.
        val gravity = 0.012
        val boundary = 120.0 + 32.0 * sqrt(n.toDouble())
        for (i in 0 until n) {
            fx[i] -= xs[i] * gravity * k / 10.0
            fy[i] -= ys[i] * gravity * k / 10.0
            val r = sqrt(xs[i] * xs[i] + ys[i] * ys[i])
            if (r > boundary) {
                val pull = (r - boundary) * 2.0
                fx[i] -= xs[i] / r * pull
                fy[i] -= ys[i] / r * pull
            }
        }

        // Enfriamiento lineal: desplazamiento máximo decreciente.
        val progress = if (totalIterations == 0) 1.0
            else done.toDouble() / totalIterations
        val temperature = max(1.5, 60.0 * (1.0 - progress))
        for (i in 0 until n) {
            val disp = sqrt(fx[i] * fx[i] + fy[i] * fy[i])
            if (disp < 1e-9 || disp.isNaN()) continue
            val capped = min(disp, temperature)
            xs[i] += fx[i] / disp * capped
            ys[i] += fy[i] / disp * capped
            if (xs[i].isNaN() || xs[i].isInfinite()) xs[i] = 0.0
            if (ys[i].isNaN() || ys[i].isInfinite()) ys[i] = 0.0
        }
    }
}
