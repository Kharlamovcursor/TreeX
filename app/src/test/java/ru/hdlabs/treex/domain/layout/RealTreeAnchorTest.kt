package ru.hdlabs.treex.domain.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.hdlabs.treex.domain.graph.Family
import ru.hdlabs.treex.domain.graph.GenealogyGraph
import ru.hdlabs.treex.domain.graph.Gender
import ru.hdlabs.treex.domain.graph.Person

/**
 * Регрессия 1.0.61→1.0.62 на реальном древе владельца (FamilyTree/family/tree.json, 22 чел.):
 * Галина–Владимир (дети Яков, Светлана), Праскофья–Николай (Галина), Евгений–Ирина (Елизавета),
 * Яков–Елизавета (Ксения), Дмитрий–Светлана (Иван, Арина, Мария, Алёна).
 *
 * В 1.0.61 якорный алгоритм давал несогласованные уровни: при якоре Яков (уровень 0)
 * Николай/Праскофья оказывались на 0, а Евгений/Ирина (родители Елизаветы) — на −1,
 * причём сама Елизавета была на 2 (на 3 поколения ниже своих родителей).
 */
class RealTreeAnchorTest {

    private fun p(id: String, male: Boolean = true) =
        Person(id, id, if (male) Gender.MALE else Gender.FEMALE)

    private fun userTree(): GenealogyGraph = GenealogyGraph(
        listOf(
            p("galina", false), p("vladimir"), p("yakov"), p("svetlana", false),
            p("elizaveta", false), p("evgeny"), p("irina", false),
            p("nikolay"), p("praskofya", false), p("dmitry"),
            p("kseniya", false), p("ivan"), p("arina", false), p("maria", false), p("alena", false),
        ).associateBy { it.id },
        linkedMapOf(
            "f1" to Family("f1", "vladimir", "galina", listOf("yakov", "svetlana")),
            "f2" to Family("f2", "evgeny", "irina", listOf("elizaveta")),
            "f3" to Family("f3", "nikolay", "praskofya", listOf("galina")),
            "f4" to Family("f4", "yakov", "elizaveta", listOf("kseniya")),
            "f5" to Family("f5", "dmitry", "svetlana", listOf("ivan", "arina", "maria", "alena")),
        ),
    )

    @Test
    fun anchorYakovCentersThreeGenerations() {
        val levels = GenerationAssigner.assign(userTree(), "yakov")
        assertEquals(0, levels["yakov"])
        // супруги и братья/сёстры — на одной горизонтали с якорем
        assertEquals(0, levels["elizaveta"])
        assertEquals(0, levels["svetlana"])
        assertEquals(0, levels["dmitry"])
        // родители — на строку выше
        assertEquals(-1, levels["vladimir"])
        assertEquals(-1, levels["galina"])
        // родители супруги — на той же линии, что и родители якоря
        assertEquals(-1, levels["evgeny"])
        assertEquals(-1, levels["irina"])
        // деды — выше ещё на строку
        assertEquals(-2, levels["nikolay"])
        assertEquals(-2, levels["praskofya"])
        // дети и племянники — ниже на строку
        assertEquals(1, levels["kseniya"])
        assertEquals(1, levels["ivan"])
        assertEquals(1, levels["alena"])
    }

    @Test
    fun anchorGalinaPutsChildrenBelowParentsAbove() {
        val levels = GenerationAssigner.assign(userTree(), "galina")
        assertEquals(0, levels["galina"])
        assertEquals(0, levels["vladimir"])
        assertEquals(-1, levels["nikolay"])   // родители Галины выше
        assertEquals(-1, levels["praskofya"])
        assertEquals(1, levels["yakov"])      // дети ниже
        assertEquals(1, levels["svetlana"])
        assertEquals(1, levels["elizaveta"])  // жена сына — та же линия, что и сын
        assertEquals(2, levels["kseniya"])    // внуки ещё ниже
    }

    @Test
    fun anchorKseniyaPutsAllAncestorsAbove() {
        val levels = GenerationAssigner.assign(userTree(), "kseniya")
        assertEquals(0, levels["kseniya"])
        assertEquals(-1, levels["yakov"])
        assertEquals(-1, levels["elizaveta"])
        assertEquals(-2, levels["vladimir"])
        assertEquals(-2, levels["galina"])
        assertEquals(-2, levels["evgeny"])
        assertEquals(-2, levels["irina"])
        assertEquals(-3, levels["nikolay"])
        assertEquals(-3, levels["praskofya"])
        // дядя/тётя — на линии родителей
        assertEquals(-1, levels["svetlana"])
        assertEquals(-1, levels["dmitry"])
    }

    @Test
    fun everyChildIsOneLevelBelowItsParents() {
        val g = userTree()
        val levels = GenerationAssigner.assign(g, "yakov")
        g.families.values.forEach { fam ->
            val parentLevels = listOfNotNull(fam.partnerAId, fam.partnerBId).mapNotNull { levels[it] }
            if (parentLevels.isNotEmpty()) {
                fam.childrenIds.forEach { child ->
                    assertEquals(
                        "Ребёнок $child должен быть на 1 ниже родителей семейства ${fam.id}",
                        parentLevels.max() + 1,
                        levels[child],
                    )
                }
            }
        }
    }

    @Test
    fun treeReadyBuildsForRealTreeInBothModes() {
        // TreeReadyBuilder сам прогоняет GenealogyValidator (Read) и LayoutValidator —
        // отсутствие исключения означает валидную сквозную раскладку якорного древа.
        listOf(TreeLayoutMode.VERTICAL, TreeLayoutMode.CROWN).forEach { mode ->
            val ready = ru.hdlabs.treex.ui.tree.TreeReadyBuilder.build(userTree(), mode, "yakov")
            assertEquals(15, ready.graph.persons.size)
            assertTrue("$mode: карточки должны быть размещены", ready.layout.nodes.isNotEmpty())
        }
    }
}
