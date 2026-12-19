package ru.hdlabs.treex.ui.tree

import ru.hdlabs.treex.domain.layout.Bounds

object Gestures {
    const val MIN_SCALE = 0.4f
    const val MAX_SCALE = 2.5f

    fun clampTransform(
        transform: CanvasTransform,
        contentBounds: Bounds,
        viewWidth: Float,
        viewHeight: Float,
        margin: Float = 48f,
        layoutUnitToPx: Float = 1f,
    ): CanvasTransform {
        val scale = transform.scale.coerceIn(MIN_SCALE, MAX_SCALE)
        val contentW = (contentBounds.maxX - contentBounds.minX) * layoutUnitToPx * scale
        val contentH = (contentBounds.maxY - contentBounds.minY) * layoutUnitToPx * scale
        // Unified pan range: content may move freely within the margin on both sides,
        // including when it fits inside the viewport (previously the offset was pinned
        // to a single centered value, so dragging a small tree did nothing).
        val shiftX = contentBounds.minX * layoutUnitToPx * scale
        val shiftY = contentBounds.minY * layoutUnitToPx * scale
        val minOffsetX = viewWidth - contentW - margin - shiftX
        val maxOffsetX = margin - shiftX
        val minOffsetY = viewHeight - contentH - margin - shiftY
        val maxOffsetY = margin - shiftY
        return transform.copy(
            scale = scale,
            offsetX = transform.offsetX.coerceIn(minOf(minOffsetX, maxOffsetX), maxOf(minOffsetX, maxOffsetX)),
            offsetY = transform.offsetY.coerceIn(minOf(minOffsetY, maxOffsetY), maxOf(minOffsetY, maxOffsetY)),
        )
    }

    fun fitToScreen(
        contentBounds: Bounds,
        viewWidth: Float,
        viewHeight: Float,
        paddingPx: Float = 48f,
        layoutUnitToPx: Float = 1f,
    ): CanvasTransform {
        if (viewWidth <= 1f || viewHeight <= 1f) return CanvasTransform()
        val innerW = (viewWidth - paddingPx * 2f).coerceAtLeast(1f)
        val innerH = (viewHeight - paddingPx * 2f).coerceAtLeast(1f)
        val w = (contentBounds.maxX - contentBounds.minX) * layoutUnitToPx
        val h = (contentBounds.maxY - contentBounds.minY) * layoutUnitToPx
        if (w <= 1f || h <= 1f) return CanvasTransform()
        val centerX = (contentBounds.minX + contentBounds.maxX) / 2f * layoutUnitToPx
        val centerY = (contentBounds.minY + contentBounds.maxY) / 2f * layoutUnitToPx
        val scale = minOf(innerW / w, innerH / h, MAX_SCALE).coerceAtLeast(MIN_SCALE)
        val offsetX = viewWidth / 2f - centerX * scale
        val offsetY = viewHeight / 2f - centerY * scale
        return clampTransform(
            CanvasTransform(scale, offsetX, offsetY),
            contentBounds,
            viewWidth,
            viewHeight,
            margin = paddingPx,
            layoutUnitToPx = layoutUnitToPx,
        )
    }
}
