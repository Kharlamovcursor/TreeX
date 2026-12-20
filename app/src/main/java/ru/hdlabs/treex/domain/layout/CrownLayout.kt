package ru.hdlabs.treex.domain.layout

import ru.hdlabs.treex.domain.graph.GenealogyGraph
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Радиальная раскладка «крона»: корневая семья в центре канваса, каждое следующее
 * поколение — кольцом вокруг неё. Возвращает тот же [TreeLayout], что и [SugiyamaLayout],
 * поэтому весь пайплайн отрисовки (TreeCanvas / EdgePainter / LayoutValidator) работает без изменений.
 *
 * Геометрия:
 *  - хаб семейного блока — точка (centerX, bottomY), вокруг неё собирается блок;
 *  - партнёры размещаются вдоль касательной к кольцу, симметрично хабу;
 *  - дети размещаются на кольце своего поколения в угловом секторе родительской семьи;
 *  - лица без каких-либо связей уходят в отдельную зону «без связей» под кроной.
 */
object CrownLayout {

    /** Радиус кольца первого поколения от центра канваса. */
    private const val BASE_RING_RADIUS = 540f

    /** Насколько увеличивается радиус кольца на каждое поколение. */
    private const val RING_STEP = 370f

    /** Минимальное расстояние между центрами карточек на одном кольце. */
    private const val MIN_CARD_DIST = 216f

    /** Запас дугового шага между детьми на кольце. */
    private const val CHILD_ARC_MARGIN = 40f

    /** Максимум проходов разъведения карточек на кольцах. */
    private const val SEPARATION_MAX_PASSES = 30

    /** Количество лиц без связей в ряду зоны «без связей». */
    private const val ORPHAN_ROW_SIZE = 5

    /** Отступ зоны «без связей» от нижней границы кроны. */
    private const val ORPHAN_ZONE_GAP = 160f

    /** Смещение единственного партнёра от хаба: (spouseGap + slotWidth) / 2. */
    private const val SINGLE_PARTNER_OFFSET = 55f

    /** Полурастояние между двумя партнёрами от хаба: (nodeWidth + spouseGap) / 2. */
    private const val PARTNER_HALF_SPAN = 100f

    private const val TWO_PI = (Math.PI * 2).toFloat()
    private const val HALF_PI = (Math.PI / 2).toFloat()

    private class Hub(val x: Float, val y: Float, val tx: Float, val ty: Float)

    fun layout(graph: GenealogyGraph, anchorId: String? = null): TreeLayout {
        val levels = GenerationAssigner.assign(graph, anchorId)
        val drafts = FamilyBlockBuilder.build(graph, levels)
        val minDraftLevel = drafts.minOfOrNull { it.generationLevel } ?: 0

        val centers = linkedMapOf<String, Pair<Float, Float>>()
        val hubs = HashMap<String, Hub>()

        placeFamilyHubs(drafts, minDraftLevel, hubs)
        placePartners(drafts, hubs, centers)
        placeChildren(graph, drafts, hubs, levels, minDraftLevel, centers)
        separateOnRings(drafts, centers)
        placeOrphanPersons(graph, centers)

        val nodes = graph.persons.keys.sorted().mapNotNull { id ->
            val c = centers[id] ?: return@mapNotNull null
            LayoutNode(
                personId = id,
                x = c.first - LayoutConfig.nodeWidth / 2f,
                y = c.second - LayoutConfig.nodeHeight / 2f,
                width = LayoutConfig.nodeWidth,
                height = LayoutConfig.nodeHeight,
                generationLevel = levels[id] ?: 0,
            )
        }
        val familyBlocks = drafts.sortedBy { it.familyId }.map { draft ->
            val hub = hubs.getValue(draft.familyId)
            FamilyBlock(
                familyId = draft.familyId,
                partnerAId = draft.partnerAId,
                partnerBId = draft.partnerBId,
                centerX = hub.x,
                topY = hub.y - LayoutConfig.nodeHeight / 2f,
                bottomY = hub.y + LayoutConfig.nodeHeight / 2f,
                generationLevel = draft.generationLevel,
            )
        }
        val edges = buildEdges(graph, familyBlocks, centers)
        return TreeLayout(
            nodes = nodes,
            familyBlocks = familyBlocks,
            edges = edges,
            bounds = computeBounds(nodes),
        )
    }

    //region Расстановка хабов и партнёров

    private fun placeFamilyHubs(
        drafts: List<FamilyBlockDraft>,
        minDraftLevel: Int,
        hubs: MutableMap<String, Hub>,
    ) {
        if (drafts.size == 1) {
            // Единственная корневая семья — в самом центре, касательная горизонтальна.
            hubs[drafts[0].familyId] = Hub(0f, 0f, 1f, 0f)
            return
        }
        drafts.groupBy { it.generationLevel }.forEach { (level, group) ->
            val r = ringRadius(level, minDraftLevel)
            group.forEachIndexed { i, draft ->
                val theta = -HALF_PI + TWO_PI * i / group.size
                val x = r * cos(theta)
                val y = r * sin(theta)
                hubs[draft.familyId] = Hub(x, y, -sin(theta), cos(theta))
            }
        }
    }

