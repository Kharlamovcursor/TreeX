package ru.hdlabs.treex.ui.tree

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import ru.hdlabs.treex.domain.layout.LayoutNode
import ru.hdlabs.treex.ui.tree.TreeLayoutCoordinates.layoutDp

object TreeLayoutHitTest {

    /** Viewport px → content px (same space as [TreeCanvas] offsets before [graphicsLayer] scale). */
    fun contentPxFromViewport(viewportPoint: Offset, transform: CanvasTransform): Offset =
        Offset(
            (viewportPoint.x - transform.offsetX) / transform.scale,
            (viewportPoint.y - transform.offsetY) / transform.scale,
        )

    fun hitPersonId(
        viewportPoint: Offset,
        transform: CanvasTransform,
        nodes: List<LayoutNode>,
        density: Density,
    ): String? {
        val p = contentPxFromViewport(viewportPoint, transform)
        return nodes.firstOrNull { node ->
            val left = with(density) { layoutDp(node.x).toPx() }
            val top = with(density) { layoutDp(node.y).toPx() }
            val right = with(density) { layoutDp(node.x + node.width).toPx() }
            val bottom = with(density) { layoutDp(node.y + node.height).toPx() }
            p.x in left..right && p.y in top..bottom
        }?.personId
    }

    fun hitOpenLinkSlot(
        viewportPoint: Offset,
        transform: CanvasTransform,
        slots: List<OpenLinkSlotState>,
        density: Density,
    ): OpenLinkSlotState? {
        val p = contentPxFromViewport(viewportPoint, transform)
        return slots.firstOrNull { slot ->
            val left = with(density) { layoutDp(slot.x).toPx() }
            val top = with(density) { layoutDp(slot.y).toPx() }
            val right = with(density) { layoutDp(slot.x + slot.width).toPx() }
            val bottom = with(density) { layoutDp(slot.y + slot.height).toPx() }
            p.x in left..right && p.y in top..bottom
        }
    }
}
