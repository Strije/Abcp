package com.example.myapplication.abcp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.myapplication.AppConfig

/** Строка таблицы невозвратных товаров: «бренд номер» (с количеством) и описание. */
data class NoReturnLine(val title: String, val description: String = "")

/**
 * Явное подтверждение невозвратного товара: таблица «Товар / Возврат» и кнопка «Ок».
 * Используется при добавлении из выдачи и перед подтверждением заказа в оформлении.
 */
@Composable
fun NoReturnDialog(
    items: List<NoReturnLine>,
    note: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val status = AppConfig.text("common.no_return", "Возврат невозможен")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(AppConfig.text("no_return.title", "Возврат невозможен")) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        AppConfig.text("no_return.col_item", "Товар"),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        AppConfig.text("no_return.col_return", "Возврат"),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
                HorizontalDivider()
                items.forEach { line ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f)) {
                            Text(line.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            if (line.description.isNotBlank()) Text(
                                line.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(status, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                    }
                    HorizontalDivider()
                }
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(AppConfig.text("common.ok", "Ок")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(AppConfig.text("common.cancel", "Отмена")) }
        }
    )
}
