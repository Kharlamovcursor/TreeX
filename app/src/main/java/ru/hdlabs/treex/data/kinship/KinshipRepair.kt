package ru.hdlabs.treex.data.kinship

import ru.hdlabs.treex.data.local.FamilyChildEntity
import ru.hdlabs.treex.domain.graph.orderedPartnerSlots

/**
 * F1 (план 1.0.61): одноразовая починка повреждённых данных родства.
 *
 * Аналог Gramps «Database Processing / Repair»: старые версии приложения могли оставить
 * в базе висячие ссылки, ребёнка в нескольких семьях или дубли строк. Пока такие данные
 * есть, валидатор режима Save блокирует ЛЮБУЮ запись (включая удаление) — поэтому
 * починка разблокирует операции. Правила согласованы с владельцем 20.12.2026:
 * на ребёнка — одна семья родителей (как в FamilySearch), лишние связи удаляются.
 *
 * 1.0.62: добавлена нормализация порядка партнёров «отец → слот A, мать → слот B».
 * Раньше порядок A/B был произвольным (сортировка по id при импорте/миграции), а
 * валидатор и UI считали partnerA отцом — из-за этого «Отец» и «Мать» в карточке
 * менялись местами (реальное древо владельца: 3 семьи из 5).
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
        /** Убрано самокоронение (партнёр A == партнёр B). */
        val removedSelfMarriages: Int = 0,
        /** Удалено пустых семей (без партнёров и детей). */
        val removedEmptyFamilies: Int = 0,
        /** Переставлены партнёры в семьи: отец в слот A, мать в слот B (1.0.62). */
        val reorderedPartners: Int = 0,
        /** Удалено ссылок «человек — сам себе родитель» (ребёнок совпал с партнёром семьи). */
        val removedSelfParentLinks: Int = 0,
    ) {
        val total: Int
            get() = removedDanglingRefs + removedDuplicateRows + removedExtraChildFamilies +
                removedSelfMarriages + removedEmptyFamilies + reorderedPartners + removedSelfParentLinks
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
                if (removedSelfParentLinks > 0) append(" Ссылок «сам себе родитель»: $removedSelfParentLinks.")
                if (reorderedPartners > 0) append(" Исправлен порядок «отец/мать»: $reorderedPartners.")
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
        var reordered = 0
        var selfParentLinks = 0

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

        // 1а. Порядок партнёров: отец — в слот A, мать — в слот B (по полу).
        val genderOf: (String) -> String? = { id -> data.people[id]?.gender }
        data.families.toMap().forEach { (familyId, fam) ->
            val (a, b) = orderedPartnerSlots(fam.partnerAId, fam.partnerBId, genderOf)
            if (a != fam.partnerAId || b != fam.partnerBId) {
                data.families[familyId] = fam.copy(partnerAId = a, partnerBId = b)
                reordered += 1
            }
        }

        // 2. Висячие, «сам себе родитель» и дублирующиеся строки «ребёнок — семья».
        val kept = mutableListOf<FamilyChildEntity>()
        data.children.forEach { row ->
            if (row.childId !in data.people) {
                dangling += 1
                return@forEach
            }
            val fam = data.families[row.familyId]
            if (fam != null && (row.childId == fam.partnerAId || row.childId == fam.partnerBId)) {
                selfParentLinks += 1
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

        // 3. Одна семья на ребёнка: остаётся семья с обоими партнёрами (если есть),
        //    затем — с наименьшими (position, familyId).
        data.children.groupBy { it.childId }.forEach { (childId, rows) ->
            if (rows.size > 1) {
                val keep = rows.minWithOrNull(
                    compareByDescending<FamilyChildEntity> { row ->
                        val fam = data.families[row.familyId]
                        if (fam == null) 0 else listOfNotNull(fam.partnerAId, fam.partnerBId).size
                    }
                        .thenBy { it.position }
                        .thenBy { it.familyId },
                )!!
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
            reorderedPartners = reordered,
            removedSelfParentLinks = selfParentLinks,
        )
    }
}
