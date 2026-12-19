package com.example.myapplication.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.AppConfig

/**
 * Единый степпер количества «− qty +» для корзины и листа «В корзину».
 * Кнопки 48×48dp с зазором 8dp и подписями для TalkBack; стоит справа от цены/подписи —
 * до него легко дотянуться большим пальцем. Пока идёт запрос (busy), вместо числа крутится
 * индикатор, а обе кнопки выключены — второе нажатие поверх первого не задвоит количество.
 */
@Composable
fun QuantityStepper(
    quantityText: String,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    modifier: Modifier = Modifier,
    decreaseEnabled: Boolean = true,
    increaseEnabled: Boolean = true,
    busy: Boolean = false,
    decreaseLabel: String = AppConfig.text("cart.qty_minus", "Уменьшить количество"),
    increaseLabel: String = AppConfig.text("cart.qty_plus", "Увеличить количество")
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        StepperButton(
            symbol = "−",
            label = decreaseLabel,
            enabled = decreaseEnabled && !busy,
            onClick = onDecrease
        )
        Box(
            modifier = Modifier.widthIn(min = 44.dp),
            contentAlignment = Alignment.Center
        ) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            } else {
                Text(
                    quantityText,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        StepperButton(
            symbol = "+",
            label = increaseLabel,
            enabled = increaseEnabled && !busy,
            onClick = onIncrease
        )
    }
}

@Composable
private fun StepperButton(symbol: String, label: String, enabled: Boolean, onClick: () -> Unit) {
    FilledTonalIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp).semantics { contentDescription = label }
    ) {
        // Символ только визуальный: TalkBack читает подпись кнопки, а не «минус»/«плюс»
        Text(
            symbol,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.clearAndSetSemantics {}
        )
    }
}
