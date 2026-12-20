package ru.hdlabs.treex.data.kinship

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.hdlabs.treex.data.local.FamilyChildEntity
import ru.hdlabs.treex.data.local.FamilyEntity
import ru.hdlabs.treex.data.local.PersonEntity

/**
 * F1 (план 1.0.61): починка повреждённых данных родства — чистая функция,
 * без БД. Правила согласованы с владельцем: одна семья на ребёнка.
 */
class KinshipRepairTest {

    private fun person(id: String, gender: String = "u") = PersonEntity(id = id, gender = gender)

    private fun data(
        people: List<PersonEntity>,
        families: List<FamilyEntity>,
        children: List<FamilyChildEntity>,
    ) = MutableKinshipData(
        people = people.associateBy { it.id }.toMutableMap(),
        families = families.associateBy { it.id }.toMutableMap(),
        children = children.toMutableList(),
    )

    @Test
    fun cleanDataStaysUntouched() {
        val d = data(
            listOf(person("a"), person("b"), person("c")),
            listOf(FamilyEntity("f1", "a", "b")),
            listOf(FamilyChildEntity("f1", "c", 0)),
        )
        val report = KinshipRepair.repair(d)
        assertFalse(report.hasChanges)
        assertEquals(1, d.families.size)
        assertEquals(1, d.children.size)
    }

    @Test
    fun danglingPartnerRefRemoved() {
        val d = data(
            listOf(person("a")),
            listOf(FamilyEntity("f1", "a", "ghost")),
            emptyList(),
        )
        val report = KinshipRepair.repair(d)
        assertEquals(1, report.removedDanglingRefs)
        assertEquals("a", d.families["f1"]!!.partnerAId)
        assertNull(d.families["f1"]!!.partnerBId)
    }

    @Test
    fun selfMarriageFixed() {
        val d = data(
            listOf(person("a")),
            listOf(FamilyEntity("f1", "a", "a")),
            emptyList(),
        )
        val report = KinshipRepair.repair(d)
        assertEquals(1, report.removedSelfMarriages)
        assertEquals("a", d.families["f1"]!!.partnerAId)
        assertNull(d.families["f1"]!!.partnerBId)
    }

    @Test
    fun danglingChildRowRemoved() {
        val d = data(
            listOf(person("a")),
            listOf(FamilyEntity("f1", "a")),
            listOf(FamilyChildEntity("f1", "ghost", 0)),
        )
        val report = KinshipRepair.repair(d)
        assertEquals(1, report.removedDanglingRefs)
        assertTrue(d.children.isEmpty())
    }

    @Test
    fun duplicateChildRowRemoved() {
        val d = data(
            listOf(person("a"), person("c")),
            listOf(FamilyEntity("f1", "a")),
            listOf(FamilyChildEntity("f1", "c", 0), FamilyChildEntity("f1", "c", 1)),
        )
        val report = KinshipRepair.repair(d)
        assertEquals(1, report.removedDuplicateRows)
        assertEquals(1, d.children.size)
    }

    @Test
    fun oneFamilyPerChildKeepsLowestPosition() {
        val d = data(
            listOf(person("a"), person("b"), person("c")),
            listOf(FamilyEntity("f1", "a", "b"), FamilyEntity("f2", "a", "b")),
            listOf(
                FamilyChildEntity("f2", "c", 0),
                FamilyChildEntity("f1", "c", 0),
            ),
        )
        val report = KinshipRepair.repair(d)
        assertEquals(1, report.removedExtraChildFamilies)
        val rows = d.children.filter { it.childId == "c" }
        assertEquals(1, rows.size)
        assertEquals("f1", rows[0].familyId)
        // Семьи f1 и f2 остались (у обеих есть партнёры).
        assertEquals(2, d.families.size)
    }

    @Test
    fun emptyFamilyRemoved() {
        val d = data(
            listOf(person("a")),
            listOf(FamilyEntity("f1", "a"), FamilyEntity("f2")),
            emptyList(),
        )
        val report = KinshipRepair.repair(d)
        assertEquals(1, report.removedEmptyFamilies)
        assertEquals(1, d.families.size)
        assertEquals("f1", d.families.keys.first())
    }

