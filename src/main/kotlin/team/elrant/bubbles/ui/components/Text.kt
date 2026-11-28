package team.elrant.bubbles.ui.components

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import team.elrant.bubbles.ui.theme.LocalContentColor
import team.elrant.bubbles.ui.theme.LocalTextStyle

/**
 * Shows [text]. The colour is the first of [color], the [style]'s colour, and the surrounding content colour
 * (set by [surface] and the buttons); the style defaults to the surrounding one.
 *
 * @param text what to show.
 * @param modifier applied to the text.
 * @param color overrides the colour.
 * @param fontSize overrides the size of [style].
 * @param fontWeight overrides the weight of [style].
 * @param fontFamily overrides the font of [style].
 * @param textAlign overrides the alignment of [style].
 * @param overflow what to do with text that does not fit.
 * @param maxLines the most lines to show.
 * @param style the base style.
 */
@Composable
fun text(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    textAlign: TextAlign = TextAlign.Unspecified,
    overflow: TextOverflow = TextOverflow.Clip,
    maxLines: Int = Int.MAX_VALUE,
    style: TextStyle = LocalTextStyle.current,
) {
    val resolved = color.takeOrElse(style.color.takeOrElse(LocalContentColor.current))
    BasicText(
        text,
        modifier,
        style.merge(
            color = resolved,
            fontSize = fontSize,
            fontWeight = fontWeight,
            fontFamily = fontFamily,
            textAlign = textAlign,
        ),
        overflow = overflow,
        maxLines = maxLines,
    )
}

/** [this] unless it is unspecified, then [fallback]. */
private fun Color.takeOrElse(fallback: Color): Color = if (this == Color.Unspecified) fallback else this
