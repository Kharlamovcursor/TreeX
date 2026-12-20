package ru.hdlabs.treex.data.kinship

import ru.hdlabs.treex.data.local.FamilyChildEntity

/**
 * F1 (план 1.0.61): одноразовая починка повреждённых данных родства.
 *
 * Аналог Gramps «Database Processing / Repair»: старые версии приложения могли оставить
 * в базе висячие ссылки, ребёнка в нескольких семьях или дубли строк. Пока такие данные
 * есть, валидатор режима Save блокирует ЛЮБУЮ запись (включая удаление) — поэтому
 * починка разблокирует операции. Правила согласованы с владельцем 20.12.2026:
 * на ребёнка — одна семья родителей (как в FamilySearch), лишние связи удаляются.
 *
 * Функция чистая: работает над [MutableKinshipData], ничего не пишет сама.
 * (internal: [MutableKinshipData] — internal тип.)
 */
internal object KinshipRepair {

    data class Report(
        /** Удалено висячих ссылок на несуществующих людей (партнёры и дети). */
        val removedDanglingRefs: Int = 0,
        /** Удалено дублей строк «ребёнок в одной и той же семье». */
        val removedDuplicateRows: Int = 0,
        /** Удалено лишних семей у ребёнка, состоящего в нескольких семьях (оставлена одна). */
        val removedExtraChildFamilies: Int = 0,
        /** Убрано самокорронение (партнёр A == партнёр B). */
        val removedSelfMarriages: Int = 0,
        /** Удало пустых семей (без партнёров и детей). */
        val removedEmptyFamilies: Int = 0,
    ) {
        val total: Int
            get() = removedDanglingRefs + removedDuplicateRows + removedExtraChildFamilies +
                removedSelfMarriages + removedEmptyFamilies
        val hasChanges: Boolean get() = total > 0

        /** Человекочитаемая сводка для экрана настроек. */
        fun summary(): String = if (!hasChanges) {
            "Починка не требуется: данные родства корректны."
        } else {
            buildString {
                append("Починено записей: $total.")
                if (removedDanglingRefs > 0) append(" Удалено висячих ссылок: $removedDanglingRefs.")
                if (removedDuplicateRows > 0) append(" Удалено дублей связей: $removedDuplicateRows.")
                if (removedExtraChildFamilies > 0) append(" Лишних семей у детей: $removedExtraChildFamilies.")
                if (removedSelfMarriages > 0) append(" Самокоронений: $removedSelfMarriages.")
                if (removedEmptyFamilies > 0) append(" Пустых семей: $removedEmptyFamilies.")
            }
        }
    }

    fun repair(data: MutableKinshipData): Report {
        var dangling = 0
        var duplicates = 0
        var extraFamilies = 0
        var selfMarriages = 0
        var emptyFamilies = 0

        // 1. Висячие партнёрские ссылки и «брак на себя».
        data.families.toMap().forEach { (familyId, fam) ->
            var updated = fam
            if (updated.partnerAId != null && updated.partnerAId !in data.people) {
                updated = updated.copy(partnerAId = null)
                dangling += 1
            }
            if (updated.partnerBId != null && updated.partnerBId !in data.people) {
                updated = updated.copy(partnerBId = null)
                dangling += 1
            }
            if (updated.partnerAId != null && updated.partnerAId == updated.partnerBId) {
                updated = updated.copy(partnerBId = null)
                selfMarriages += 1
            }
            data.families[familyId] = updated
        }

        // 2. Висячие и дублирующиеся строки «ребёнок — семья».
        val kept = mutableListOf<FamilyChildEntity>()
        data.children.forEach { row ->
            if (row.childId !in data.people) {
                dangling += 1
                return@forEach
            }
            if (kept.any { it.familyId == row.familyId && it.childId == row.childId }) {
                duplicates += 1
                return@forEach
            }
            kept += row
        }
        data.children.clear()
        data.children.addAll(kept)

        // 3. Одна семья на ребёнка: остаётся связь с наименьшим (position, familyId).
        data.children.groupBy { it.childId }.forEach { (childId, rows) ->
            if (rows.size > 1) {
                val keep = rows.minWithOrNull(compareBy({ it.position }, { it.familyId }))!!
                val removed = data.children.removeAll { it.childId == childId && it !== keep }
                extraFamilies += if (removed) rows.size - 1 else 0
            }
        }

        // 4. Пустые семьи (ни партнёров, ни детей) удаляются.
        data.families.keys.toList().forEach { familyId ->
            val fam = data.families[familyId] ?: return@forEach
            val hasChildren = data.children.any { it.familyId == familyId }
            if (fam.partnerAId == null && fam.partnerBId == null && !hasChildren) {
                data.families.remove(familyId)
                emptyFamilies += 1
            }
        }

        // 5. Нумерация детей внутри семей — по порядку (порядок рождения).
        data.families.keys.forEach { familyId -> data.renumberChildren(familyId) }

        return Report(
            removedDanglingRefs = dangling,
            removedDuplicateRows = duplicates,
            removedExtraChildFamilies = extraFamilies,
            removedSelfMarriages = selfMarriages,
            removedEmptyFamilies = emptyFamilies,
        )
    }
}