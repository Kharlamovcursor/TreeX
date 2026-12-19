package ru.hdlabs.treex.ui.tree

import ru.hdlabs.treex.domain.graph.GenealogyGraph
import ru.hdlabs.treex.domain.layout.FamilyBlock
import ru.hdlabs.treex.domain.layout.LayoutConfig
import ru.hdlabs.treex.domain.layout.TreeLayout
import ru.hdlabs.treex.domain.layout.TreeLayoutMode
import kotlin.math.hypot

internal object OpenLinkSlots {
    fun fromLayout(
        graph: GenealogyGraph,
        layout: TreeLayout,
        mode: TreeLayoutMode = TreeLayoutMode.VERTICAL,
    ): List<OpenLinkSlotState> =
        layout.familyBlocks.mapNotNull { block ->
            val fam = graph.family(block.familyId) ?: return@mapNotNull null
            when {
                fam.partnerAId == null && fam.partnerBId != null -> {
                    if (mode == TreeLayoutMode.CROWN) {
                        val anchorCenter = nodeCenter(layout, fam.partnerBId!!)
                        val t = tangentFromHub(block, anchorCenter)
                        slot(
                            block, fam.partnerBId!!, RelativeKind.SPOUSE, "slot-a-${block.familyId}",
                            block.centerX - t.first * 155f - LayoutConfig.slotWidth / 2f,
                            block.centerY() - t.second * 155f - LayoutConfig.nodeHeight / 2f,
                        )
                    } else {
                        slot(
                            block, fam.partnerBId!!, RelativeKind.SPOUSE, "slot-a-${block.familyId}",
                            block.centerX - LayoutConfig.nodeWidth - LayoutConfig.spouseGap,
                            block.topY,
                        )
                    }
                }
                fam.partnerBId == null && fam.partnerAId != null -> {
                    if (mode == TreeLayoutMode.CROWN) {
                        val anchorCenter = nodeCenter(layout, fam.partnerAId!!)
                        val t = tangentFromHub(block, anchorCenter)
                        slot(
                            block, fam.partnerAId!!, RelativeKind.SPOUSE, "slot-b-${block.familyId}",
                            block.centerX + t.first * 65f - LayoutConfig.slotWidth / 2f,
                            block.centerY() - t.second * 65f - LayoutConfig.nodeHeight / 2f,
                        )
                    } else {
                        slot(
                            block, fam.partnerAId!!, RelativeKind.SPOUSE, "slot-b-${block.familyId}",
                            block.centerX + LayoutConfig.spouseGap,
                            block.topY,
                        )
                    }
                }
                fam.partnerAId == null && fam.partnerBId == null && fam.childrenIds.isNotEmpty() -> {
                    val childId = fam.childrenIds.first()
                    slot(
                        block, childId, RelativeKind.PARENT, "slot-p-${block.familyId}",
                        block.centerX - LayoutConfig.slotWidth / 2f,
                        block.topY,
                    )
                }
                else -> null
            }
        }

    /**
     * Касательная к кольцу в точке семейного блока (направление «вокруг центра»).
     * В кроне супруги стоят по касательной, поэтому слот для недостающего супруга
     * ставится вдоль этой же касательной, а не строго по горизонтали.
     */
    private fun tangentFromHub(block: FamilyBlock, anchorCenter: Pair<Float, Float>?): Pair<Float, Float> {
        val hub = block.centerX to block.centerY()
        val anchor = anchorCenter ?: return 1f to 0f
        val dx = anchor.first - hub.first
        val dy = anchor.second - hub.second
        val len = hypot(dx, dy)
        if (len < 1f) return 1f to 0f
        return -dy / len to dx / len
    }

    private fun nodeCenter(layout: TreeLayout, personId: String): Pair<Float, Float>? =
        layout.nodes.firstOrNull { it.personId == personId }?.let { (it.x + it.width / 2f) to (it.y + it.height / 2f) }

    private fun FamilyBlock.centerY(): Float = (topY + bottomY) / 2f

    private fun slot(
        block: ru.hdlabs.treex.domain.layout.FamilyBlock,
        anchor: String,
        kind: RelativeKind,
        id: String,
        x: Float,
        y: Float,
    ) = OpenLinkSlotState(
        slotId = id,
        familyId = block.familyId,
        anchorPersonId = anchor,
        kind = kind,
        x = x,
        y = y,
        width = LayoutConfig.slotWidth,
        height = LayoutConfig.nodeHeight,
    )
}
