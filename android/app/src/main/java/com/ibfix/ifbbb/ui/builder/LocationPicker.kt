package com.ibfix.ifbbb.ui.builder

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.PathParser
import com.ibfix.ifbbb.data.Catalog
import com.ibfix.ifbbb.ui.*
import com.ibfix.ifbbb.ui.theme.LocalIf
import com.ibfix.ifbbb.ui.theme.T
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import java.io.File
import java.util.Locale

private val Ramla = GeoPoint(31.92624, 34.8635)

/** Pin bitmap drawn from icons.json "pin" path (no stock map icons). */
private fun pinDrawable(ctx: Context, color: Int): BitmapDrawable {
    val d = ctx.resources.displayMetrics.density
    val px = (44 * d).toInt()
    val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    val cv = android.graphics.Canvas(bmp)
    val path = PathParser.createPathFromPathData(Catalog.icons["pin"] ?: "M12 2a7 7 0 0 1 7 7c0 5-7 13-7 13S5 14 5 9a7 7 0 0 1 7-7z")
    cv.scale(px / 24f, px / 24f)
    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4.6f; this.color = android.graphics.Color.WHITE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.4f; this.color = color; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    cv.drawPath(path, fill); cv.drawPath(path, stroke)
    return BitmapDrawable(ctx.resources, bmp)
}

@Composable
fun LocationPicker(initial: String, accent: Color, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val c = LocalIf.current
    val ctx = LocalContext.current
    val parts = initial.split(",", limit = 4)
    var point by remember {
        mutableStateOf(
            parts.getOrNull(0)?.toDoubleOrNull()?.let { la -> parts.getOrNull(1)?.toDoubleOrNull()?.let { lo -> GeoPoint(la, lo) } },
        )
    }
    var radius by remember { mutableFloatStateOf((parts.getOrNull(2)?.toFloatOrNull() ?: 150f).coerceIn(50f, 1000f)) }
    var label by remember { mutableStateOf(parts.getOrNull(3).orEmpty()) }

    val map = remember {
        Configuration.getInstance().apply {
            userAgentValue = ctx.packageName
            osmdroidBasePath = File(ctx.cacheDir, "osmdroid")
            osmdroidTileCache = File(ctx.cacheDir, "osmdroid/tiles")
        }
        MapView(ctx).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            controller.setZoom(if (point != null) 16.0 else 14.0)
            controller.setCenter(point ?: Ramla)
            isTilesScaledToDpi = true
        }
    }
    val circle = remember { Polygon(map).apply {
        fillPaint.color = accent.copy(alpha = 0.22f).toArgb(); outlinePaint.color = accent.toArgb(); outlinePaint.strokeWidth = 5f
        setOnClickListener { _, _, _ -> false }
    } }
    val marker = remember { Marker(map).apply {
        icon = pinDrawable(ctx, accent.toArgb()); setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM); setInfoWindow(null)
        setOnMarkerClickListener { _, _ -> true }
    } }
    DisposableEffect(Unit) {
        val events = MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean { point = p; return true }
            override fun longPressHelper(p: GeoPoint): Boolean { point = p; return true }
        })
        map.overlays.add(0, events); map.overlays.add(circle); map.overlays.add(marker)
        map.onResume()
        onDispose { map.onPause(); map.onDetach() }
    }

    FullDialog(onDismiss) {
        Header("בחר מיקום", onBack = onDismiss, subtitle = "הקש על המפה כדי להניח סיכה")
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(22.dp))) {
            AndroidView({ map }, Modifier.fillMaxSize(), update = { m ->
                val p = point
                if (p != null) {
                    circle.points = Polygon.pointsAsCircle(p, radius.toDouble())
                    marker.position = p
                    circle.isEnabled = true; marker.isEnabled = true
                } else { circle.isEnabled = false; marker.isEnabled = false }
                m.invalidate()
            })
            Text(
                "© OpenStreetMap", style = T.small, color = Color(0xFF333333),
                modifier = Modifier.align(Alignment.BottomStart).padding(6.dp).clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.8f)).padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("רדיוס", style = T.smallBold, color = c.text)
                Spacer(Modifier.weight(1f))
                Text("${radius.toInt()} מטר", style = T.smallBold, color = accent)
            }
            Slider(
                radius, { radius = (it / 10).toInt() * 10f }, valueRange = 50f..1000f,
                colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent, inactiveTrackColor = c.surface2),
            )
            IngredientTextField(label, { label = it }, ingredients = emptyList(), accent = accent, placeholder = "שם המקום (למשל בית)")
            Spacer(Modifier.height(12.dp))
            PillButton(
                if (point == null) "הקש על המפה לבחירה" else "שמור מיקום", big = true, icon = "check", color = accent,
                enabled = point != null, modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val p = point ?: return@PillButton
                    onDone(String.format(Locale.US, "%.6f,%.6f,%d,%s", p.latitude, p.longitude, radius.toInt(), label.trim().replace(",", " ")))
                },
            )
        }
    }
}
