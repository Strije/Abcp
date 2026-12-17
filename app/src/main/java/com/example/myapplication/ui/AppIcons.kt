package com.example.myapplication.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.example.myapplication.R

/**
 * Векторные иконки Font Awesome Solid — шрифт уже лежит в ресурсах (не эмодзи, красятся темой).
 * В fa_solid.ttf только 9 глифов: 5 бейджей поставщиков и 4 иконки ниже.
 * Добавляешь новую иконку — сначала добавь её глиф в шрифт (pyftsubset), иначе Android нарисует квадратики.
 */
val FaSolid = FontFamily(Font(R.font.fa_solid))

object FaIcons {
    const val Search = "\uf002"
    const val Camera = "\uf030"
    const val Car = "\uf1b9"
    const val Bell = "\uf0f3"
}

/**
 * Глиф-иконка. contentDescription = null — декоративная (скрыта от TalkBack),
 * иначе озвучивается как обычная иконка.
 */
@Composable
fun FaGlyph(
    glyph: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: TextUnit = 20.sp,
    color: Color = LocalContentColor.current
) {
    val semantics = if (contentDescription != null) {
        Modifier.semantics { this.contentDescription = contentDescription }
    } else {
        Modifier.clearAndSetSemantics {}
    }
    Text(glyph, fontFamily = FaSolid, fontSize = size, color = color, modifier = modifier.then(semantics))
}