    @Test
    fun childrenRenumberedAfterRepair() {
        val d = data(
            listOf(person("a"), person("b"), person("c1"), person("c2")),
            listOf(FamilyEntity("f1", "a", "b")),
            listOf(FamilyChildEntity("f1", "c1", 5), FamilyChildEntity("f1", "c2", 9)),
        )
        KinshipRepair.repair(d)
        val rows = d.childrenOf("f1")
        assertEquals(listOf(0, 1), rows.map { it.position })
    }

    @Test
    fun combinedBrokenDataFullyRepaired() {
        // Всё сразу: висячий партнёр, самокоронение, висячий ребёнок, дубль,
        // ребёнок в двух семьях, пустая семья.
        val d = data(
            listOf(person("a"), person("b"), person("c")),
            listOf(
                FamilyEntity("f1", "ghost", "ghost"),
                FamilyEntity("f2", "a", "b"),
                FamilyEntity("f3"),
            ),
            listOf(
                FamilyChildEntity("f2", "ghost", 0),
                FamilyChildEntity("f2", "c", 0),
                FamilyChildEntity("f2", "c", 1),
            ),
        )
        val report = KinshipRepair.repair(d)
        assertTrue(report.hasChanges)
        // f1: оба партнёра висячие → семья пуста → удалена; f3: пустая → удалена.
        assertEquals(setOf("f2"), d.families.keys)
        // Ребёнок c: дубль удалён, висячий ghost удалён → одна строка.
        assertEquals(1, d.children.size)
        assertEquals("c", d.children[0].childId)
        assertEquals("f2", d.children[0].familyId)
    }

    // 1.0.62: «Отец/Мать» — по полу, а не по позиции A/B.

    @Test
    fun partnersReorderedSoFatherIsFirst() {
        val d = data(
            listOf(person("mother", "f"), person("father", "m"), person("child")),
            listOf(FamilyEntity("f1", "mother", "father")),
            listOf(FamilyChildEntity("f1", "child", 0)),
        )
        val report = KinshipRepair.repair(d)
        assertEquals(1, report.reorderedPartners)
        val fam = d.families["f1"]!!
        assertEquals("father", fam.partnerAId)
        assertEquals("mother", fam.partnerBId)
    }

    @Test
    fun soloMotherMovesToMotherSlot() {
        val d = data(
            listOf(person("m", "f"), person("child")),
            listOf(FamilyEntity("f1", "m", null)),
            listOf(FamilyChildEntity("f1", "child", 0)),
        )
        val report = KinshipRepair.repair(d)
        assertEquals(1, report.reorderedPartners)
        assertNull(d.families["f1"]!!.partnerAId)
        assertEquals("m", d.families["f1"]!!.partnerBId)
    }

    @Test
    fun soloFatherMovesToFatherSlot() {
        val d = data(
            listOf(person("f", "m"), person("child")),
            listOf(FamilyEntity("f1", null, "f")),
            listOf(FamilyChildEntity("f1", "child", 0)),
        )
        val report = KinshipRepair.repair(d)
        assertEquals(1, report.reorderedPartners)
        assertEquals("f", d.families["f1"]!!.partnerAId)
        assertNull(d.families["f1"]!!.partnerBId)
    }

    @Test
    fun alreadyCorrectPartnerOrderIsUntouched() {
        val d = data(
            listOf(person("father", "m"), person("mother", "f"), person("child")),
            listOf(FamilyEntity("f1", "father", "mother")),
            listOf(FamilyChildEntity("f1", "child", 0)),
        )
        val report = KinshipRepair.repair(d)
        assertFalse(report.hasChanges)
        assertEquals(0, report.reorderedPartners)
    }

    @Test
    fun selfParentChildRowRemoved() {
        val d = data(
            listOf(person("a", "m"), person("c")),
            listOf(FamilyEntity("f1", "a", null)),
            listOf(
                FamilyChildEntity("f1", "c", 0),
                FamilyChildEntity("f1", "a", 1),
            ),
        )
        val report = KinshipRepair.repair(d)
        assertEquals(1, report.removedSelfParentLinks)
        assertEquals(listOf("c"), d.children.filter { it.familyId == "f1" }.map { it.childId })
    }
}