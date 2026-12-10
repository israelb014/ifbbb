package com.ibfix.ifbbb.ui.builder

import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import com.ibfix.ifbbb.data.FieldDef
import com.ibfix.ifbbb.ui.*
import com.ibfix.ifbbb.ui.theme.LocalIf
import com.ibfix.ifbbb.ui.theme.T
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private val FieldShape = RoundedCornerShape(16.dp)

@Composable
fun FieldLabel(f: FieldDef) {
    val c = LocalIf.current
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)) {
        MixedText(f.label, T.smallBold, c.text)
        if (f.optional) { Spacer(Modifier.width(6.dp)); Text("לא חובה", style = T.small, color = c.muted) }
    }
}

/** One catalog field, editing the whole params map (some types write two keys). */
@Composable
fun FieldEditor(f: FieldDef, params: Map<String, String>, onChange: (Map<String, String>) -> Unit, ingredients: List<Pair<String, String>>, accent: Color) {
    val value = params[f.key] ?: f.default
    fun set(v: String) = onChange(params + (f.key to v))
    Column(Modifier.fillMaxWidth()) {
        if (f.type != "switch") FieldLabel(f)
        when (f.type) {
            "text", "multiline", "url", "phone", "number" -> IngredientTextField(
                value, ::set, multiline = f.type == "multiline",
                keyboard = when (f.type) { "number" -> KeyboardType.Number; "url" -> KeyboardType.Uri; "phone" -> KeyboardType.Phone; else -> KeyboardType.Text },
                ltr = f.type in setOf("url", "phone", "number"),
                ingredients = if (f.ingredients) ingredients else emptyList(), accent = accent,
                placeholder = when (f.type) { "url" -> "https://"; "phone" -> "050-0000000"; else -> "" },
            )
            "time" -> TimeButton(value.ifBlank { "08:00" }, accent) { set(it) }
            "date" -> DateButton(value, accent) { set(it) }
            "select" -> SelectChips(f.options, value, accent) { set(it) }
            "switch" -> SwitchRow(f.label, value == "true", accent) { set(it.toString()) }
            "weekdays" -> WeekdayChips(value, accent) { set(it) }
            "app" -> AppField(value, params[f.key + "_label"].orEmpty(), accent) { pkg, label -> onChange(params + (f.key to pkg) + (f.key + "_label" to label)) }
            "ssid" -> SsidField(value, accent) { set(it) }
            "bt_device" -> BtField(value, accent) { name, addr -> onChange(params + (f.key to name) + (f.key + "_addr" to addr)) }
            "location" -> LocationField(value, accent) { set(it) }
            else -> IngredientTextField(value, ::set, ingredients = emptyList(), accent = accent)
        }
    }
}

@Composable
fun IfTextBox(content: @Composable BoxScope.() -> Unit) {
    val c = LocalIf.current
    Box(Modifier.fillMaxWidth().clip(FieldShape).background(c.surface2).border(1.dp, c.stroke, FieldShape).padding(horizontal = 16.dp, vertical = 14.dp), content = content)
}

