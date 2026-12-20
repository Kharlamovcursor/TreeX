package ru.hdlabs.treex.ui.tree

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.hdlabs.treex.ui.theme.HdOrange
import ru.hdlabs.treex.ui.theme.HdPanelElevated
import ru.hdlabs.treex.ui.theme.HdTextSecondary

/**
 * F6 (план 1.0.61): открытое место связи (нет супруга/родителя) визуально
 * отличается от обычной карточки — пунктирный оранжевый контур и подпись
 * «место открыто» (конвенция Gramps/FamilySearch: отсутствующий родственник —
 * явный плейсхолдер, а не пустое место). Тап по слоту открывает «Добавить…».
 */
@Composable
fun OpenLinkSlot(
    slot: OpenLinkSlotState,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(HdPanelElevated.copy(alpha = 0.6f), shape)
            .drawWithContent {
                drawContent()
                // Пунктирная рамка поверх контента: Stroke с pathEffect — тот же
                // приём, что у пунктирных рёбер древа в TreeCanvas.
                val strokeWidth = 1.5.dp.toPx()
                val half = strokeWidth / 2f
                drawRoundRect(
                    brush = SolidColor(HdOrange.copy(alpha = 0.85f)),
                    topLeft = Offset(half, half),
                    size = Size(size.width - strokeWidth, size.height - strokeWidth),
                    cornerRadius = CornerRadius(12.dp.toPx()),
                    style = Stroke(
                        width = strokeWidth,
                        cap = StrokeCap.Round,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 7f)),
                    ),
                )
            }
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("+", color = HdOrange, fontSize = 18.sp)
        Text(
            "место открыто",
            color = HdTextSecondary,
            fontSize = 8.sp,
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
    }
}