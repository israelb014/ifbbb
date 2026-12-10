package com.ibfix.ifbbb.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ibfix.ifbbb.data.Catalog

/** Icons come only from shared/icons.json (24x24 stroke paths). */
object IfIcons {
    private val cache = HashMap<String, ImageVector>()
    fun vector(name: String, stroke: Float = 2f): ImageVector = synchronized(cache) {
        cache.getOrPut("$name@$stroke") {
            val d = runCatching { Catalog.icons[name] }.getOrNull() ?: Catalog.icons["sparkle"] ?: "M12 12h.01"
            ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f, autoMirror = false)
                .addPath(
                    pathData = PathParser().parsePathString(d).toNodes(),
                    stroke = SolidColor(Color.Black), strokeLineWidth = stroke,
                    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
                ).build()
        }
    }
}

@Composable
fun IfIcon(name: String, tint: Color, modifier: Modifier = Modifier, size: Dp = 24.dp, stroke: Float = 2f) {
    val v = remember(name, stroke) { IfIcons.vector(name, stroke) }
    Icon(v, contentDescription = null, tint = tint, modifier = modifier.size(size))
}
