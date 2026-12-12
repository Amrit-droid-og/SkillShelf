@file:OptIn(ExperimentalSharedTransitionApi::class, ExperimentalLayoutApi::class)

package com.skillshelf.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.launch

private val TABS = listOf("library", "history", "settings")

class MainActivity : ComponentActivity() {
    // Where an incoming intent (shortcut, widget, tile, share) wants to go.
    private var deepLink by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val store = (application as App).store
        if (savedInstanceState == null) {
            handle(intent)
            store.checkUpdate(manual = false)
        }
        setContent {
            AppTheme(store) { dark ->
                LaunchedEffect(dark) {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
                Root(store, deepLink) { deepLink = null }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    // The clipboard is only readable while the window has focus.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) (application as App).store.checkClipboard()
    }

    private fun handle(intent: Intent) {
        // Relaunching from Recents replays the old intent; ignore it.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val store = (application as App).store
        when (intent.action) {
            ACTION_HISTORY -> deepLink = "history"
            ACTION_INSTALL -> { store.resetInstall(); deepLink = "add" }
            ACTION_FIRE -> {
                intent.getStringExtra(EXTRA_SKILL)?.let { id -> if (store.skill(id) != null) store.selected = listOf(id) }
                deepLink = "compose"
            }
            Intent.ACTION_SEND, Intent.ACTION_VIEW -> {
                @Suppress("DEPRECATION")
                val file: Uri? = if (intent.action == Intent.ACTION_VIEW) intent.data else intent.getParcelableExtra(Intent.EXTRA_STREAM)
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
                when {
                    file != null -> store.openFile(file)
                    text.isEmpty() -> return
                    // A link (possibly with a title around it) is fetched; anything else is the skill itself.
                    text.length < 500 && !text.startsWith("#") && !text.startsWith("---") &&
                        (text.contains("http") || text.startsWith("github.com/")) -> store.fetch(text)
                    else -> store.paste(text)
                }
                deepLink = "add"
            }
        }
    }
}

@Composable
private fun Root(store: Store, deepLink: String?, onDeepLink: () -> Unit) {
    if (!store.guided) {
        Guide { store.guided = true }
        return
    }
    if (!store.offerSeen && !store.premium) {
        OfferScreen(onSkip = { store.offerSeen = true }, onContinue = { store.offerSeen = true; store.wantPremium = true })
        return
    }
    // Routes: tabs, "add", "compose", "skill:<id>", "edit:<id>", "update:<id>", "entry:<id>".
    val stackSaver = listSaver<List<String>, String>({ ArrayList(it) }, { it })
    var stack by rememberSaveable(stateSaver = stackSaver) { mutableStateOf(listOf("library")) }
    val route = stack.last()
    fun push(r: String) { if (stack.last() != r) stack = stack.filter { it != r } + r }
    fun tab(r: String) { stack = if (r == "library") listOf(r) else listOf("library", r) }
    // Tied to the route: a screen that is animating out cannot pop its successor.
    fun popFrom(r: String) { if (stack.size > 1 && stack.last() == r) stack = stack.dropLast(1) }

    LaunchedEffect(deepLink) {
        if (deepLink != null) {
            if (deepLink in TABS) tab(deepLink) else stack = listOf("library", deepLink)
            onDeepLink()
        }
    }
    BackHandler(stack.size > 1) { popFrom(route) }
    LaunchedEffect(Unit) { store.resumeClaim() }
    LaunchedEffect(store.wantPremium) {
        if (store.wantPremium) {
            store.wantPremium = false
            push("premium")
        }
    }

    val pages = rememberSaveableStateHolder() // keeps search and scroll per screen
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(store.snack) {
        val snack = store.snack ?: return@LaunchedEffect
        store.snack = null
        snackbar.currentSnackbarData?.dismiss()
        // Launched elsewhere so clearing the message does not cancel the snackbar.
        scope.launch {
            val result = snackbar.showSnackbar(snack.text, snack.action, duration = if (snack.action != null) SnackbarDuration.Long else SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) snack.run()
        }
    }

    val showBar = route in TABS
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            SharedTransitionLayout(Modifier.weight(1f)) {
                val depth = remember { intArrayOf(stack.size) }
                val forward = remember(route) { (stack.size >= depth[0]).also { depth[0] = stack.size } }
                AnimatedContent(
                    targetState = route,
                    transitionSpec = {
                        val tabs = initialState in TABS && targetState in TABS
                        val dir = if (forward) 1 else -1
                        if (tabs) fadeIn(tween(200)) togetherWith fadeOut(tween(120))
                        else (slideInHorizontally(tween(280)) { dir * it / 6 } + fadeIn(tween(220))) togetherWith
                            (slideOutHorizontally(tween(280)) { -dir * it / 6 } + fadeOut(tween(150)))
                    },
                    label = "page",
                ) { r ->
                    CompositionLocalProvider(LocalShared provides Shared(this@SharedTransitionLayout, this)) {
                        pages.SaveableStateProvider(r) {
                            val back = { popFrom(r) }
                            val id = r.substringAfter(':', "")
                            when (r.substringBefore(':')) {
                                "library" -> LibraryScreen(store, ::push)
                                "history" -> HistoryScreen(store, ::push)
                                "settings" -> SettingsScreen(store, ::push)
                                "add" -> AddScreen(store, back)
                                "compose" -> ComposeScreen(store, back, ::push)
                                "premium" -> PremiumScreen(store, back)
                                "skill" -> DetailScreen(store, id, back, ::push)
                                "edit" -> EditScreen(store, id, back)
                                "update" -> UpdateScreen(store, id, back)
                                "entry" -> EntryScreen(store, id, back, ::push)
                            }
                        }
                    }
                }
            }
            AnimatedVisibility(showBar && !WindowInsets.isImeVisible) {
                NavigationBar {
                    listOf(
                        Triple("library", "Library", Icons.Filled.AutoStories),
                        Triple("history", "History", Icons.Filled.History),
                        Triple("settings", "Settings", Icons.Filled.Settings),
                    ).forEach { (key, label, icon) ->
                        NavigationBarItem(route == key, { tab(key) }, icon = { Icon(icon, null) }, label = { Text(label) })
                    }
                }
            }
        }
        SnackbarHost(
            snackbar,
            Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .padding(bottom = if (showBar) 148.dp else 96.dp), // clear of the FAB and bottom buttons
        )
    }
}
