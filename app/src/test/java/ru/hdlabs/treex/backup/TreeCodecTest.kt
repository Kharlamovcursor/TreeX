package ru.hdlabs.treex.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.hdlabs.treex.data.local.PersonEntity
import ru.hdlabs.treex.domain.SpouseDraft
import ru.hdlabs.treex.domain.TreeRules
import ru.hdlabs.treex.domain.mergePerson
import ru.hdlabs.treex.domain.mergeSpouseDrafts
import ru.hdlabs.treex.domain.acceptsAsSpouse
import ru.hdlabs.treex.domain.addSpouseLabel
import ru.hdlabs.treex.domain.spouseNoun
import ru.hdlabs.treex.domain.suggestPatronymic
import ru.hdlabs.treex.update.ReleaseVersionParser

class TreeCodecTest {
    @Test
    fun gedcomRoundTripKeepsRussianNameContactsAndParents() {
        val document = TreeDocument(
            people = listOf(
                PersonRecord(
                    id = "p1",
                    lastName = "Иванов",
                    firstName = "Иван",
                    middleName = "Иванович",
                    gender = "m",
                    birthDate = "1950-01-02",
                    birthPlace = "Казань",
                    email = "ivan@example.com",
                    phone = "+79990001122",
                ),
                PersonRecord(
                    id = "p2",
                    lastName = "Иванова",
                    birthLastName = "Петрова",
                    firstName = "Мария",
                    gender = "f",
                ),
                PersonRecord(
                    id = "p3",
                    lastName = "Иванов",
                    firstName = "Пётр",
                    gender = "m",
                    fatherId = "p1",
                    motherId = "p2",
                ),
            ),
            unions = listOf(UnionRecord("u", "p2", "p1", marriedOn = "1970-05-01")),
        )
        val imported = GedcomCodec.import(GedcomCodec.export(document))
        val ivan = imported.people.first { it.id == "p1" }
        val maria = imported.people.first { it.id == "p2" }
        val child = imported.people.first { it.id == "p3" }
        assertEquals("Иванович", ivan.middleName)
        assertEquals("ivan@example.com", ivan.email)
        assertEquals("+79990001122", ivan.phone)
        assertEquals("1950-01-02", ivan.birthDate)
        assertEquals("Казань", ivan.birthPlace)
        assertEquals("p1", child.fatherId)
        assertEquals("p2", child.motherId)
        assertEquals("Петрова", maria.birthLastName)
        assertEquals(1, imported.unions.size)
        assertEquals("1970-05-01", imported.unions.first().marriedOn)
    }

    @Test
    fun patronymicFollowsRussianNames() {
        assertEquals("Иванович", suggestPatronymic("Иван", "m"))
        assertEquals("Ивановна", suggestPatronymic("Иван", "f"))
        assertEquals("Николаевич", suggestPatronymic("Николай", "m"))
        assertEquals("Львович", suggestPatronymic("Лев", "m"))
        assertEquals("", suggestPatronymic("Иван", "u"))
    }

    @Test
    fun normalizeCapitalizesPersonNames() {
        val document = TreeDocument(
            people = listOf(
                PersonRecord(
                    id = "p1",
                    lastName = "иванов",
                    birthLastName = "петрова",
                    firstName = "иван",
                    middleName = "иванович",
                ),
            ),
        )
        val normalized = TreeCodec.normalize(document).people.single()
        assertEquals("Иванов", normalized.lastName)
        assertEquals("Петрова", normalized.birthLastName)
        assertEquals("Иван", normalized.firstName)
        assertEquals("Иванович", normalized.middleName)
    }

