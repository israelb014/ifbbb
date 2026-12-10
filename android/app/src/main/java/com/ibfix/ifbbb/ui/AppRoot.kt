package com.ibfix.ifbbb.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.ibfix.ifbbb.ui.builder.BuilderScreen
import com.ibfix.ifbbb.ui.theme.IfTheme
import com.ibfix.ifbbb.ui.theme.LocalIf
import com.ibfix.ifbbb.ui.theme.T
import kotlinx.coroutines.launch

/** App-wide UI state shared by screens. */
class UiState(dark: Boolean, onboarded: Boolean) {
    var dark by mutableStateOf(dark)
    var onboarded by mutableStateOf(onboarded)
}
val LocalUi = staticCompositionLocalOf<UiState> { error("no ui state") }

object Routes {
    const val HOME = "home"; const val GALLERY = "gallery"; const val HISTORY = "history"; const val SETTINGS = "settings"
    const val BUILDER = "builder?rule={rule}&template={template}"
    const val PAIR = "pair"; const val RESET = "reset"; const val PERMS = "perms"; const val ONBOARDING = "onboarding"
    fun builder(rule: String? = null, template: String? = null) = "builder?rule=${rule ?: ""}&template=${template ?: ""}"
}

private data class Tab(val route: String, val label: String, val icon: String)
private val tabs = listOf(
    Tab(Routes.HOME, "היישומונים שלי", "home"),
    Tab(Routes.GALLERY, "גלריה", "sparkle"),
    Tab(Routes.HISTORY, "היסטוריה", "history"),
    Tab(Routes.SETTINGS, "הגדרות", "settings"),
)

@Composable
fun AppRoot(initialDark: Boolean, initialOnboarded: Boolean) {
    val ui = remember { UiState(initialDark, initialOnboarded) }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl, LocalUi provides ui) {
        IfTheme(ui.dark) {
            val c = LocalIf.current
            val nav = rememberNavController()
            val entry by nav.currentBackStackEntryAsState()
            val route = entry?.destination?.route
            val showBar = tabs.any { it.route == route }
            Box(Modifier.fillMaxSize().glow(c.bg, c.accent)) {
                NavHost(
                    nav, startDestination = if (ui.onboarded) Routes.HOME else Routes.ONBOARDING,
                    modifier = Modifier.fillMaxSize(),
                    enterTransition = { fadeIn(tween(260)) + scaleIn(tween(320, easing = FastOutSlowInEasing), initialScale = 0.97f) },
                    exitTransition = { fadeOut(tween(180)) },
                    popEnterTransition = { fadeIn(tween(260)) + scaleIn(tween(320), initialScale = 1.02f) },
                    popExitTransition = { fadeOut(tween(180)) + scaleOut(tween(220), targetScale = 0.97f) },
                ) {
                    composable(Routes.HOME) { HomeScreen(nav) }
                    composable(Routes.GALLERY) { GalleryScreen(nav) }
                    composable(Routes.HISTORY) { HistoryScreen() }
                    composable(Routes.SETTINGS) { SettingsScreen(nav) }
                    composable(Routes.PAIR) { PairScreen(nav) }
                    composable(Routes.RESET) { ResetPairingScreen(nav) }
                    composable(Routes.PERMS) { PermissionsScreen(nav) }
                    composable(Routes.ONBOARDING) { OnboardingScreen(nav) }
                    composable(
                        Routes.BUILDER,
                        arguments = listOf(
                            navArgument("rule") { type = NavType.StringType; defaultValue = "" },
                            navArgument("template") { type = NavType.StringType; defaultValue = "" },
                        ),
                        enterTransition = { slideInVertically(tween(380, easing = FastOutSlowInEasing)) { it / 6 } + fadeIn(tween(300)) },
                        popExitTransition = { slideOutVertically(tween(300)) { it / 6 } + fadeOut(tween(250)) },
                    ) { be ->
                        BuilderScreen(
                            nav,
                            ruleId = be.arguments?.getString("rule").orEmpty().ifBlank { null },
                            templateId = be.arguments?.getString("template").orEmpty().ifBlank { null },
                        )
                    }
                }
                // status-bar scrim so scrolled content doesn't collide with system icons
                Box(
                    Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars)
                        .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(c.bg, c.bg.copy(alpha = 0.85f)))),
                )
                AnimatedVisibility(
                    showBar, Modifier.align(Alignment.BottomCenter),
                    enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(),
                ) { BottomBar(nav, route) }
            }
        }
    }
}

@Composable
private fun BottomBar(nav: NavHostController, route: String?) {
    val c = LocalIf.current
    Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 14.dp, vertical = 10.dp)) {
        Row(
            Modifier.fillMaxWidth()
                .shadow(24.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black.copy(alpha = 0.5f))
                .clip(CircleShape).background(c.surface).border(1.dp, c.stroke, CircleShape).padding(6.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { t ->
                val sel = t.route == route
                val w by animateFloatAsState(if (sel) 1f else 0f, spring(dampingRatio = 0.7f, stiffness = 400f), label = "tab")
                Row(
                    Modifier
                        .weight(1f + w * 0.9f)
                        .tap(scale = 0.9f) {
                            if (!sel) nav.navigate(t.route) {
                                popUpTo(Routes.HOME) { saveState = true }
                                launchSingleTop = true; restoreState = true
                            }
                        }
                        .clip(CircleShape)
                        .background(c.accent.copy(alpha = 0.16f * w))
                        .padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                ) {
                    IfIcon(t.icon, if (sel) c.accent else c.muted, size = 22.dp)
                    AnimatedVisibility(sel, enter = fadeIn() + expandHorizontally(), exit = fadeOut() + shrinkHorizontally()) {
                        Text(t.label, style = T.smallBold, color = c.accent, maxLines = 1, modifier = Modifier.padding(start = 6.dp))
                    }
                }
            }
        }
    }
}

/** Bottom padding for scroll content on tab screens (bar + nav insets). */
@Composable
fun barPadding(): PaddingValues {
    val nav = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    return PaddingValues(bottom = nav + 96.dp)
}