    private fun placePartners(
        drafts: List<FamilyBlockDraft>,
        hubs: Map<String, Hub>,
        centers: MutableMap<String, Pair<Float, Float>>,
    ) {
        drafts.sortedBy { it.familyId }.forEach { draft ->
            val hub = hubs.getValue(draft.familyId)
            val a = draft.partnerAId
            val b = draft.partnerBId
            when {
                a != null && b != null -> {
                    centers.putIfAbsent(a, (hub.x - hub.tx * PARTNER_HALF_SPAN) to (hub.y - hub.ty * PARTNER_HALF_SPAN))
                    centers.putIfAbsent(b, (hub.x + hub.tx * PARTNER_HALF_SPAN) to (hub.y + hub.ty * PARTNER_HALF_SPAN))
                }
                a != null -> centers.putIfAbsent(a, (hub.x - hub.tx * SINGLE_PARTNER_OFFSET) to (hub.y - hub.ty * SINGLE_PARTNER_OFFSET))
                b != null -> centers.putIfAbsent(b, (hub.x + hub.tx * SINGLE_PARTNER_OFFSET) to (hub.y + hub.ty * SINGLE_PARTNER_OFFSET))
            }
        }
    }

    //endregion

    //region Расстановка детей

    private fun placeChildren(
        graph: GenealogyGraph,
        drafts: List<FamilyBlockDraft>,
        hubs: Map<String, Hub>,
        levels: Map<String, Int>,
        minDraftLevel: Int,
        centers: MutableMap<String, Pair<Float, Float>>,
    ) {
        drafts.sortedBy { it.familyId }.forEach { draft ->
            val fam = graph.family(draft.familyId) ?: return@forEach
            if (fam.partnerAId == null && fam.partnerBId == null) return@forEach
            val children = fam.childrenIds.filter { it in levels }
            if (children.isEmpty()) return@forEach

            val hub = hubs.getValue(draft.familyId)
            val isCenterHub = hypot(hub.x, hub.y) < 1f
            val parentTheta = if (isCenterHub) {
                Float.NaN
            } else {
                atan2(hub.y, hub.x)
            }

            children.forEachIndexed { j, childId ->
                val r = ringRadius(levels.getValue(childId), minDraftLevel)
                val theta = if (isCenterHub || r <= 0f) {
                    -HALF_PI + TWO_PI * j / children.size
                } else {
                    val step = (MIN_CARD_DIST + CHILD_ARC_MARGIN) / r
                    parentTheta + (j - (children.size - 1) / 2f) * step
                }
                centers.putIfAbsent(childId, (r * cos(theta)) to (r * sin(theta)))
            }
        }
    }

    //endregion

    //region Разведение на кольцах

    /**
     * Раздвигает карточки, оказавшиеся слишком близко на одном кольце, вдоль касательной.
     * Пары «супруги» не раздвигаются: они намеренно стоят в PARTNER_HALF_SPAN от хаба.
     */
    private fun separateOnRings(
        drafts: List<FamilyBlockDraft>,
        centers: MutableMap<String, Pair<Float, Float>>,
    ) {
        val spousePairs = drafts.mapNotNull { draft ->
            val a = draft.partnerAId
            val b = draft.partnerBId
            if (a != null && b != null) setOf(a, b) else null
        }.flatten().toSet()

        repeat(SEPARATION_MAX_PASSES) {
            var moved = false
            val ids = centers.keys.sorted()
            for (i in ids.indices) {
                for (j in i + 1 until ids.size) {
                    val a = ids[i]
                    val b = ids[j]
                    if (a in spousePairs && b in spousePairs && isSpousePair(drafts, a, b)) continue
                    val pa = centers.getValue(a)
                    val pb = centers.getValue(b)
                    val dx = pb.first - pa.first
                    val dy = pb.second - pa.second
                    val dist = hypot(dx, dy)
                    if (dist >= MIN_CARD_DIST || dist < 0.001f) continue
                    val push = (MIN_CARD_DIST - dist) / 2f
                    val movedA = pushAlongTangent(pa.first, pa.second, -dx, -dy, push)
                    val movedB = pushAlongTangent(pb.first, pb.second, dx, dy, push)
                    if (movedA != null) centers[a] = movedA
                    if (movedB != null) centers[b] = movedB
                    moved = moved || movedA != null || movedB != null
                }
            }
            if (!moved) return
        }
    }

    private fun isSpousePair(drafts: List<FamilyBlockDraft>, a: String, b: String): Boolean =
        drafts.any {
            (it.partnerAId == a && it.partnerBId == b) || (it.partnerAId == b && it.partnerBId == a)
        }