    @Test
    fun newerSchemaIsRejected() {
        val error = runCatching {
            TreeCodec.decode("""{"format":"hdlabs-tree","version":99,"people":[]}""")
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertTrue(error?.message.orEmpty().contains("новой"))
    }

    @Test
    fun gedcomExportsSingleParentUnionWithChild() {
        val document = TreeDocument(
            people = listOf(
                PersonRecord(id = "f", lastName = "Иванов", firstName = "Иван", gender = "m"),
                PersonRecord(id = "c", lastName = "Иванов", firstName = "Пётр", gender = "m", fatherId = "f"),
            ),
            unions = listOf(UnionRecord(id = "pu-f", partnerAId = "f", childIds = listOf("c"))),
        )
        val gedcom = GedcomCodec.export(document)
        assertTrue(gedcom.contains("@f@ INDI"))
        assertTrue(gedcom.contains("@c@ INDI"))
        assertTrue(gedcom.contains("1 HUSB @f@") || gedcom.contains("1 HUSB @F@"))
        assertTrue(gedcom.contains("1 CHIL @c@"))
    }

    @Test
    fun childCannotBecomeParentOfAncestor() {
        val parents = mapOf("a" to (null to null), "b" to ("a" to null))
        assertTrue(TreeRules.createsCycle(parents, "a", "b", null))
        assertTrue(!TreeRules.createsCycle(parents, "b", "a", null))
    }

    @Test
    fun versionTagMatchesAppCode() {
        assertEquals(10000, ReleaseVersionParser.parseVersionCode("v1.0.0", 0))
        assertEquals(10001, ReleaseVersionParser.parseVersionCode("v1.0.1", 0))
        assertEquals(10002, ReleaseVersionParser.parseVersionCode("v1.0.2", 0))
        assertEquals(10004, ReleaseVersionParser.parseVersionCode("v1.0.4", 0))
        assertEquals(10005, ReleaseVersionParser.parseVersionCode("v1.0.5", 0))
        assertEquals(10006, ReleaseVersionParser.parseVersionCode("v1.0.6", 0))
        assertEquals(10010, ReleaseVersionParser.parseVersionCode("v1.0.10", 0))
    }

    @Test
    fun leavingTheFormDoesNotEraseUntouchedSpouseFields() {
        val saved = PersonEntity(
            id = "wife",
            lastName = "Иванова",
            firstName = "Мария",
            phone = "+79990001122",
            email = "maria@example.com",
            gender = "f",
        )
        val blankForm = PersonEntity(id = "wife", firstName = "Мария")
        val merged = mergePerson(saved, blankForm, touched = setOf("firstName"))
        assertEquals("Иванова", merged.lastName)
        assertEquals("+79990001122", merged.phone)
        assertEquals("maria@example.com", merged.email)
        assertEquals("f", merged.gender)

        val kept = mergeSpouseDrafts(
            previous = listOf(SpouseDraft("husband", "2001-05-01")),
            incoming = emptyList(),
            replace = false,
        )
        assertEquals(listOf(SpouseDraft("husband", "2001-05-01")), kept)
    }

    // 1.0.62: старый файл (до семей) хранил детей только в people.fatherId/motherId,
    // а unions шли без childIds — раньше дети терялись при импорте.
    @Test
    fun legacyFileWithParentFieldsKeepsChildrenOnImport() {
        val json = """
            {
              "format": "hdlabs-tree",
              "version": 1,
              "people": [
                {"id": "m", "firstName": "Мария", "gender": "f"},
                {"id": "f", "firstName": "Иван", "gender": "m", "lastName": "Петров"},
                {"id": "c1", "firstName": "Пётр", "gender": "m", "fatherId": "f", "motherId": "m"},
                {"id": "c2", "firstName": "Анна", "gender": "f", "fatherId": "f", "motherId": "m"}
              ],
              "unions": [
                {"id": "u-f-m", "partnerAId": "m", "partnerBId": "f", "marriedOn": ""}
              ]
            }
        """.trimIndent()
        val doc = TreeCodec.decode(json)
        val union = doc.unions.single()
        // порядок партнёров — по полу: отец в A, мать в B (файл хранил наоборот)
        assertEquals("f", union.partnerAId)
        assertEquals("m", union.partnerBId)
        // оба ребёнка из fatherId/motherId попали в семью, а не потерялись
        assertEquals(listOf("c1", "c2"), union.childIds)
    }

    @Test
    fun legacySoloMotherWithoutUnionCreatesFamilyInMotherSlot() {
        val json = """
            {
              "format": "hdlabs-tree",
              "version": 1,
              "people": [
                {"id": "m", "firstName": "Мария", "gender": "f"},
                {"id": "c", "firstName": "Пётр", "gender": "m", "motherId": "m"}
              ],
              "unions": []
            }
        """.trimIndent()
        val doc = TreeCodec.decode(json)
        val union = doc.unions.single()
        assertEquals(null, union.partnerAId)
        assertEquals("m", union.partnerBId)
        assertEquals(listOf("c"), union.childIds)
    }

    @Test
    fun spouseOfferFollowsFocusGender() {
        assertEquals("Супруга", spouseNoun("m"))
        assertEquals("Супруг", spouseNoun("f"))
        assertEquals("Супруг", spouseNoun("u"))
        assertEquals("Добавить супругу", addSpouseLabel("m"))
        assertEquals("Добавить супруга", addSpouseLabel("f"))
        assertEquals("Добавить супруга", addSpouseLabel("u"))
        assertTrue(acceptsAsSpouse("m", "f"))
        assertTrue(!acceptsAsSpouse("m", "m"))
        assertTrue(!acceptsAsSpouse("m", "u"))
        assertTrue(acceptsAsSpouse("f", "m"))
        assertTrue(!acceptsAsSpouse("f", "f"))
        assertTrue(acceptsAsSpouse("u", "m"))
        assertTrue(acceptsAsSpouse("u", "f"))
        assertTrue(acceptsAsSpouse("u", "u"))
    }
}
