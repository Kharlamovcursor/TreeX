package ru.hdlabs.treex.domain.layout

/**
 * Способ раскладки древа на канвасе. Сохраняется в настройках ([ru.hdlabs.treex.data.settings.AppSettings]).
 */
enum class TreeLayoutMode {
    /** Вертикальная схема: поколения рядами, семейные блоки колонками (Sugiyama). */
    VERTICAL,

    /** Радиальная «крона»: корневая семья в центре, поколения кольцами вокруг неё. */
    CROWN,
}