@Composable
fun IngredientTextField(
    value: String, onValue: (String) -> Unit, multiline: Boolean = false, keyboard: KeyboardType = KeyboardType.Text,
    ltr: Boolean = false, ingredients: List<Pair<String, String>>, accent: Color, placeholder: String = "",
) {
    val c = LocalIf.current
    var tfv by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    LaunchedEffect(value) { if (value != tfv.text) tfv = TextFieldValue(value, TextRange(value.length)) }
    IfTextBox {
        if (tfv.text.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, style = T.body, color = c.muted.copy(alpha = 0.6f))
        BasicTextField(
            tfv, { tfv = it; onValue(it.text) },
            textStyle = T.body.copy(color = c.text, textDirection = if (ltr) TextDirection.Ltr else TextDirection.ContentOrRtl),
            cursorBrush = SolidColor(accent), singleLine = !multiline, minLines = if (multiline) 3 else 1,
            keyboardOptions = KeyboardOptions(keyboardType = keyboard),
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (ingredients.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("+ רכיב", style = T.label, color = c.muted, modifier = Modifier.align(Alignment.CenterVertically).padding(end = 2.dp))
            ingredients.forEach { (k, label) ->
                Row(
                    Modifier.tap {
                        val ins = "{{$k}}"
                        val s = tfv.selection
                        val t = tfv.text.replaceRange(s.min, s.max, ins)
                        tfv = TextFieldValue(t, TextRange(s.min + ins.length)); onValue(t)
                    }.clip(CircleShape).background(accent.copy(alpha = 0.16f)).padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IfIcon("plus", accent, size = 13.dp, stroke = 2.6f)
                    Spacer(Modifier.width(4.dp))
                    Text(label, style = T.smallBold, color = accent)
                }
            }
        }
    }
}


@Composable
fun PickerButton(text: String, sub: String?, icon: String, accent: Color, onClick: () -> Unit, leading: (@Composable () -> Unit)? = null) {
    val c = LocalIf.current
    Row(
        Modifier.fillMaxWidth().tap(scale = 0.98f, onClick = onClick).clip(FieldShape).background(c.surface2).border(1.dp, c.stroke, FieldShape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) leading() else Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            IfIcon(icon, accent, size = 20.dp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            MixedText(text, T.bodyBold, c.text)
            if (!sub.isNullOrBlank()) Text(sub, style = T.small, color = c.muted)
        }
        IfIcon("chevron", c.muted, size = 18.dp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeButton(value: String, accent: Color, onPick: (String) -> Unit) {
    val c = LocalIf.current
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.tap { open = true }.clip(FieldShape).background(c.surface2).border(1.dp, c.stroke, FieldShape).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IfIcon("clock", accent, size = 22.dp)
        Spacer(Modifier.width(10.dp))
        Text(value, style = T.h2.copy(textDirection = TextDirection.Ltr), color = c.text)
    }
    if (open) {
        val (h, m) = value.split(":").let { (it.getOrNull(0)?.toIntOrNull() ?: 8) to (it.getOrNull(1)?.toIntOrNull() ?: 0) }
        val st = rememberTimePickerState(h, m, is24Hour = true)
        AlertDialog(
            onDismissRequest = { open = false }, containerColor = c.surface,
            confirmButton = { TextButton({ onPick("%02d:%02d".format(st.hour, st.minute)); open = false }) { Text("אישור", style = T.bodyBold, color = accent) } },
            dismissButton = { TextButton({ open = false }) { Text("ביטול", style = T.bodyBold, color = c.muted) } },
            text = {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    TimePicker(st, colors = TimePickerDefaults.colors(
                        clockDialColor = c.surface2, selectorColor = accent, timeSelectorSelectedContainerColor = accent.copy(alpha = 0.25f),
                        timeSelectorUnselectedContainerColor = c.surface2, timeSelectorSelectedContentColor = c.text, timeSelectorUnselectedContentColor = c.muted,
                        clockDialSelectedContentColor = Color.White, clockDialUnselectedContentColor = c.text,
                    ))
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateButton(value: String, accent: Color, onPick: (String) -> Unit) {
    val c = LocalIf.current
    var open by remember { mutableStateOf(false) }
    val fmt = remember { SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") } }
    val shown = runCatching { SimpleDateFormat("d.M.yyyy", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(fmt.parse(value)!!) }.getOrNull()
    PickerButton(shown ?: "בחר תאריך", null, "calendar", accent, onClick = { open = true })
    if (open) {
        val st = rememberDatePickerState(initialSelectedDateMillis = runCatching { fmt.parse(value)?.time }.getOrNull() ?: System.currentTimeMillis())
        DatePickerDialog(
            onDismissRequest = { open = false }, colors = DatePickerDefaults.colors(containerColor = c.surface),
            confirmButton = { TextButton({ st.selectedDateMillis?.let { onPick(fmt.format(Date(it))) }; open = false }) { Text("אישור", style = T.bodyBold, color = accent) } },
            dismissButton = { TextButton({ open = false }) { Text("ביטול", style = T.bodyBold, color = c.muted) } },
        ) { DatePicker(st, colors = DatePickerDefaults.colors(containerColor = c.surface, selectedDayContainerColor = accent, todayDateBorderColor = accent, todayContentColor = accent)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SelectChips(options: List<Pair<String, String>>, value: String, accent: Color, onPick: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (k, l) -> Chip(l, k == value, { onPick(k) }, color = accent) }
    }
}

@Composable
fun SwitchRow(label: String, checked: Boolean, accent: Color, sub: String? = null, onChange: (Boolean) -> Unit) {
    val c = LocalIf.current
    Row(
        Modifier.fillMaxWidth().clip(FieldShape).background(c.surface2).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            MixedText(label, T.bodyBold, c.text)
            if (sub != null) MixedText(sub, T.small, c.muted)
        }
        IfSwitch(checked, onChange, color = accent)
    }
}

@Composable
fun WeekdayChips(value: String, accent: Color, onPick: (String) -> Unit) {
    val c = LocalIf.current
    val sel = value.split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        for (d in 1..7) {
            val on = d in sel
            val bg by androidx.compose.animation.animateColorAsState(if (on) accent else c.surface2, label = "d")
            Box(
                Modifier.tap(scale = 0.85f) {
                    val n = if (on) sel - d else sel + d
                    onPick(n.sorted().joinToString(","))
                }.size(42.dp).clip(CircleShape).background(bg),
                contentAlignment = Alignment.Center,
            ) { Text(DayLetters[d - 1], style = T.bodyBold, color = if (on) contentOn(accent) else c.text) }
        }
    }
}

/** Full-screen dialog shell that keeps RTL + theme. */
@Composable
fun FullDialog(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalIf.current
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Column(Modifier.fillMaxSize().glow(c.bg, c.accent).systemBarsPadding().imePadding(), content = content)
        }
    }
}

@Composable
fun AppField(pkg: String, label: String, accent: Color, onPick: (String, String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val icon = remember(pkg) { if (pkg.isBlank()) null else runCatching { ctx.packageManager.getApplicationIcon(pkg) }.getOrNull() }
    PickerButton(
        if (pkg.isBlank()) "בחר אפליקציה" else label.ifBlank { pkg }, if (pkg.isBlank()) null else pkg, "grid", accent,
        onClick = { open = true }, leading = icon?.let { { AppIcon(it, 38) } },
    )
    if (open) AppPickerDialog(onDismiss = { open = false }) { p, l -> onPick(p, l); open = false }
}

@Composable
fun AppIcon(d: Drawable, sizeDp: Int) {
    val bmp = remember(d) { runCatching { d.toBitmap(96, 96).asImageBitmap() }.getOrNull() }
    if (bmp != null) Image(bmp, null, Modifier.size(sizeDp.dp).clip(RoundedCornerShape(12.dp)))
    else Box(Modifier.size(sizeDp.dp))
}

@Composable
fun AppPickerDialog(onDismiss: () -> Unit, onPick: (String, String) -> Unit) {
    val c = LocalIf.current
    val ctx = LocalContext.current
    var apps by remember { mutableStateOf<List<EngineBridge.AppEntry>?>(null) }
    var q by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { apps = EngineBridge.installedApps(ctx) }
    FullDialog(onDismiss) {
        Header("בחר אפליקציה", onBack = onDismiss)
        Box(Modifier.padding(horizontal = 16.dp)) {
            IfTextBox {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IfIcon("search", c.muted, size = 20.dp)
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.weight(1f)) {
                        if (q.isEmpty()) Text("חיפוש", style = T.body, color = c.muted)
                        BasicTextField(q, { q = it }, singleLine = true, textStyle = T.body.copy(color = c.text), cursorBrush = SolidColor(c.accent), modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        val list = apps
        if (list == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = c.accent) }
        else {
            val f = list.filter { q.isBlank() || it.label.contains(q, true) || it.pkg.contains(q, true) }
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(f, key = { it.pkg }) { a ->
                    Row(
                        Modifier.fillMaxWidth().tap(scale = 0.98f) { onPick(a.pkg, a.label) }.clip(RoundedCornerShape(16.dp)).background(c.surface).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        a.icon?.let { AppIcon(it, 40) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(a.label, style = T.bodyBold, color = c.text)
                            Text(a.pkg, style = T.small.copy(textDirection = TextDirection.Ltr), color = c.muted, maxLines = 1)
                        }
                    }
                }
                if (f.isEmpty()) item { Text("לא נמצאו אפליקציות", style = T.body, color = c.muted, modifier = Modifier.padding(24.dp)) }
            }
        }
    }
}

@Composable
fun SsidField(value: String, accent: Color, onValue: (String) -> Unit) {
    val ctx = LocalContext.current
    var current by remember { mutableStateOf<String?>(null) }
    OnResume { current = EngineBridge.currentSsid(ctx) }
    IngredientTextField(value, onValue, ltr = true, ingredients = emptyList(), accent = accent, placeholder = "שם הרשת")
    current?.let { s ->
        if (s != value) {
            Spacer(Modifier.height(8.dp))
            PillButton("רשת נוכחית: $s", onClick = { onValue(s) }, icon = "wifi", color = accent, filled = false)
        }
    }
}

@Composable
fun BtField(name: String, accent: Color, onPick: (String, String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    PickerButton(if (name.isBlank()) "כל מכשיר — או בחר מכשיר מוצמד" else name, null, "bluetooth", accent, onClick = { open = true })
    if (open) {
        val c = LocalIf.current
        val ctx = LocalContext.current
        var devices by remember { mutableStateOf(EngineBridge.pairedDevices(ctx)) }
        var hasPerm by remember { mutableStateOf(EngineBridge.hasBtPermission(ctx)) }
        var manual by remember { mutableStateOf(name) }
        OnResume { hasPerm = EngineBridge.hasBtPermission(ctx); devices = EngineBridge.pairedDevices(ctx) }
        FullDialog({ open = false }) {
            Header("מכשיר מוצמד", onBack = { open = false })
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!hasPerm) item {
                    IfCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            MixedText("כדי לראות את המכשירים המוצמדים צריך הרשאת Bluetooth", T.body, c.text)
                            Spacer(Modifier.height(10.dp))
                            PillButton("אשר", onClick = { ctx.findActivity()?.let { EngineBridge.request(it, "bluetooth_connect") } }, icon = "shield")
                        }
                    }
                }
                item {
                    PickerButton("כל מכשיר", "יפעל עם כל מכשיר שמתחבר", "bluetooth", accent, onClick = { onPick("", ""); open = false })
                }
                items(devices, key = { it.second }) { (n, addr) ->
                    PickerButton(n, addr, "bluetooth", accent, onClick = { onPick(n, addr); open = false })
                }
                if (hasPerm && devices.isEmpty()) item { MixedText("לא נמצאו מכשירים מוצמדים. הצמד את המכשיר בהגדרות Bluetooth", T.body, c.muted) }
                item {
                    Spacer(Modifier.height(8.dp))
                    SectionLabel("או הקלד שם מכשיר")
                    IngredientTextField(manual, { manual = it }, ingredients = emptyList(), accent = accent)
                    Spacer(Modifier.height(8.dp))
                    PillButton("שמור", onClick = { onPick(manual.trim(), ""); open = false }, enabled = manual.isNotBlank())
                }
            }
        }
    }
}

@Composable
fun LocationField(value: String, accent: Color, onValue: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val parts = value.split(",", limit = 4)
    val lat = parts.getOrNull(0)?.toDoubleOrNull(); val lon = parts.getOrNull(1)?.toDoubleOrNull()
    val label = parts.getOrNull(3).orEmpty()
    val radius = parts.getOrNull(2)?.toIntOrNull()
    PickerButton(
        if (lat == null) "בחר מיקום במפה" else label.ifBlank { "מיקום שנבחר" },
        if (lat == null) null else "\u2066" + "%.5f, %.5f".format(Locale.US, lat, lon) + "\u2069" + (if (radius != null && radius > 0) " · רדיוס $radius מ׳" else ""),
        "pin", accent, onClick = { open = true },
    )
    if (open) LocationPicker(value, accent, onDismiss = { open = false }) { onValue(it); open = false }
}