    /**
     * Сдвигает точку на [push] вдоль касательной кольца в направлении [dirX]/[dirY]
     * (единичный вектор «от другой точки»). Возвращает новую точку или null, если сдвиг нулевой.
     */
    private fun pushAlongTangent(
        x: Float,
        y: Float,
        dirX: Float,
        dirY: Float,
        push: Float,
    ): Pair<Float, Float>? {
        val dirLen = hypot(dirX, dirY)
        if (dirLen < 0.001f) return null
        val ux = dirX / dirLen
        val uy = dirY / dirLen
        val pointLen = hypot(x, y)
        if (pointLen < 0.001f) return null
        // Касательная к кольцу в точке (x, y): перпендикуляр радиусу.
        val tx = -y / pointLen
        val ty = x / pointLen
        val proj = ux * tx + uy * ty
        if (abs(proj) < 0.001f) return null
        return (x + tx * proj * push) to (y + ty * proj * push)
    }

    //endregion

    //region Зона «без связей»

    /** Лица, не состоящие ни в одной семье, расставляются сеткой под кроной. */
    private fun placeOrphanPersons(
        graph: GenealogyGraph,
        centers: MutableMap<String, Pair<Float, Float>>,
    ) {
        val orphans = graph.persons.keys
            .filter { graph.allFamiliesFor(it).isEmpty() }
            .sorted()
        if (orphans.isEmpty()) return

        val contentBottom = centers.values.maxOfOrNull { it.second + LayoutConfig.nodeHeight / 2f } ?: 0f
        var topY = contentBottom + ORPHAN_ZONE_GAP + LayoutConfig.nodeHeight / 2f
        val rowStep = LayoutConfig.nodeHeight + LayoutConfig.levelGap
        val colStep = LayoutConfig.nodeWidth + LayoutConfig.blockGap * 2

        orphans.forEachIndexed { index, id ->
            val row = index / ORPHAN_ROW_SIZE
            val col = index % ORPHAN_ROW_SIZE
            val rowCount = minOf(ORPHAN_ROW_SIZE, orphans.size - row * ORPHAN_ROW_SIZE)
            val x = (col - (rowCount - 1) / 2f) * colStep
            val y = topY + row * rowStep
            centers[id] = x to y
        }
    }

    //endregion

    //region Рёбра

    private fun buildEdges(
        graph: GenealogyGraph,
        familyBlocks: List<FamilyBlock>,
        centers: Map<String, Pair<Float, Float>>,
    ): List<LayoutEdge> {
        val blockById = familyBlocks.associateBy { it.familyId }
        val edges = mutableListOf<LayoutEdge>()

        familyBlocks.sortedBy { it.familyId }.forEach { block ->
            val a = block.partnerAId
            val b = block.partnerBId
            if (a != null && b != null) {
                val ca = centers[a]
                val cb = centers[b]
                if (ca != null && cb != null) {
                    edges += LayoutEdge(
                        type = EdgeType.SPOUSE,
                        fromFamilyId = block.familyId,
                        fromPersonId = a,
                        toPersonId = b,
                        points = listOf(PointF(ca.first, ca.second), PointF(cb.first, cb.second)),
                    )
                }
            }
        }

        graph.families.values.sortedBy { it.id }.forEach { fam ->
            val block = blockById[fam.id] ?: return@forEach
            val hasParent = fam.partnerAId != null || fam.partnerBId != null
            if (!hasParent) return@forEach
            val edgeType = if (fam.id.startsWith("legacy-")) {
                EdgeType.LEGACY_PARENT_CHILD
            } else {
                EdgeType.PARENT_CHILD
            }
            fam.childrenIds.forEach { childId ->
                val child = centers[childId] ?: return@forEach
                val startX = block.centerX
                val startY = block.bottomY
                val endX = child.first
                val endY = child.second - LayoutConfig.nodeHeight / 2f
                val midY = (startY + endY) / 2f
                edges += LayoutEdge(
                    type = edgeType,
                    fromFamilyId = fam.id,
                    fromPersonId = null,
                    toPersonId = childId,
                    points = listOf(
                        PointF(startX, startY),
                        PointF(startX, midY),
                        PointF(endX, midY),
                        PointF(endX, endY),
                    ),
                )
            }
        }

        return edges.sortedWith(
            compareBy<LayoutEdge> { it.type.name }
                .thenBy { it.fromFamilyId.orEmpty() }
                .thenBy { it.toPersonId.orEmpty() }
                .thenBy { it.fromPersonId.orEmpty() },
        )
    }

    private fun computeBounds(nodes: List<LayoutNode>): Bounds {
        if (nodes.isEmpty()) return Bounds(0f, 0f, 0f, 0f)
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        nodes.forEach { n ->
            if (n.x < minX) minX = n.x
            if (n.y < minY) minY = n.y
            if (n.x + n.width > maxX) maxX = n.x + n.width
            if (n.y + n.height > maxY) maxY = n.y + n.height
        }
        return Bounds(minX, minY, maxX, maxY)
    }

    //endregion

    private fun ringRadius(level: Int, minDraftLevel: Int): Float =
        BASE_RING_RADIUS + (level - minDraftLevel) * RING_STEP
}