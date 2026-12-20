package ru.hdlabs.treex.domain.layout

import ru.hdlabs.treex.domain.graph.GenealogyGraph

/**
 * Присваивает целые уровни поколений.
 *
 * F4 (план 1.0.61): если задан якорь ([anchorId]), отсчёт идёт от него (уровень 0):
 * родители — выше (−1, −2…), дети — ниже (+1, +2…). Это согласованная с владельцем
 * схема «супруги на одной горизонтальной линии, предки сверху, потомки снизу»
 * (аналог Gramps Graph View / FamilySearch: якорь — выбранная карточка).
 * Без якоря корнями считаются люди без семьи родителей (раньше корнем ошибочно
 * считался ребёнок из семьи без партнёров — он попадал в ряд родителей).
 * Партнёры всегда выравниваются на один уровень (max пары).
 *
 * Уровни могут быть отрицательными: [SugiyamaLayout] нормирует их относительно
 * minLevel, поэтому якорный ярус оказывается посередине канваса.
 */
object GenerationAssigner {

    fun assign(graph: GenealogyGraph, anchorId: String? = null): Map<String, Int> {
        val personIds = graph.persons.keys.sorted()
        val levels = mutableMapOf<String, Int>()
        // Защита от циклов (валидатор режим Save их и так блокирует, но раскладка
        // не должна зациклиться на повреждённых данных до показавшегося сообщения).
        val guard = personIds.size * 8 + 8

        fun relax(queue: ArrayDeque<String>) {
            var steps = 0
            while (queue.isNotEmpty() && steps++ < guard) {
                val id = queue.removeFirst()
                val base = levels[id] ?: continue
                graph.childrenOf(id).sortedBy { it.id }.forEach { child ->
                    val want = base + 1
                    val prev = levels[child.id]
                    if (prev == null || want > prev) {
                        levels[child.id] = want
                        queue.add(child.id)
                    }
                }
                graph.parentsOf(id).sortedBy { it.id }.forEach { parent ->
                    val want = base - 1
                    val prev = levels[parent.id]
                    if (prev == null || want < prev) {
                        levels[parent.id] = want
                        queue.add(parent.id)
                    }
                }
            }
        }

        // 1. Якорь — уровень 0; затем все люди без семьи родителей — тоже корни (0).
        val queue = ArrayDeque<String>()
        if (anchorId != null && anchorId in graph.persons) {
            levels[anchorId] = 0
            queue.add(anchorId)
        }
        personIds.forEach { id ->
            if (id !in levels && graph.familyWhereChild(id) == null) {
                levels[id] = 0
                queue.add(id)
            }
        }
        if (queue.isEmpty() && personIds.isNotEmpty()) {
            levels[personIds.first()] = 0
            queue.add(personIds.first())
        }
        relax(queue)

        // 2. Недостиженные люди (изолированные компоненты без корней) — корень 0 и релаксация.
        personIds.filter { it !in levels }.forEach { start ->
            if (start in levels) return@forEach
            levels[start] = 0
            val q2 = ArrayDeque<String>()
            q2.add(start)
            relax(q2)
        }

        personIds.forEach { id ->
            if (id !in levels) levels[id] = 0
        }

        repeat(personIds.size.coerceAtLeast(1)) {
            alignSpouses(graph, levels)
        }

        personIds.forEach { id ->
            val parentMax = graph.parentsOf(id).mapNotNull { levels[it.id] }.maxOrNull()
            if (parentMax != null) {
                val want = parentMax + 1
                val cur = levels[id] ?: 0
                if (want > cur) levels[id] = want
            }
        }
        alignSpouses(graph, levels)

        return personIds.associateWith { levels[it] ?: 0 }
    }

    private fun alignSpouses(graph: GenealogyGraph, levels: MutableMap<String, Int>) {
        graph.families.values.sortedBy { it.id }.forEach { fam ->
            val partners = listOfNotNull(fam.partnerAId, fam.partnerBId)
            if (partners.isEmpty()) return@forEach
            val assigned = partners.mapNotNull { levels[it] }
            if (assigned.isEmpty()) {
                levels[partners.first()] = 0
                return@forEach
            }
            val target = assigned.max()
            partners.forEach { levels[it] = target }
        }
    }
}