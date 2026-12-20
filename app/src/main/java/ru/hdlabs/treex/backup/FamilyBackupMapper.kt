package ru.hdlabs.treex.backup

import ru.hdlabs.treex.data.local.FamilyChildEntity
import ru.hdlabs.treex.data.local.FamilyEntity
import ru.hdlabs.treex.data.local.PersonEntity
import ru.hdlabs.treex.domain.graph.GenealogyGraphMapper
import ru.hdlabs.treex.domain.graph.fatherInFamily
import ru.hdlabs.treex.domain.graph.motherInFamily

/**
 * Canonical storage: [FamilyEntity] + [FamilyChildEntity].
 * [UnionRecord] is wire projection for JSON Git sync only (see [TreeRepository.readLocked]).
 */
object FamilyBackupMapper {

    fun toUnionRecords(
        families: List<FamilyEntity>,
        children: List<FamilyChildEntity>,
    ): List<UnionRecord> {
        val byFamily = children.groupBy { it.familyId }.mapValues { (_, rows) ->
            rows.sortedBy { it.position }.map { it.childId }
        }
        return families.sortedBy { it.id }.map { fam ->
            UnionRecord(
                id = fam.id,
                partnerAId = fam.partnerAId,
                partnerBId = fam.partnerBId,
                marriedOn = fam.marriedOn.orEmpty(),
                childIds = byFamily[fam.id].orEmpty(),
                unionType = fam.unionType?.ifBlank { null } ?: "marriage",
            )
        }
    }

    fun toFamilyRecords(
        families: List<FamilyEntity>,
        children: List<FamilyChildEntity>,
    ): List<FamilyRecord> {
        val byFamily = children.groupBy { it.familyId }.mapValues { (_, rows) ->
            rows.sortedBy { it.position }.map { it.childId }
        }
        return families.sortedBy { it.id }.map { fam ->
            FamilyRecord(
                id = fam.id,
                partnerAId = fam.partnerAId,
                partnerBId = fam.partnerBId,
                marriedOn = fam.marriedOn,
                unionType = fam.unionType,
                childIds = byFamily[fam.id].orEmpty(),
            )
        }
    }

    fun fromUnionRecords(unions: List<UnionRecord>): Pair<List<FamilyEntity>, List<FamilyChildEntity>> {
        val families = unions.sortedBy { it.id }.map { u ->
            FamilyEntity(
                id = u.id,
                partnerAId = u.partnerAId,
                partnerBId = u.partnerBId,
                marriedOn = u.marriedOn.takeIf { it.isNotBlank() },
                unionType = u.unionType.takeIf { it.isNotBlank() },
            )
        }
        val children = unions.flatMap { u ->
            u.childIds.mapIndexed { index, childId ->
                FamilyChildEntity(u.id, childId, index)
            }
        }
        return families to children
    }

    fun fromFamilyRecords(records: List<FamilyRecord>): Pair<List<FamilyEntity>, List<FamilyChildEntity>> {
        val families = records.sortedBy { it.id }.map { r ->
            FamilyEntity(
                id = r.id,
                partnerAId = r.partnerAId,
                partnerBId = r.partnerBId,
                marriedOn = r.marriedOn?.takeIf { it.isNotBlank() },
                unionType = r.unionType?.takeIf { it.isNotBlank() },
            )
        }
        val children = records.flatMap { r ->
            r.childIds.mapIndexed { index, childId ->
                FamilyChildEntity(r.id, childId, index)
            }
        }
        return families to children
    }

    fun enrichPeopleWithLegacyParentFields(
        people: List<PersonRecord>,
        families: List<FamilyEntity>,
        children: List<FamilyChildEntity>,
    ): List<PersonRecord> {
        val graph = GenealogyGraphMapper.fromFamilies(
            people.map { it.toEntityStub() },
            families,
            children,
        )
        return people.map { person ->
            val fam = graph.familyWhereChild(person.id) ?: return@map person
            // 1.0.62: отец/мать — по полу партнёров (как в [ru.hdlabs.treex.domain.graph.KinshipRoles]),
            // а не по позиции A/B: порядок A/B в старых данных произвольный.
            val fatherId = graph.fatherInFamily(fam)?.takeIf { it != person.id }
            val motherId = graph.motherInFamily(fam)?.takeIf { it != person.id && it != fatherId }
            person.copy(
                fatherId = fatherId,
                motherId = motherId,
            )
        }
    }

    private fun PersonRecord.toEntityStub() = PersonEntity(
        id = id,
        lastName = lastName,
        birthLastName = birthLastName,
        firstName = firstName,
        middleName = middleName,
        gender = gender,
        birthDate = birthDate,
        deathDate = deathDate,
        birthPlace = birthPlace,
        email = email,
        phone = phone,
        photoFile = photoFile,
        notes = notes,
        vacant = vacant,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis,
    )
}
