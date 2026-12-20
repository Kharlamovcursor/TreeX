package ru.hdlabs.treex.data

import ru.hdlabs.treex.data.local.PersonEntity
import ru.hdlabs.treex.domain.graph.GenealogyGraph
import ru.hdlabs.treex.domain.graph.GenealogyGraphMapper
import ru.hdlabs.treex.domain.graph.fatherInFamily
import ru.hdlabs.treex.domain.graph.motherInFamily
import ru.hdlabs.treex.domain.halfSiblingCaption

fun TreeState.genealogyGraph(): GenealogyGraph = GenealogyGraphMapper.fromFamilies(
    people,
    families,
    familyChildren,
)

fun TreeState.halfSiblingCaption(person: PersonEntity, other: PersonEntity): String =
    halfSiblingCaption(person, other, genealogyGraph())

/**
 * 1.0.62: отец/мать определяются по полу партнёров, а не по позиции A/B.
 * Порядок A/B в данных мог быть произвольным (сортировка по id в старых версиях и при
 * импорте), из-за чего «Отец» и «Мать» в карточке менялись местами.
 */
fun GenealogyGraph.fatherIdOf(childId: String): String? =
    familyWhereChild(childId)?.let { fatherInFamily(it) }

fun GenealogyGraph.motherIdOf(childId: String): String? =
    familyWhereChild(childId)?.let { motherInFamily(it) }

fun GenealogyGraph.spousePersonIds(personId: String): List<String> = spousesOf(personId).map { it.id }
