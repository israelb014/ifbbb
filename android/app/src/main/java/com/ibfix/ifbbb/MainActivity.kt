package com.ibfix.ifbbb

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.ibfix.ifbbb.ui.AppRoot
import com.ibfix.ifbbb.ui.widget.ButtonWidget
import kotlinx.coroutines.runBlocking

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.ibfix.ifbbb.engine.PermissionRequester.register(this)
        val repo = IfbbbApp.instance.repo
        val (theme, onboarded) = runBlocking { repo.kv("theme") to repo.kv("onboarded") }
        val dark = theme != "light"
        applyBars(dark)
        ButtonWidget.watch(applicationContext)
        setContent { AppRoot(initialDark = dark, initialOnboarded = onboarded == "1") }
    }

    fun applyBars(dark: Boolean) {
        val style = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }
}
