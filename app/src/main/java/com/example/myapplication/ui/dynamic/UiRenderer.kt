package com.example.myapplication.ui.dynamic

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.myapplication.AppConfig

/**
 * Рисует экран, пришедший с сервера. Только готовые блоки: новый вид элемента добавляется в приложение
 * (и это единственное, что требует выпуска версии), а их порядок, тексты и ссылки — с сервера.
 */
@Composable
fun UiBlocks(blocks: List<UiNode>, onAction: (UiAction) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        blocks.forEach { UiBlock(it, onAction) }
    }
}

@Composable
fun UiBlock(node: UiNode, onAction: (UiAction) -> Unit, modifier: Modifier = Modifier) {
    when (node) {
        is UiNode.Paragraph -> {
            val style = when (node.style) {
                UiTextStyle.H1 -> MaterialTheme.typography.headlineSmall
                UiTextStyle.H2 -> MaterialTheme.typography.titleLarge
                UiTextStyle.Caption -> MaterialTheme.typography.bodySmall
                UiTextStyle.Muted -> MaterialTheme.typography.bodyMedium
                UiTextStyle.Body -> MaterialTheme.typography.bodyLarge
            }
            val weight = when (node.style) {
                UiTextStyle.H1, UiTextStyle.H2 -> FontWeight.Bold
                else -> null
            }
            val color = when (node.style) {
                UiTextStyle.Caption, UiTextStyle.Muted -> MaterialTheme.colorScheme.onSurfaceVariant
                else -> MaterialTheme.colorScheme.onSurface
            }
            Text(
                node.text,
                modifier = modifier.fillMaxWidth(),
                style = style,
                fontWeight = weight,
                color = color,
                textAlign = if (node.align == UiAlign.Center) TextAlign.Center else TextAlign.Start
            )
        }

        is UiNode.Picture -> AsyncImage(
            model = node.url,
            contentDescription = null,
            modifier = modifier.fillMaxWidth().height((node.height ?: 180).dp)
                .clip(RoundedCornerShape(12.dp)),
            contentScale = if (node.fit == UiImageFit.Fit) ContentScale.Fit else ContentScale.Crop
        )

        is UiNode.ActionButton -> {
            val onClick = { onAction(node.action) }
            when (node.style) {
                UiButtonStyle.Primary -> Button(onClick = onClick, modifier = modifier.fillMaxWidth()) { Text(node.text) }
                UiButtonStyle.Secondary -> OutlinedButton(onClick = onClick, modifier = modifier.fillMaxWidth()) { Text(node.text) }
                UiButtonStyle.Text -> TextButton(onClick = onClick, modifier = modifier.fillMaxWidth()) { Text(node.text) }
            }
        }

        is UiNode.Notice -> Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            shape = MaterialTheme.shapes.medium,
            modifier = modifier.fillMaxWidth().then(
                if (node.action != null) Modifier.clickable(
                    onClickLabel = AppConfig.text("ui.notice_open", "Открыть"),
                    role = Role.Button
                ) { onAction(node.action) } else Modifier
            )
        ) { Text(node.text, Modifier.padding(14.dp)) }

        is UiNode.Accordion -> {
            var open by remember(node) { mutableStateOf(node.open) }
            val state = if (open) AppConfig.text("ui.accordion_open", "Развёрнуто")
            else AppConfig.text("ui.accordion_closed", "Свёрнуто")
            Card(modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth()
                        .semantics { stateDescription = state }
                        .clickable(
                            onClickLabel = if (open) AppConfig.text("ui.accordion_collapse", "Свернуть")
                            else AppConfig.text("ui.accordion_expand", "Развернуть"),
                            role = Role.Button
                        ) { open = !open }
                        .padding(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            node.title, Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        // Стрелка — только картинка: состояние озвучивается через stateDescription
                        Text(if (open) "▾" else "▸", style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.clearAndSetSemantics {})
                    }
                    if (open) {
                        Spacer(Modifier.height(8.dp))
                        Text(node.text, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        is UiNode.Gallery -> Row(
            modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            node.items.forEach { item ->
                AsyncImage(
                    model = item.url,
                    contentDescription = null,
                    modifier = Modifier.width(220.dp).height((item.height ?: 140).dp)
                        .clip(RoundedCornerShape(12.dp)),
                    contentScale = ContentScale.Crop
                )
            }
        }

        is UiNode.Panel -> Card(modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                node.blocks.forEach { UiBlock(it, onAction) }
            }
        }

        is UiNode.Strip -> {
            // До 4 колонок в ряд; на крупном шрифте (130%+) колонки становятся строками — текст не ломается по буквам
            if (LocalDensity.current.fontScale >= 1.3f) Column(
                modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                node.blocks.forEach { child -> Box(Modifier.fillMaxWidth()) { UiBlock(child, onAction) } }
            } else Row(
                modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top
            ) {
                node.blocks.forEach { child -> Box(Modifier.weight(1f)) { UiBlock(child, onAction) } }
            }
        }

        is UiNode.Bullets -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            node.items.forEach { item ->
                Row { Text("•", Modifier.padding(end = 8.dp), color = MaterialTheme.colorScheme.primary); Text(item, Modifier.weight(1f)) }
            }
        }

        UiNode.Separator -> HorizontalDivider(modifier)

        is UiNode.Gap -> Spacer(modifier.height(node.height.dp))
    }
}
