// Theme, shared pieces, markdown rendering and the first-run guide.
@file:OptIn(ExperimentalSharedTransitionApi::class, ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.skillshelf.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.HapticFeedbackConstants
import android.widget.TextView
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonConfiguration
import io.noties.markwon.MarkwonVisitor
import io.noties.markwon.ext.tables.TablePlugin
import kotlinx.coroutines.launch
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline

@Composable
fun AppTheme(store: Store, content: @Composable (dark: Boolean) -> Unit) {
    val dark = when (store.theme) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }
    val context = LocalContext.current
    val target = when {
        store.dynamicColor && Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    // Fade the large surfaces so switching theme is not a flash.
    @Composable
    fun fade(c: androidx.compose.ui.graphics.Color) = animateColorAsState(c, tween(400), label = "theme").value
    val colors = target.copy(
        background = fade(target.background), surface = fade(target.surface), onSurface = fade(target.onSurface),
        onBackground = fade(target.onBackground), surfaceContainer = fade(target.surfaceContainer),
        surfaceContainerHighest = fade(target.surfaceContainerHighest), primary = fade(target.primary),
    )
    MaterialTheme(colors) { Surface(Modifier.fillMaxSize()) { content(dark) } }
}

/** Haptic for meaningful actions, honouring the setting. */
@Composable
fun rememberHaptic(store: Store): () -> Unit {
    val view = LocalView.current
    return {
        if (store.haptics) {
            view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS)
        }
    }
}

class Shared(val transition: SharedTransitionScope, val visibility: AnimatedVisibilityScope)

val LocalShared = staticCompositionLocalOf<Shared?> { null }

/** Morphs between two screens' elements with the same key. */
@Composable
fun Modifier.shared(key: String): Modifier {
    val s = LocalShared.current ?: return this
    return with(s.transition) { sharedBounds(rememberSharedContentState(key), s.visibility) }
}

/** A full screen with a back arrow. Content and bottom bar stay clear of the keyboard. */
@Composable
fun Page(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    bottom: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
    content: @Composable (PaddingValues) -> Unit,
) = Scaffold(
    modifier = modifier,
    topBar = {
        TopAppBar(
            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = actions,
        )
    },
    bottomBar = { Box(Modifier.windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))) { bottom() } },
    contentWindowInsets = WindowInsets.safeDrawing,
    content = content,
)

/** Empty and error states say what to do next. */
@Composable
fun Teach(icon: ImageVector, title: String, hint: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(hint, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        action()
    }
}

/** Loading placeholder. */
@Composable
fun Skeleton(modifier: Modifier = Modifier) {
    val alpha by rememberInfiniteTransition(label = "skeleton")
        .animateFloat(0.3f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "alpha")
    Column(modifier.fillMaxWidth().graphicsLayer { this.alpha = alpha }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(0.6f, 1f, 0.9f, 0.75f, 0.95f, 0.5f).forEach {
            Box(Modifier.fillMaxWidth(it).height(18.dp).clip(RoundedCornerShape(9.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest))
        }
    }
}

private val honest = object : AbstractMarkwonPlugin() {
    // HTML (including comments) is sent to the AI, so the preview must show it rather than hide it.
    override fun configureVisitor(builder: MarkwonVisitor.Builder) {
        builder.on(HtmlBlock::class.java) { v, n ->
            v.ensureNewLine()
            v.builder().append(n.literal.orEmpty())
            v.forceNewLine()
        }
        builder.on(HtmlInline::class.java) { v, n -> v.builder().append(n.literal.orEmpty()) }
    }

    // Skill files are untrusted: only web links open.
    override fun configureConfiguration(builder: MarkwonConfiguration.Builder) {
        builder.linkResolver { view, link ->
            val uri = Uri.parse(link)
            if (uri.scheme == "https" || uri.scheme == "http") {
                runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            }
        }
    }
}

@Composable
fun Markdown(text: String) {
    val context = LocalContext.current
    val markwon = remember { Markwon.builder(context).usePlugin(TablePlugin.create(context)).usePlugin(honest).build() }
    val color = MaterialTheme.colorScheme.onSurface.toArgb()
    val link = MaterialTheme.colorScheme.primary.toArgb()
    val body = remember(text) { frontmatter(text).second }
    AndroidView(
        factory = { TextView(it).apply { textSize = 15f } },
        modifier = Modifier.fillMaxWidth(),
        update = {
            it.setTextColor(color)
            it.setLinkTextColor(link)
            // Parsing is the expensive part: only redo it when something changed.
            val key = body to (color to link)
            if (it.tag != key) {
                it.tag = key
                markwon.setMarkdown(it, body)
            }
        },
    )
}

private class Step(val icon: ImageVector, val title: String, val text: String)

private val STEPS = listOf(
    Step(Icons.Filled.AutoStories, "A skill is know-how", "A short written guide that tells an AI how to do something well: summarize, review code, take notes. Eight are already in your library."),
    Step(Icons.Filled.Download, "Add your own", "Paste a GitHub link, share one into SkillShelf, or paste markdown. You see it before it is saved."),
    Step(Icons.Filled.Bolt, "Fire it", "Tap ⚡ on a skill, type your task, tap Fire. Premium can combine several skills in one prompt."),
    Step(Icons.Filled.IosShare, "Send it to any AI", "You get one markdown file in the share sheet: your task plus the skills. Nothing is installed in other apps."),
)

@Composable
fun Guide(onDone: () -> Unit) {
    val pager = rememberPagerState { STEPS.size }
    val scope = rememberCoroutineScope()
    val float by rememberInfiniteTransition(label = "guide")
        .animateFloat(-1f, 1f, infiniteRepeatable(tween(1800, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "float")
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        TextButton(onDone, Modifier.align(Alignment.End)) { Text("Skip") }
        HorizontalPager(pager, Modifier.weight(1f)) { page ->
            val step = STEPS[page]
            // How far this page is from centre drives the parallax.
            fun offset() = (pager.currentPage - page) + pager.currentPageOffsetFraction
            Column(Modifier.fillMaxSize().padding(16.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                Box(
                    Modifier.size(160.dp).graphicsLayer {
                        val o = kotlin.math.abs(offset()).coerceAtMost(1f)
                        scaleX = 1f - o / 2
                        scaleY = 1f - o / 2
                        rotationZ = offset() * 90f
                        translationY = float * 10.dp.toPx()
                    }.clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                    Alignment.Center,
                ) { Icon(step.icon, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer) }
                Spacer(Modifier.height(32.dp))
                Column(
                    Modifier.graphicsLayer { translationX = -offset() * 120.dp.toPx(); alpha = 1f - kotlin.math.abs(offset()).coerceAtMost(1f) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(step.title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    Text(step.text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(STEPS.size) {
                val width by animateDpAsState(if (it == pager.currentPage) 24.dp else 8.dp, label = "dot")
                Box(
                    Modifier.size(width, 8.dp).clip(CircleShape)
                        .background(if (it == pager.currentPage) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                )
            }
        }
        val last = pager.currentPage == STEPS.lastIndex
        Button(
            { if (last) onDone() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
            Modifier.fillMaxWidth(),
        ) { Text(if (last) "Get started" else "Next") }
    }
}
