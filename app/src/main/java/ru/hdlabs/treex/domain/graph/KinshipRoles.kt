package ru.hdlabs.treex.domain.graph

/**
 * Роли партнёров семьи.
 *
 * Конвенция: слот A — «отец» (мужчина), слот B — «мать» (женщина). Исторически порядок A/B
 * в хранилище и в синхронизации мог быть произвольным (сортировка по id при импорте и в
 * старых версиях), поэтому роль при чтении определяется по полу (как уже делали
 * [ru.hdlabs.treex.domain.siblingGroupsOf]), а при записи порядок нормализуется (1.0.62).
 * Если пол не определяется — сохраняется исходный порядок.
 */

fun GenealogyGraph.fatherInFamily(fam: Family): String? {
    val a = fam.partnerAId
    val b = fam.partnerBId
    return when {
        a != null && person(a)?.gender == Gender.MALE -> a
        b != null && person(b)?.gender == Gender.MALE -> b
        else -> a
    }
}

fun GenealogyGraph.motherInFamily(fam: Family): String? {
    val a = fam.partnerAId
    val b = fam.partnerBId
    return when {
        a != null && person(a)?.gender == Gender.FEMALE -> a
        b != null && person(b)?.gender == Gender.FEMALE -> b
        else -> b
    }
}

/**
 * Нормализованный порядок партнёров для хранения: отец в A, мать в B.
 * При неопределённом/одинаковом поле возвращает исходный порядок.
 */
fun orderedPartnerSlots(
    partnerAId: String?,
    partnerBId: String?,
    genderOf: (String) -> String?,
): Pair<String?, String?> {
    if (partnerAId == null && partnerBId == null) return null to null
    if (partnerAId != null && partnerBId == null) {
        return if (genderOf(partnerAId) == "f") null to partnerAId else partnerAId to null
    }
    if (partnerAId == null && partnerBId != null) {
        return if (genderOf(partnerBId) == "m") partnerBId to null else null to partnerBId
    }
    val a = partnerAId!!
    val b = partnerBId!!
    val ga = genderOf(a)
    val gb = genderOf(b)
    return when {
        ga == "m" && gb == "f" -> a to b
        ga == "f" && gb == "m" -> b to a
        else -> a to b
    }
}
