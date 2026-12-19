package ru.hdlabs.treex.ui.tree

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.hdlabs.treex.domain.layout.EdgeType
import ru.hdlabs.treex.domain.layout.FamilyBlock
import ru.hdlabs.treex.domain.layout.LayoutConfig
import ru.hdlabs.treex.domain.layout.LayoutEdge
import ru.hdlabs.treex.domain.layout.LayoutNode
import ru.hdlabs.treex.domain.layout.PointF

class EdgePainterTest {

    @Test
    fun spousePointsHorizontalMidline() {
        val a = LayoutNode("a", 0f, 10f, 180f, 80f, 0)
        val b = LayoutNode("b", 200f, 10f, 180f, 80f, 0)
        val pts = EdgePainter.spousePoints(a, b)
        assertEquals(2, pts.size)
        assertEquals(a.y + a.height / 2f, pts[0].y, 0.01f)
        assertEquals(pts[0].y, pts[1].y, 0.01f)
    }

    @Test
    fun parentChildPointsOrthogonalWithThreePlusPoints() {
        val fam = FamilyBlock("f", "a", "b", 100f, 0f, 80f, 0)
        val child = LayoutNode("c", 50f, 200f, LayoutConfig.nodeWidth, LayoutConfig.nodeHeight, 1)
        val pts = EdgePainter.parentChildPoints(fam, child)
        assertTrue(pts.size >= 3)
        for (i in 0 until pts.size - 1) {
            val p1 = pts[i]
            val p2 = pts[i + 1]
            assertTrue(p1.x == p2.x || p1.y == p2.y)
        }
    }

    @Test
    fun legacyTypeDetected() {
        assertTrue(EdgePainter.isLegacy(EdgeType.LEGACY_PARENT_CHILD))
    }

    @Test
    fun parentChildStaleShortCacheIsRecomputed() {
        val fam = FamilyBlock("f", "a", "b", 100f, 0f, 80f, 0)
        val child = LayoutNode("c", 50f, 200f, LayoutConfig.nodeWidth, LayoutConfig.nodeHeight, 1)
        val nodes = mapOf("c" to child)
        val blocks = mapOf("f" to fam)
        val stale = listOf(PointF(-999f, -999f), PointF(-888f, -888f))
        val edge = LayoutEdge(EdgeType.PARENT_CHILD, "f", null, "c", stale)
        val pts = EdgePainter.pointsForEdge(edge, nodes, blocks)
        assertTrue(pts.size >= 3)
        assertTrue(pts.none { it.x < -100f })
        val fresh = EdgePainter.parentChildPoints(fam, child)
        assertEquals(fresh.size, pts.size)
        for (i in fresh.indices) {
            assertEquals(fresh[i].x, pts[i].x, 0.01f)
            assertEquals(fresh[i].y, pts[i].y, 0.01f)
        }
    }

    @Test
    fun parentChildFullCacheIsKept() {
        val fam = FamilyBlock("f", "a", "b", 100f, 0f, 80f, 0)
        val child = LayoutNode("c", 50f, 200f, LayoutConfig.nodeWidth, LayoutConfig.nodeHeight, 1)
        val nodes = mapOf("c" to child)
        val blocks = mapOf("f" to fam)
        val cached = listOf(PointF(1f, 2f), PointF(3f, 4f), PointF(5f, 6f), PointF(7f, 8f))
        val edge = LayoutEdge(EdgeType.PARENT_CHILD, "f", null, "c", cached)
        val pts = EdgePainter.pointsForEdge(edge, nodes, blocks)
        assertEquals(cached, pts)
    }

    @Test
    fun spouseShortCacheIsRecomputedFromNodes() {
        val a = LayoutNode("a", 0f, 10f, 180f, 80f, 0)
        val b = LayoutNode("b", 200f, 10f, 180f, 80f, 0)
        val nodes = mapOf("a" to a, "b" to b)
        val stale = listOf(PointF(-999f, -999f))
        val edge = LayoutEdge(EdgeType.SPOUSE, null, "a", "b", stale)
        val pts = EdgePainter.pointsForEdge(edge, nodes, emptyMap())
        assertEquals(EdgePainter.spousePoints(a, b), pts)
    }
}
