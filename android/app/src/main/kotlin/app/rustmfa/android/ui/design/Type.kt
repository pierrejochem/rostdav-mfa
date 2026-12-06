package app.rustmfa.android.ui.design

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.rustmfa.android.R

/** Space Grotesk, the face of the Rostdav web UI and wordmark. */
val TextFamily: FontFamily =
    FontFamily(
        Font(R.font.space_grotesk_regular, FontWeight.Normal),
        Font(R.font.space_grotesk_medium, FontWeight.Medium),
        Font(R.font.space_grotesk_semibold, FontWeight.SemiBold),
        Font(R.font.space_grotesk_bold, FontWeight.Bold),
    )

/** One-time codes and the number-match digits: tabular figures so the digits do not jump. */
val MonoFamily: FontFamily = FontFamily(Font(R.font.jetbrains_mono_medium, FontWeight.Medium))

val CodeStyle: TextStyle =
    TextStyle(fontFamily = MonoFamily, fontWeight = FontWeight.Medium, fontSize = Tokens.sizeHeadline, fontFeatureSettings = "tnum")

/** Small uppercase mono label above a section, as in the Rostdav web UI. */
val EyebrowStyle: TextStyle =
    TextStyle(fontFamily = MonoFamily, fontWeight = FontWeight.Medium, fontSize = Tokens.sizeCaption, letterSpacing = 2.sp)

/** Space Grotesk everywhere; the scale is 28, 20, 16, 14, 12 from the tokens. */
fun rostdavTypography(): Typography {
    val d = Typography()
    fun TextStyle.spaceGrotesk(weight: FontWeight = FontWeight.Normal) = copy(fontFamily = TextFamily, fontWeight = weight)
    return Typography(
        displayLarge = d.displayLarge.spaceGrotesk(),
        displayMedium = d.displayMedium.spaceGrotesk(),
        displaySmall = d.displaySmall.spaceGrotesk(),
        headlineLarge = d.headlineLarge.spaceGrotesk(FontWeight.SemiBold).copy(fontSize = Tokens.sizeHeadline),
        headlineMedium = d.headlineMedium.spaceGrotesk(FontWeight.SemiBold).copy(fontSize = Tokens.sizeHeadline),
        headlineSmall = d.headlineSmall.spaceGrotesk(FontWeight.SemiBold).copy(fontSize = Tokens.sizeTitle),
        titleLarge = d.titleLarge.spaceGrotesk(FontWeight.SemiBold).copy(fontSize = Tokens.sizeTitle),
        titleMedium = d.titleMedium.spaceGrotesk(FontWeight.SemiBold).copy(fontSize = Tokens.sizeTitle),
        titleSmall = d.titleSmall.spaceGrotesk(FontWeight.Medium).copy(fontSize = Tokens.sizeBody),
        bodyLarge = d.bodyLarge.spaceGrotesk().copy(fontSize = Tokens.sizeBody),
        bodyMedium = d.bodyMedium.spaceGrotesk().copy(fontSize = Tokens.sizeLabel),
        bodySmall = d.bodySmall.spaceGrotesk().copy(fontSize = Tokens.sizeCaption),
        labelLarge = d.labelLarge.spaceGrotesk(FontWeight.Medium).copy(fontSize = Tokens.sizeLabel),
        labelMedium = d.labelMedium.spaceGrotesk(FontWeight.Medium).copy(fontSize = Tokens.sizeCaption),
        labelSmall = d.labelSmall.spaceGrotesk(FontWeight.Medium).copy(fontSize = Tokens.sizeCaption),
    )
}
