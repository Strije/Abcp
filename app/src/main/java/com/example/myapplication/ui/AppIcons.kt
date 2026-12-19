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
 * Векторные иконки Font Awesome 6 Free Solid — полный шрифт лежит в ресурсах (не эмодзи, красятся темой).
 * Коды глифов берём из https://fontawesome.com/icons (Unicode-код, например f002 у magnifying-glass).
 */
val FaSolid = FontFamily(Font(R.font.fa_solid))

object FaIcons {
    const val Search = "\uf002"
    const val Camera = "\uf030"
    const val Car = "\uf1b9"
    const val Comment = "\uf075"
    const val Copy = "\uf0c5"
    const val Bell = "\uf0f3"
    const val Shield = "\uf132"
    const val Trophy = "\uf091"
    const val Lightbulb = "\uf0eb"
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
