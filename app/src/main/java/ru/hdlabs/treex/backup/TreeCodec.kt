package ru.hdlabs.treex.backup

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import ru.hdlabs.treex.domain.capitalizePersonName
import ru.hdlabs.treex.domain.stableUnionId
import java.security.MessageDigest

object TreeCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        prettyPrint = true
    }

    fun encode(doc: TreeDocument): String = json.encodeToString(normalize(doc))

    fun contentHash(doc: TreeDocument): String {
        val stable = normalize(doc).copy(exportedAtMillis = 0)
        val bytes = json.encodeToString(stable).toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }

    fun decode(text: String): TreeDocument {
        val clean = text.trim().removePrefix("\uFEFF")
        val doc = try {
            json.decodeFromString<TreeDocument>(clean)
        } catch (e: Exception) {
            throw IllegalArgumentException("Файл древа повреждён или это не JSON HDLabs")
        }
        require(doc.format == TreeDocument.FORMAT) {
            "Это не файл древа HDLabs"
        }
        require(doc.version in 1..TreeDocument.VERSION) {
            "Файл создан в более новой версии приложения. Обновите приложение, чтобы не потерять данные."
        }
        require(doc.people.all { it.id.isNotBlank() }) { "В файле есть человек без идентификатора" }
        require(doc.people.map { it.id }.distinct().size == doc.people.size) {
            "В файле повторяются идентификаторы людей"
        }
        return normalize(doc)
    }

    fun normalize(doc: TreeDocument): TreeDocument {
        val ids = doc.people.map { it.id }.toSet()
        val people = doc.people
            .sortedBy { it.id }
            .map { person ->
                person.copy(
                    lastName = capitalizePersonName(person.lastName),
                    birthLastName = capitalizePersonName(person.birthLastName),
                    firstName = capitalizePersonName(person.firstName),
                    middleName = capitalizePersonName(person.middleName),
                    gender = if (person.gender == "m" || person.gender == "f") person.gender else "u",
                    fatherId = person.fatherId?.takeIf { it in ids && it != person.id },
                    motherId = person.motherId?.takeIf { it in ids && it != person.id && it != person.fatherId },
                    photoFile = sanitizePhoto(person.photoFile),
                )
            }
        val genderById = people.associate { it.id to it.gender }

        // 1.0.62: порядок партнёров — по полу (отец в A, мать в B). Раньше normalize сортировал
        // пару по id (min/max), из-за чего при импорте старых файлов и синхронизации отец и мать
        // менялись местами.
        fun ordered(a: String?, b: String?): Pair<String?, String?> {
            if (a != null && b != null) {
                val ga = genderById[a]
                val gb = genderById[b]
                return when {
                    ga == "f" && gb == "m" -> b to a
                    else -> a to b
                }
            }
            if (a != null) return if (genderById[a] == "f") null to a else a to null
            if (b != null) return if (genderById[b] == "m") b to null else null to b
            return null to null
        }

        val unions = doc.unions
            .mapNotNull { union ->
                val rawA = union.partnerAId?.takeIf { it in ids }
                val rawB = union.partnerBId?.takeIf { it in ids }
                if (rawA == null && rawB == null) return@mapNotNull null
                if (rawA != null && rawB != null && rawA == rawB) return@mapNotNull null
                val (a, b) = ordered(rawA, rawB)
                val childIds = union.childIds.filter { it in ids }.distinct().sorted()
                when {
                    a != null && b != null -> UnionRecord(
                        id = union.id.ifBlank { stableUnionId(minOf(a, b), maxOf(a, b)) },
                        partnerAId = a,
                        partnerBId = b,
                        marriedOn = union.marriedOn.trim(),
                        childIds = childIds,
                        unionType = union.unionType.ifBlank { "marriage" },
                    )
                    else -> UnionRecord(
                        id = union.id.ifBlank { "pu-${a ?: b}" },
                        partnerAId = a,
                        partnerBId = b,
                        marriedOn = union.marriedOn.trim(),
                        childIds = childIds,
                        unionType = union.unionType.ifBlank { "marriage" },
                    )
                }
            }
            .groupBy { it.id }
            .map { (_, same) ->
                val first = same.first()
                first.copy(
                    marriedOn = same.firstOrNull { it.marriedOn.isNotBlank() }?.marriedOn.orEmpty(),
                    childIds = same.flatMap { it.childIds }.distinct().sorted(),
                )
            }
            .sortedBy { it.id }
            .toMutableList()

        // Дети из legacy-полей people.fatherId/motherId: старые файлы (до семей) держали
        // потомков только там, а unions шли без childIds. Раньше такие дети терялись при
        // импорте: union с той же парой уже был в списке, и «inferred»-союз пропускался.
        val indexById = mutableMapOf<String, Int>()
        val indexByPair = mutableMapOf<Pair<String, String>, Int>()
        val indexBySolo = mutableMapOf<String, Int>()
        fun reindexChildren() {
            indexById.clear()
            indexByPair.clear()
            indexBySolo.clear()
            unions.forEachIndexed { index, u ->
                indexById[u.id] = index
                val a = u.partnerAId
                val b = u.partnerBId
                if (a != null && b != null) {
                    indexByPair[minOf(a, b) to maxOf(a, b)] = index
                } else {
                    (a ?: b)?.let { indexBySolo[it] = index }
                }
            }
        }
        reindexChildren()
        fun attachChild(unionIndex: Int, childId: String) {
            val u = unions[unionIndex]
            if (childId !in u.childIds) {
                unions[unionIndex] = u.copy(childIds = (u.childIds + childId).distinct().sorted())
            }
        }
        people.forEach { person ->
            val father = person.fatherId
            val mother = person.motherId
            if (father == null && mother == null) return@forEach
            if (father != null && mother != null && father != mother) {
                val id = stableUnionId(minOf(father, mother), maxOf(father, mother))
                val existing = indexById[id]
                    ?: indexByPair[minOf(father, mother) to maxOf(father, mother)]
                if (existing != null) {
                    attachChild(existing, person.id)
                } else {
                    val (a, b) = ordered(father, mother)
                    unions += UnionRecord(
                        id = id,
                        partnerAId = a,
                        partnerBId = b,
                        childIds = listOf(person.id),
                    )
                    reindexChildren()
                }
            } else {
                val solo = father ?: mother!!
                val existing = indexBySolo[solo]
                if (existing != null) {
                    attachChild(existing, person.id)
                } else {
                    val (a, b) = ordered(solo, null)
                    unions += UnionRecord(
                        id = "pu-$solo",
                        partnerAId = a,
                        partnerBId = b,
                        childIds = listOf(person.id),
                    )
                    reindexChildren()
                }
            }
        }
        val allUnions = unions.sortedBy { it.id }

        val familyRecords = doc.families
            .sortedBy { it.id }
            .mapNotNull { family ->
                val rawA = family.partnerAId?.takeIf { it in ids }
                val rawB = family.partnerBId?.takeIf { it in ids }
                if (rawA == null && rawB == null) return@mapNotNull null
                val (a, b) = ordered(rawA, rawB)
                FamilyRecord(
                    id = family.id,
                    partnerAId = a,
                    partnerBId = b,
                    marriedOn = family.marriedOn?.takeIf { it.isNotBlank() },
                    unionType = family.unionType?.takeIf { it.isNotBlank() },
                    childIds = family.childIds.filter { it in ids }.distinct(),
                )
            }

        return doc.copy(
            format = TreeDocument.FORMAT,
            version = TreeDocument.VERSION,
            people = people,
            unions = allUnions,
            families = familyRecords,
        )
    }

    fun sanitizePhoto(path: String): String {
        val normalized = path.replace('\\', '/').removePrefix("/")
        return if (normalized.matches(Regex("photos/[A-Za-z0-9._-]{1,80}"))) normalized else ""
    }
}
