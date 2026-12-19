package ru.hdlabs.treex.domain.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.hdlabs.treex.domain.graph.Family
import ru.hdlabs.treex.domain.graph.GenealogyGraph
import ru.hdlabs.treex.domain.graph.Gender
import ru.hdlabs.treex.domain.graph.Person

class CrownLayoutTest {

    @Test
    fun integratedFixtureValidatesWithZeroErrors() {
        val graph = LayoutTestFixtures.integratedGraph()
        val layout = CrownLayout.layout(graph)
        val result = LayoutValidator.validate(layout, graph)
        assertTrue(result.errors.toString(), result.errors.isEmpty())
    }

    @Test
    fun rootFamilyHubIsAtCanvasCenter() {
        val graph = GenealogyGraph(
            mapOf(
                "a" to Person("a", "a", Gender.MALE),
                "b" to Person("b", "b", Gender.FEMALE),
            ),
            linkedMapOf("f" to Family("f", "a", "b")),
        )
        val layout = CrownLayout.layout(graph)
        val block = layout.familyBlocks.single()
        assertEquals(0.0, block.centerX.toDouble(), 0.01)
        assertEquals(0.0, ((block.topY + block.bottomY) / 2f).toDouble(), 0.01)
    }

    @Test
    fun childrenAreOnRingFartherThanParentRing() {
        val graph = GenealogyGraph(
            mapOf(
                "a" to Person("a", "a", Gender.MALE),
                "b" to Person("b", "b", Gender.FEMALE),
                "c" to Person("c", "c", Gender.MALE),
            ),
            linkedMapOf("f" to Family("f", "a", "b", listOf("c"))),
        )
        val layout = CrownLayout.layout(graph)
        val c = layout.nodes.first { it.personId == "c" }
        val a = layout.nodes.first { it.personId == "a" }
        val rA = kotlin.math.hypot((a.x + a.width / 2f).toDouble(), (a.y + a.height / 2f).toDouble())
        val rC = kotlin.math.hypot((c.x + c.width / 2f).toDouble(), (c.y + c.height / 2f).toDouble())
        assertTrue("ring radius must grow with generation: rC=$rC rA=$rA", rC > rA)
        assertEquals(c.generationLevel, a.generationLevel + 1)
    }

    @Test
    fun spouseEdgeHasTwoPointsAndEqualLevels() {
        val layout = CrownLayout.layout(LayoutTestFixtures.integratedGraph())
        val spouseEdges = layout.edges.filter { it.type == EdgeType.SPOUSE }
        assertTrue(spouseEdges.isNotEmpty())
        spouseEdges.forEach { edge ->
            assertEquals(2, edge.points.size)
            val a = layout.nodes.first { it.personId == edge.fromPersonId }
            val b = layout.nodes.first { it.personId == edge.toPersonId }
            assertEquals(a.generationLevel, b.generationLevel)
        }
    }

    @Test
    fun parentChildEdgeHasFourPoints() {
        val layout = CrownLayout.layout(LayoutTestFixtures.integratedGraph())
        val pcEdges = layout.edges.filter { it.type == EdgeType.PARENT_CHILD }
        assertTrue(pcEdges.isNotEmpty())
        pcEdges.forEach { assertEquals(4, it.points.size) }
    }

    @Test
    fun deterministicLayout() {
        val g = LayoutTestFixtures.integratedGraph()
        assertEquals(CrownLayout.layout(g), CrownLayout.layout(g))
    }

    @Test
    fun orphanPersonPlacedBelowCrownContent() {
        val graph = GenealogyGraph(
            mapOf(
                "a" to Person("a", "a", Gender.MALE),
                "b" to Person("b", "b", Gender.FEMALE),
                "c" to Person("c", "c", Gender.MALE),
                "solo" to Person("solo", "Solo", Gender.MALE),
            ),
            linkedMapOf("f" to Family("f", "a", "b", listOf("c"))),
        )
        val layout = CrownLayout.layout(graph)
        val solo = layout.nodes.first { it.personId == "solo" }
        val others = layout.nodes.filter { it.personId != "solo" }
        assertTrue(others.all { solo.y > it.y })
    }

    @Test
    fun sugiyamaOrphanPersonPlacedBelowMainContent() {
        val graph = GenealogyGraph(
            mapOf(
                "a" to Person("a", "a", Gender.MALE),
                "b" to Person("b", "b", Gender.FEMALE),
                "c" to Person("c", "c", Gender.MALE),
                "solo" to Person("solo", "Solo", Gender.MALE),
            ),
            linkedMapOf("f" to Family("f", "a", "b", listOf("c"))),
        )
        val layout = SugiyamaLayout.layout(graph)
        val solo = layout.nodes.first { it.personId == "solo" }
        val others = layout.nodes.filter { it.personId != "solo" }
        assertTrue(others.all { solo.y > it.y })
    }
}