package ru.hdlabs.treex.domain.layout

import ru.hdlabs.treex.domain.graph.GenealogyGraph

/**
 * Присваивает целые уровни поколений.
 *
 * Два режима:
 *  - С якорем ([anchorId] задан и есть в древе): якорь — уровень 0, предки выше
 *    (−1, −2…), потомки ниже (+1, +2…), супруги на одном уровне. Раскладка строится
 *    распространением ограничений «супруги равны», «ребёнок = max(родителей) + 1»,
 *    «родитель = ребёнок − 1» ОТ ЯКОРЯ (а не от корней).
 *  - Без якоря: прежняя раскладка сверху вниз (корни — люди без семьи родителей —
 *    уровень 0, дети ниже, супруги выравниваются по max пары).
 *
 * 1.0.62: исправлен алгоритм якорного режима. В 1.0.61 корни ТОЖЕ ставились в 0 и
 * «растаскивали» уровни: родители супруги якоря оказывались на несогласованных ярусах
 * (например, Евгений/Ирина на −1, а их дочь Елизавета — на 2). Проверено на реальном
 * древе владельца (22 чел.).
 */
object GenerationAssigner {

    fun assign(graph: GenealogyGraph, anchorId: String? = null): Map<String, Int> {
        val personIds = graph.persons.keys.sorted()
        if (personIds.isEmpty()) return emptyMap()
        val anchor = anchorId?.takeIf { it in graph.persons }
        val levels = if (anchor != null) assignFromAnchor(graph, anchor) else assignTopDown(graph, personIds)
        return personIds.associateWith { levels[it] ?: 0 }
    }

    /**
     * Якорный режим. Уровни могут быть отрицательными (предки); [SugiyamaLayout] нормирует
     * их относительно minLevel, поэтому предки оказываются строками выше якоря, потомки — ниже.
     */
    private fun assignFromAnchor(graph: GenealogyGraph, anchorId: String): Map<String, Int> {
        val levels = mutableMapOf(anchorId to 0)
        val families = graph.families.values.sortedBy { it.id }
        val guard = graph.persons.size * 8 + 8
        var iterations = 0
        var changed = true

        // Уровни только растут (или назначаются впервые) — цикл сходится за число поколений.
        while (changed && iterations < guard) {
            changed = false
            iterations++

            // 1) Супруги — на одном уровне.
            families.forEach { fam ->
                val partners = listOfNotNull(fam.partnerAId, fam.partnerBId).filter { it in graph.persons }
                val assigned = partners.mapNotNull { levels[it] }
                if (assigned.isEmpty()) return@forEach
                val target = assigned.max()
                partners.forEach { partner ->
                    if (levels[partner] != target) {
                        levels[partner] = target
                        changed = true
                    }
                }
            }

            // 2) Дети — на поколение ниже родителей.
            families.forEach { fam ->
                val parentLevels = listOfNotNull(fam.partnerAId, fam.partnerBId).mapNotNull { levels[it] }
                if (parentLevels.isEmpty()) return@forEach
                val want = parentLevels.max() + 1
                fam.childrenIds.forEach { childId ->
                    val cur = levels[childId]
                    if (cur == null || cur < want) {
                        levels[childId] = want
                        changed = true
                    }
                }
            }

            // 3) Родители ребёнка — на поколение выше (только если ещё не назначены).
            families.forEach { fam ->
                val partners = listOfNotNull(fam.partnerAId, fam.partnerBId).filter { it in graph.persons }
                if (partners.isEmpty()) return@forEach
                fam.childrenIds.forEach { childId ->
                    val childLevel = levels[childId] ?: return@forEach
                    partners.forEach { parentId ->
                        if (parentId !in levels) {
                            levels[parentId] = childLevel - 1
                            changed = true
                        }
                    }
                }
            }
        }

        // 4) Недостиженные компоненты (не связанные с якорем) — обычная раскладка сверху вниз.
        val remaining = graph.persons.keys.sorted().filter { it !in levels }
        if (remaining.isNotEmpty()) {
            val queue = ArrayDeque<String>()
            remaining.forEach { id ->
                if (graph.familyWhereChild(id) == null) {
                    levels[id] = 0
                    queue.add(id)
                }
            }
            if (queue.isEmpty()) {
                levels[remaining.first()] = 0
                queue.add(remaining.first())
            }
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
            }
        }
        graph.persons.keys.forEach { if (it !in levels) levels[it] = 0 }

        // 5) Финальные гарантии согласованности.
        repeat(graph.persons.size.coerceAtLeast(1)) { alignSpouses(graph, levels) }
        graph.persons.keys.sorted().forEach { id ->
            val parentMax = graph.parentsOf(id).mapNotNull { levels[it.id] }.maxOrNull()
            if (parentMax != null) {
                val want = parentMax + 1
                val cur = levels[id] ?: 0
                if (want > cur) levels[id] = want
            }
        }
        alignSpouses(graph, levels)
        return levels
    }

    /** Прежняя (без якоря) раскладка сверху вниз — сохранена для совместимости. */
    private fun assignTopDown(graph: GenealogyGraph, personIds: List<String>): MutableMap<String, Int> {
        val levels = mutableMapOf<String, Int>()

        val queue = ArrayDeque<String>()
        personIds.filter { graph.familyWhereChild(it) == null }.forEach { id ->
            levels[id] = 0
            queue.add(id)
        }
        if (queue.isEmpty() && personIds.isNotEmpty()) {
            val first = personIds.first()
            levels[first] = 0
            queue.add(first)
        }

        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            val base = levels[id] ?: 0
            graph.childrenOf(id).sortedBy { it.id }.forEach { child ->
                val next = base + 1
                val prev = levels[child.id]
                if (prev == null || next > prev) {
                    levels[child.id] = next
                    queue.add(child.id)
                }
            }
        }

        personIds.forEach { id ->
            if (id !in levels) {
                val parentLevels = graph.parentsOf(id).mapNotNull { levels[it.id] }
                levels[id] = if (parentLevels.isEmpty()) 0 else parentLevels.max() + 1
            }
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

        return levels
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
