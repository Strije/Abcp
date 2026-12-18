package com.example.myapplication.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.example.myapplication.AppConfig
import com.example.myapplication.CityChoice

/**
 * Выбор города магазина. allowDismiss = false — обязательный первый выбор (диалог не закрывается
 * мимо кнопки «Выбрать»): показывается только при включённом флаге city_choice и двух+ городах.
 */
@Composable
fun CityPickerDialog(allowDismiss: Boolean = false, onDismiss: () -> Unit = {}) {
    val cities = CityChoice.cities
    if (cities.isEmpty()) return
    var picked by remember(cities) {
        mutableStateOf(CityChoice.selected?.takeIf { it in cities } ?: cities.first())
    }
    AlertDialog(
        onDismissRequest = { if (allowDismiss) onDismiss() },
        title = { Text(AppConfig.text("city.title", "Выберите город")) },
        text = {
            Column {
                Text(
                    AppConfig.text("city.hint", "От города зависят адреса магазинов, цены и оформление заказа."),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                cities.forEach { c ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                            selected = picked == c,
                            onClick = { picked = c },
                            role = Role.RadioButton
                        ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = picked == c, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text(c, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                CityChoice.choose(picked)
                onDismiss()
            }) { Text(AppConfig.text("city.confirm", "Выбрать")) }
        },
        dismissButton = if (allowDismiss) {
            { TextButton(onClick = onDismiss) { Text(AppConfig.text("common.cancel", "Отмена")) } }
        } else null
    )
}
