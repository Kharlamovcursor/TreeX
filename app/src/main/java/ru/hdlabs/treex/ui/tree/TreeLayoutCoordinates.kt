package ru.hdlabs.treex.ui.tree

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Layout numbers from [ru.hdlabs.treex.domain.layout] are dp-equivalent (see [LayoutConfig]). */
object TreeLayoutCoordinates {
    fun Dp.toLayoutPx(density: Density): Float = with(density) { toPx() }

    fun layoutDp(value: Float): Dp = value.dp
}
