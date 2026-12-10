package com.ibfix.ifbbb.ui.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.*
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.*
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.ibfix.ifbbb.IfbbbApp
import com.ibfix.ifbbb.MainActivity
import com.ibfix.ifbbb.data.Catalog
import com.ibfix.ifbbb.data.Rule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private val RuleIdKey = ActionParameters.Key<String>("ruleId")
private val Palette = listOf(0xFF6C8CFF, 0xFFFF5A6A, 0xFF2FBF71, 0xFFFFB547)

class ButtonWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val rules = runCatching {
            IfbbbApp.instance.repo.all().filter { it.enabled && it.trigger.type == "button" }.take(4)
        }.getOrDefault(emptyList())
        provideContent { Content(rules) }
    }

    @Composable
    private fun Content(rules: List<Rule>) {
        val bg = ColorProvider(Color(0xFF0B0D12))
        Column(
            GlanceModifier.fillMaxSize().background(bg).cornerRadius(22.dp).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (rules.isEmpty()) {
                Text(
                    "אין כפתורים — צור יישומון עם טריגר כפתור",
                    GlanceModifier.fillMaxWidth().clickable(actionStartActivity<MainActivity>()).padding(8.dp),
                    style = TextStyle(color = ColorProvider(Color(0xFF9AA3B5)), fontSize = 14.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
                )
            } else {
                rules.forEachIndexed { i, r ->
                    if (i > 0) Spacer(GlanceModifier.height(8.dp))
                    Box(
                        GlanceModifier.fillMaxWidth().defaultWeight().cornerRadius(100.dp)
                            .background(ColorProvider(Color(Palette[i % Palette.size])))
                            .clickable(actionRunCallback<FireButtonAction>(actionParametersOf(RuleIdKey to r.id))),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            r.name.ifBlank { "כפתור" }, GlanceModifier.padding(horizontal = 14.dp),
                            maxLines = 1,
                            style = TextStyle(color = ColorProvider(Color.White), fontSize = 16.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
                        )
                    }
                }
            }
        }
    }

    companion object {
        @Volatile private var watching = false
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /** Refresh widgets whenever rules change (registered once from MainActivity). */
        fun watch(ctx: Context) {
            if (watching) return
            watching = true
            val app = ctx.applicationContext
            IfbbbApp.instance.repo.onRulesChanged { refresh(app) }
            scope.launch { refresh(app) }
        }

        suspend fun refresh(ctx: Context) { runCatching { ButtonWidget().updateAll(ctx) } }
    }
}

class FireButtonAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[RuleIdKey] ?: return
        runCatching { IfbbbApp.instance.services.fireButton(id, "widget") }
    }
}

class ButtonWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ButtonWidget()
}
