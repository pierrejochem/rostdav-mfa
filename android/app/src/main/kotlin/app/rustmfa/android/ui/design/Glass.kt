package app.rustmfa.android.ui.design

import android.content.ContentResolver
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.rustmfa.android.ui.RustMfaTheme

enum class GlassStyle { Translucent, Solid }

/** Translucent only from API 30 and only while animations are on; otherwise a solid surface. */
fun glassStyle(sdk: Int, animationsReduced: Boolean): GlassStyle =
    if (sdk >= 30 && !animationsReduced) GlassStyle.Translucent else GlassStyle.Solid

private fun readAnimationsReduced(resolver: ContentResolver): Boolean =
    runCatching { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f) == 0f

/**
 * Whether the system animation scale is zero. The value is read again whenever the setting changes,
 * so a running app follows the setting without being recreated.
 */
@Composable
internal fun rememberAnimationsReduced(): Boolean {
    val resolver = LocalContext.current.contentResolver
    var reduced by remember { mutableStateOf(readAnimationsReduced(resolver)) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = readAnimationsReduced(resolver)
            }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        reduced = readAnimationsReduced(resolver)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return reduced
}

@Composable
internal fun rememberGlassStyle(): GlassStyle = glassStyle(Build.VERSION.SDK_INT, animationsReduced = rememberAnimationsReduced())

@Composable
internal fun animationsReduced(): Boolean = rememberAnimationsReduced()

@Composable
private fun glassColors(style: GlassStyle): Pair<Color, BorderStroke?> {
    val surface = MaterialTheme.colorScheme.surface
    return if (style == GlassStyle.Translucent) {
        val edge = if (isSystemInDarkTheme()) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.7f)
        surface.copy(alpha = 0.7f) to BorderStroke(1.dp, edge)
    } else {
        surface to null
    }
}

/** A sheet-shaped surface (radius 28). Translucent on API 30+, solid otherwise. */
@Composable
fun GlassSheet(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val (color, border) = glassColors(rememberGlassStyle())
    Surface(modifier, shape = androidx.compose.foundation.shape.RoundedCornerShape(Tokens.radiusSheet), color = color, border = border) {
        Column(Modifier.padding(20.dp), content = content)
    }
}

/** The bottom bar container: same glass rules, square bottom edge. */
@Composable
fun GlassBar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val (color, border) = glassColors(rememberGlassStyle())
    Surface(modifier, color = color, border = border) {
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

@LightDarkPreview
@Composable
private fun GlassPreview() = RustMfaTheme { GlassSheet { androidx.compose.material3.Text("Glass sheet") } }
