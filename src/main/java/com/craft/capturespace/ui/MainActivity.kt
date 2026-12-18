package com.craft.capturespace.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.craft.capturespace.App

sealed class Screen {
    data object Home : Screen()
    data class Detail(val id: Long) : Screen()
    data class Collection(val id: Long) : Screen()
    data class Search(val query: String = "") : Screen()
    data object Settings : Screen()
    data object Trash : Screen()
    data object Onboarding : Screen()
    data object Models : Screen()
    data object Messages : Screen()
}

class Nav(start: Screen) {
    val stack = mutableStateListOf(start)
    val top: Screen get() = stack.last()
    var homeTab by mutableIntStateOf(0)
    fun push(s: Screen) { stack.add(s) }
    fun pop(): Boolean = if (stack.size > 1) { stack.removeAt(stack.lastIndex); true } else false
    fun reset(s: Screen) { stack.clear(); stack.add(s) }

    /** Writes the back stack and the selected home tab so a rotation restores the same page. */
    fun save(outState: Bundle) {
        outState.putStringArrayList(KEY_NAV_STACK, ArrayList(stack.map { it.encode() }))
        outState.putInt(KEY_NAV_TAB, homeTab)
    }

    companion object {
        fun restore(savedInstanceState: Bundle?, fallback: Screen): Nav {
            val restored = savedInstanceState?.getStringArrayList(KEY_NAV_STACK)
                ?.mapNotNull { decodeScreen(it) }
                .orEmpty()
            val nav = Nav(restored.firstOrNull() ?: fallback)
            restored.drop(1).forEach { nav.stack.add(it) }
            nav.homeTab = savedInstanceState?.getInt(KEY_NAV_TAB, 0) ?: 0
            return nav
        }
    }
}

private const val KEY_NAV_STACK = "capturespace.nav.stack"
private const val KEY_NAV_TAB = "capturespace.nav.homeTab"

private fun Screen.encode(): String = when (this) {
    Screen.Home -> "home"
    is Screen.Detail -> "detail:$id"
    is Screen.Collection -> "collection:$id"
    is Screen.Search -> "search:$query"
    Screen.Settings -> "settings"
    Screen.Trash -> "trash"
    Screen.Onboarding -> "onboarding"
    Screen.Models -> "models"
    Screen.Messages -> "messages"
}

private fun decodeScreen(value: String): Screen? {
    val sep = value.indexOf(':')
    val name = if (sep < 0) value else value.substring(0, sep)
    val arg = if (sep < 0) "" else value.substring(sep + 1)
    return when (name) {
        "home" -> Screen.Home
        "detail" -> arg.toLongOrNull()?.let { Screen.Detail(it) }
        "collection" -> arg.toLongOrNull()?.let { Screen.Collection(it) }
        "search" -> Screen.Search(arg)
        "settings" -> Screen.Settings
        "trash" -> Screen.Trash
        "onboarding" -> Screen.Onboarding
        "models" -> Screen.Models
        "messages" -> Screen.Messages
        else -> null
    }
}

class MainActivity : ComponentActivity() {
    private lateinit var nav: Nav

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val s = App.instance.settings
        ThemeStore.init(applicationContext)
        // After a rotation (or process recreation with saved state) the stack comes back from the
        // Bundle; only a fresh launch handles the intent that started the activity.
        nav = Nav.restore(savedInstanceState, if (s.onboarded) Screen.Home else Screen.Onboarding)
        if (savedInstanceState == null) handle(intent)
        setContent {
            val theme by ThemeStore.theme.collectAsState()
            SpaceTheme(theme) {
                // The chosen theme (not only the system's) decides the status/navigation bar icons,
                // so dark icons never sit on the OLED black page and vice versa.
                val dark = isDarkAppTheme(theme, isSystemInDarkTheme())
                SideEffect {
                    val controller = androidx.core.view.WindowCompat.getInsetsController(
                        this@MainActivity.window, this@MainActivity.window.decorView
                    )
                    controller.isAppearanceLightStatusBars = !dark
                    controller.isAppearanceLightNavigationBars = !dark
                }
                val t = LocalTones.current
                BackHandler(enabled = nav.stack.size > 1) { nav.pop() }
                Box(Modifier.fillMaxSize().background(t.bg)) {
                    AnimatedContent(
                        targetState = nav.top,
                        transitionSpec = {
                            // Original: nav_default_*_anim = alpha 0↔1 over config_navAnimTime (150 ms).
                            fadeIn(tween(Motion.NAV_MS)) togetherWith fadeOut(tween(Motion.NAV_MS))
                        },
                        label = "nav"
                    ) { screen ->
                        when (screen) {
                            Screen.Home -> HomeScreen(nav)
                            is Screen.Detail -> Centered { DetailScreen(nav, screen.id) }
                            is Screen.Collection -> CollectionScreen(nav, screen.id)
                            is Screen.Search -> Centered(960) { SearchScreen(nav, screen.query) }
                            Screen.Settings -> Centered { SettingsScreen(nav) }
                            Screen.Trash -> Centered { TrashScreen(nav) }
                            Screen.Models -> Centered { ModelsScreen(nav) }
                            Screen.Messages -> Centered { com.craft.capturespace.messages.ui.MessagesScreen(nav) }
                            Screen.Onboarding -> Centered { OnboardingScreen {
                                s.onboarded = true
                                if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                nav.reset(Screen.Home)
                            } }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        nav.save(outState)
    }

    override fun onResume() { super.onResume(); App.visible = true }
    override fun onPause() { super.onPause(); App.visible = false }

    private fun handle(i: Intent?) {
        if (i == null || !App.instance.settings.onboarded) return
        val card = i.getLongExtra("card", -1)
        if (card > 0) { nav.reset(Screen.Home); nav.push(Screen.Detail(card)) }
        when (i.getStringExtra("open")) {
            "search" -> { nav.reset(Screen.Home); nav.push(Screen.Search()) }
            "tasks" -> { nav.reset(Screen.Home); nav.homeTab = 3 }
            "messages" -> { nav.reset(Screen.Home); nav.push(Screen.Messages) }
        }
    }
}
