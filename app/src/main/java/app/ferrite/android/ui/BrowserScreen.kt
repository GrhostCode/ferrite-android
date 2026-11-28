package app.ferrite.android.ui

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Masks
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.ferrite.android.agent.Agent
import app.ferrite.android.browser.Browser
import app.ferrite.android.browser.Tab
import app.ferrite.android.browser.displayHost
import app.ferrite.android.privacy.TorStatus
import app.ferrite.android.data.Secrets
import app.ferrite.android.engine.PagePrompt
import app.ferrite.android.update.UpdateState
import app.ferrite.android.update.Updater

enum class Screen { Browser, Tabs, Settings, History, Bookmarks, Themes }

@Composable
fun BrowserScreen(browser: Browser, agent: Agent, secrets: Secrets) {
    val ctx = LocalContext.current
    val settings by browser.settings.state.collectAsState()
    val private = browser.privateMode
    val theme = remember(settings.theme, private) {
        Themes.byId(ctx, settings.theme).let { if (private) it.privatized() else it }
    }
    if (browser.restoringConnection) {
        FerriteTheme(theme) {
            Column(
                Modifier.fillMaxSize().background(theme.frame).statusBarsPadding()
                    .navigationBarsPadding().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    if (browser.restoreFailed) "Could not restore the normal connection." else "Restoring the normal connection…",
                    color = theme.text,
                )
                if (browser.restoreFailed) {
                    PillButton("Retry", Modifier.heightIn(min = 44.dp)) { browser.restoreOrStart(null) }
                }
            }
        }
        return
    }
    var screen by remember { mutableStateOf(Screen.Browser) }
    var menu by remember { mutableStateOf(false) }
    var agentOpen by remember { mutableStateOf(false) }
    var finding by remember { mutableStateOf(false) }
    val editing = browser.editing

    val canUseAgent = !private || settings.privacyAgent
    LaunchedEffect(private, canUseAgent) {
        if (!canUseAgent) agentOpen = false
        finding = false
    }

    val view = LocalView.current
    SideEffect {
        val window = (view.context as Activity).window
        val ctl = WindowCompat.getInsetsController(window, view)
        browser.applyPageTheme(theme.dark)
        ctl.isAppearanceLightStatusBars = !theme.dark
        ctl.isAppearanceLightNavigationBars = !theme.dark
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            (view.context as Activity).setRecentsScreenshotEnabled(!private)
        }
        if (browser.fullscreen) {
            ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctl.hide(WindowInsetsCompat.Type.systemBars())
        } else ctl.show(WindowInsetsCompat.Type.systemBars())
    }

    FerriteTheme(theme) {
        BackHandler(enabled = true) {
            when {
                browser.fullscreen -> browser.active?.page?.let { p ->
                    (p as? app.ferrite.android.engine.GeckoTab)?.session?.exitFullScreen()
                    browser.fullscreen = false
                    browser.fullscreenView = null
                }
                screen != Screen.Browser -> screen = Screen.Browser
                menu -> menu = false
                editing -> browser.editing = false
                finding -> { finding = false; browser.active?.page?.clearFind() }
                agentOpen -> agentOpen = false
                !browser.back() -> (ctx as Activity).moveTaskToBack(true)
            }
        }

        Box(Modifier.fillMaxSize().background(theme.frame)) {
            when (screen) {
                Screen.Browser -> BrowserMain(
                    browser, agent, secrets,
                    agentOpen = canUseAgent && agentOpen, onAgent = { agentOpen = canUseAgent && it },
                    finding = finding, onFinding = { finding = it },
                    editing = editing, onEditing = { browser.editing = it },
                    onMenu = { menu = true },
                    onTabs = { screen = Screen.Tabs },
                    onSettings = { screen = Screen.Settings },
                )
                Screen.Tabs -> TabSwitcher(browser, onDone = { screen = Screen.Browser })
                Screen.Settings -> SettingsScreen(browser, secrets, onBack = { screen = Screen.Browser }, onThemes = { screen = Screen.Themes })
                Screen.History -> HistoryScreen(browser, onBack = { screen = Screen.Browser }, onOpen = { url -> browser.active?.let { browser.navigate(it, url) }; screen = Screen.Browser })
                Screen.Bookmarks -> BookmarksScreen(browser, onBack = { screen = Screen.Browser }, onOpen = { url -> browser.active?.let { browser.navigate(it, url) }; screen = Screen.Browser })
                Screen.Themes -> ThemesScreen(browser, onBack = { screen = Screen.Settings })
            }

            if (menu) MenuSheet(
                browser,
                onDismiss = { menu = false },
                onScreen = { screen = it; menu = false },
                onFind = { finding = true; menu = false },
                onAgent = { agentOpen = true; menu = false },
            )

            PageDialogs(browser)
            // Only over the browser itself; other screens have their title bar at the top (Settings shows update status inline).
            if (screen == Screen.Browser && !menu && !private) UpdateBanner(Modifier.align(if (settings.toolbarBottom) Alignment.TopCenter else Alignment.BottomCenter))
        }
    }
}

@Composable
private fun BrowserMain(
    browser: Browser, agent: Agent, secrets: Secrets,
    agentOpen: Boolean, onAgent: (Boolean) -> Unit,
    finding: Boolean, onFinding: (Boolean) -> Unit,
    editing: Boolean, onEditing: (Boolean) -> Unit,
    onMenu: () -> Unit, onTabs: () -> Unit, onSettings: () -> Unit,
) {
    val th = LocalTheme.current
    val settings by browser.settings.state.collectAsState()
    @Suppress("UNUSED_VARIABLE") val tick = browser.tick
    val tab = browser.active

    if (browser.fullscreen) {
        val v = browser.fullscreenView
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
            if (v != null) AndroidView(factory = { (v.parent as? ViewGroup)?.removeView(v); v }, modifier = Modifier.fillMaxSize())
            else if (tab != null) PageArea(browser, tab, Modifier.fillMaxSize())
        }
        return
    }

    val bottom = settings.toolbarBottom
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        val toolbar = @Composable {
            Toolbar(browser, tab, editing, onEditing, agentOpen, onAgent = { onAgent(!agentOpen) }, onMenu = onMenu, onTabs = onTabs, top = !bottom)
        }
        if (!bottom) toolbar()
        if (finding && tab != null) FindBar(browser, tab, onClose = { onFinding(false); tab.page?.clearFind() })
        Box(Modifier.weight(if (agentOpen) 0.45f else 1f).fillMaxWidth()) {
            if (tab != null) PageArea(browser, tab, Modifier.fillMaxSize())
            if (editing) Suggestions(browser, Modifier.fillMaxSize())
            val st = tab?.page?.state?.collectAsState()?.value
            if (tab != null && tab.internal == null && st != null && st.loading) {
                LinearProgressIndicator(
                    progress = { st.progress.coerceIn(0.05f, 1f) },
                    color = th.accent,
                    trackColor = androidx.compose.ui.graphics.Color.Transparent,
                    modifier = Modifier.fillMaxWidth().height(2.dp).align(if (bottom) Alignment.BottomCenter else Alignment.TopCenter),
                )
            }
        }
        if (agentOpen) {
            AgentPanel(browser, agent, secrets, onClose = { onAgent(false) }, onSettings = onSettings, modifier = Modifier.weight(0.55f).fillMaxWidth())
        }
        if (bottom) toolbar()
    }
}

@Composable
fun PageArea(browser: Browser, tab: Tab, modifier: Modifier) {
    if (tab.markdown != null) {
        MarkdownPage(browser, tab, modifier)
        return
    }
    val page = tab.page
    if (tab.internal != null || page == null) {
        if (browser.privateMode) PrivatePage(browser, modifier) else NewTabPage(browser, modifier)
        return
    }
    key(page) {
        AndroidView(
            factory = { c ->
                FrameLayout(c).apply {
                    (page.view.parent as? ViewGroup)?.removeView(page.view)
                    addView(page.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                }
            },
            onRelease = { it.removeAllViews() },
            modifier = modifier,
        )
    }
}

@Composable
private fun Toolbar(
    browser: Browser, tab: Tab?, editing: Boolean, onEditing: (Boolean) -> Unit,
    agentOpen: Boolean, onAgent: () -> Unit, onMenu: () -> Unit, onTabs: () -> Unit, top: Boolean,
) {
    val th = LocalTheme.current
    val focus = LocalFocusManager.current
    @Suppress("UNUSED_VARIABLE") val tick = browser.tick
    val url = tab?.url ?: ""
    val secure = tab?.page?.state?.value?.secure == true && tab.internal == null
    var field by remember { mutableStateOf(TextFieldValue("")) }
    val fr = remember { FocusRequester() }

    LaunchedEffect(editing) {
        if (editing) {
            val text = if (url.startsWith("ferrite://")) "" else url
            field = TextFieldValue(text, TextRange(0, text.length))
            fr.requestFocus()
        } else focus.clearFocus()
    }

    Column(Modifier.fillMaxWidth().background(th.toolbar)) {
        if (!top) Spacer(Modifier.fillMaxWidth().height(1.dp).background(th.border))
        if (browser.privateMode) {
            val status = when (val tor = browser.torStatus) {
                TorStatus.Off -> "Tor off"
                is TorStatus.Connecting -> "Tor connecting · ${tor.progress}%"
                TorStatus.Ready -> "Tor connected"
                TorStatus.Failed -> "Tor offline"
            }
            val settings by browser.settings.state.collectAsState()
            PillButton(
                status,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp).heightIn(min = 44.dp),
                enabled = !browser.leavingPrivacy,
            ) { browser.setTor(!settings.privacyTor) }
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val shape = RoundedCornerShape(22.dp)
            Row(
                Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(shape)
                    .background(if (editing) th.omniboxFocus else th.omnibox)
                    .border(1.dp, if (editing) th.accent else th.border, shape)
                    .clickable(enabled = !editing) { onEditing(true) }
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    when {
                        browser.privateMode -> Icons.Default.Masks
                        editing -> Icons.Default.Search
                        secure -> Icons.Default.Lock
                        else -> Icons.Default.Public
                    },
                    contentDescription = if (browser.privateMode) "Privacy mode" else null,
                    tint = if (browser.privateMode) th.accent else th.textDim,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                if (editing) {
                    BasicTextField(
                        value = field,
                        onValueChange = { field = it; browser.suggestQuery = it.text },
                        singleLine = true,
                        textStyle = TextStyle(color = th.text, fontSize = 16.sp),
                        cursorBrush = SolidColor(th.accent),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
                        keyboardActions = KeyboardActions(onGo = {
                            val t = browser.active ?: browser.newTab(null)
                            browser.navigate(t, field.text)
                            onEditing(false)
                        }),
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(fr)
                            .onFocusChanged { if (!it.isFocused && editing) Unit },
                    )
                    if (field.text.isNotEmpty()) IconBtn(Icons.Default.Close, "Clear") { field = TextFieldValue(""); browser.suggestQuery = "" }
                    else IconBtn(Icons.Default.Close, "Cancel") { onEditing(false) }
                } else {
                    // Shrinks to fit before it ever cuts the host off.
                    androidx.compose.foundation.text.BasicText(
                        when {
                            tab?.internal != null || url.isBlank() -> "Search or URL"
                            tab?.markdown != null -> if (url.startsWith("http")) url else tab.title
                            else -> displayHost(url)
                        },
                        style = TextStyle(color = if (tab?.internal != null || url.isBlank()) th.textDim else th.text, fontSize = 16.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = 16.sp, stepSize = 0.5.sp),
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    if (tab != null && tab.internal == null && url.isNotBlank()) {
                        val starred = browser.library.bookmarks.collectAsState().value.any { it.url == url }
                        if (starred) Icon(Icons.Default.Star, "Bookmarked", tint = th.accent, modifier = Modifier.padding(end = 8.dp).size(18.dp))
                    }
                }
            }
            if (!editing) {
                Spacer(Modifier.width(2.dp))
                val settings by browser.settings.state.collectAsState()
                if (!browser.privateMode || settings.privacyAgent) {
                    IconBtn(Icons.Default.AutoAwesome, if (agentOpen) "Close agent" else "Agent", tint = if (agentOpen) th.accent else th.text, onClick = onAgent)
                }
                TabCountButton(browser.tabs.size, onTabs)
                IconBtn(Icons.Default.MoreVert, "Menu", onClick = onMenu)
            }
        }
        if (top) Spacer(Modifier.fillMaxWidth().height(1.dp).background(th.border))
    }
}

@Composable
private fun TabCountButton(count: Int, onClick: () -> Unit) {
    val th = LocalTheme.current
    // A counter badge: sized in dp so huge font scales can't overflow the square.
    val fs = with(LocalDensity.current) { 12.dp.toSp() }
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).clickable(onClickLabel = "Tabs", onClick = onClick).semantics { contentDescription = "Tabs" }, contentAlignment = Alignment.Center) {
        Box(
            Modifier.defaultMinSize(22.dp, 22.dp).border(1.6.dp, th.text, RoundedCornerShape(6.dp)).padding(horizontal = 3.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(if (count > 99) "∞" else count.toString(), color = th.text, fontSize = fs, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
private fun Suggestions(browser: Browser, modifier: Modifier) {
    val th = LocalTheme.current
    val q = browser.suggestQuery.trim()
    val history by browser.library.history.collectAsState()
    val bookmarks by browser.library.bookmarks.collectAsState()
    val private = browser.privateMode
    val items = remember(q, history, bookmarks, private) {
        if (private) return@remember emptyList()
        val all = bookmarks.map { Triple(it.title, it.url, true) } + history.map { Triple(it.title, it.url, false) }
        val m = if (q.isEmpty()) all.take(8) else all.filter { it.first.contains(q, true) || it.second.contains(q, true) }
        m.distinctBy { it.second }.take(12)
    }
    LazyColumn(modifier.background(th.frame)) {
        if (q.isNotEmpty()) item {
            SuggestionRow(Icons.Default.Search, q, "Search or open", onClick = {
                browser.active?.let { browser.navigate(it, q) }
                browser.requestCloseEditing()
            })
        }
        items(items, key = { it.second }) { (title, url, star) ->
            SuggestionRow(if (star) Icons.Default.Star else Icons.Default.History, title.ifBlank { displayHost(url) }, displayHost(url), onClick = {
                browser.active?.let { browser.navigate(it, url) }
                browser.requestCloseEditing()
            })
        }
    }
}

@Composable
private fun SuggestionRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, sub: String, onClick: () -> Unit) {
    val th = LocalTheme.current
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = th.textDim, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = th.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, color = th.textDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun FindBar(browser: Browser, tab: Tab, onClose: () -> Unit) {
    val th = LocalTheme.current
    var q by remember { mutableStateOf("") }
    val fr = remember { FocusRequester() }
    val st = tab.page?.state?.collectAsState()?.value
    LaunchedEffect(Unit) { fr.requestFocus() }
    Row(
        Modifier.fillMaxWidth().background(th.toolbar).padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = q,
            onValueChange = { q = it; tab.page?.find(it) },
            singleLine = true,
            textStyle = TextStyle(color = th.text, fontSize = 16.sp),
            cursorBrush = SolidColor(th.accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { tab.page?.find(q, true) }),
            decorationBox = { inner ->
                Box(Modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
                    if (q.isEmpty()) Text("Find in page", color = th.textDim, fontSize = 16.sp, maxLines = 1)
                    inner()
                }
            },
            modifier = Modifier.weight(1f).focusRequester(fr),
        )
        if (st != null && st.findMatches >= 0) {
            Text("${st.findIndex}/${st.findMatches}", color = th.textDim, fontSize = 13.sp, maxLines = 1, modifier = Modifier.padding(horizontal = 4.dp))
        }
        IconBtn(Icons.Default.KeyboardArrowUp, "Previous") { tab.page?.find(q, false) }
        IconBtn(Icons.Default.KeyboardArrowDown, "Next") { tab.page?.find(q, true) }
        IconBtn(Icons.Default.Close, "Close find", onClick = onClose)
    }
}

/** Page dialogs (alert/confirm/prompt/select/permission), link menus, and agent confirmations. */
@Composable
private fun PageDialogs(browser: Browser) {
    val th = LocalTheme.current
    val ctx = LocalContext.current
    @Suppress("DEPRECATION") val clipboard = LocalClipboardManager.current

    browser.confirm?.let { c ->
        AlertDialog(
            onDismissRequest = { c.result.complete(false) },
            title = { Text(c.title) },
            text = { Text(c.detail) },
            confirmButton = { TextButton(onClick = { c.result.complete(true) }) { Text("Allow") } },
            dismissButton = { TextButton(onClick = { c.result.complete(false) }) { Text("Deny") } },
        )
    }

    browser.contextMenu?.let { m ->
        val link = m.link
        val image = m.image
        AlertDialog(
            onDismissRequest = { browser.contextMenu = null },
            title = { Text(link ?: image ?: "", maxLines = 3, overflow = TextOverflow.Ellipsis, fontSize = 15.sp) },
            text = {
                Column {
                    fun act(label: String, f: () -> Unit) = @Composable {
                        Text(label, color = th.text, fontSize = 16.sp, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { f(); browser.contextMenu = null }.padding(vertical = 12.dp, horizontal = 4.dp))
                    }
                    if (link != null) {
                        act("Open in new tab") { browser.newTab(link, activate = false); (ctx as? app.ferrite.android.browser.Platform)?.toast("Opened in a new tab") }()
                        act("Open in new tab and switch") { browser.newTab(link) }()
                        act("Copy link") { clipboard.setText(AnnotatedString(link)) }()
                        act("Share link") { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link), null)) }()
                    }
                    if (image != null) {
                        act("Open image in new tab") { browser.newTab(image) }()
                        if (!browser.privateMode) {
                            act("Download image") { (ctx as? app.ferrite.android.browser.Platform)?.download(image, null, null, null) }()
                        }
                        act("Copy image address") { clipboard.setText(AnnotatedString(image)) }()
                    }
                }
            },
            confirmButton = { TextButton(onClick = { browser.contextMenu = null }) { Text("Close") } },
        )
    }

    val activeId = browser.activeId
    val p = browser.prompts.firstOrNull { it.first == activeId } ?: return
    val prompt = p.second
    val done = { browser.answerPrompt(p) }
    val title = prompt.host.ifBlank { "This page" } + " says"
    when (prompt) {
        is PagePrompt.Alert -> AlertDialog(
            onDismissRequest = { prompt.done(); done() },
            title = { Text(title, fontSize = 16.sp) },
            text = { Box(Modifier.heightIn(max = 360.dp)) { LazyColumn { item { Text(prompt.message) } } } },
            confirmButton = { TextButton(onClick = { prompt.done(); done() }) { Text("OK") } },
        )
        is PagePrompt.Confirm -> AlertDialog(
            onDismissRequest = { prompt.result(false); done() },
            title = { Text(title, fontSize = 16.sp) },
            text = { Box(Modifier.heightIn(max = 360.dp)) { LazyColumn { item { Text(prompt.message) } } } },
            confirmButton = { TextButton(onClick = { prompt.result(true); done() }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { prompt.result(false); done() }) { Text("Cancel") } },
        )
        is PagePrompt.TextInput -> {
            var v by remember(prompt) { mutableStateOf(prompt.default) }
            AlertDialog(
                onDismissRequest = { prompt.result(null); done() },
                title = { Text(title, fontSize = 16.sp) },
                text = { Column { Text(prompt.message); Spacer(Modifier.height(8.dp)); OutlinedTextField(v, { v = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) } },
                confirmButton = { TextButton(onClick = { prompt.result(v); done() }) { Text("OK") } },
                dismissButton = { TextButton(onClick = { prompt.result(null); done() }) { Text("Cancel") } },
            )
        }
        is PagePrompt.Permission -> AlertDialog(
            onDismissRequest = { prompt.result(false); done() },
            title = { Text("Allow ${prompt.what}?") },
            text = { Text("${prompt.host.ifBlank { "This page" }} wants to use your ${prompt.what}.") },
            confirmButton = { TextButton(onClick = { prompt.result(true); done() }) { Text("Allow") } },
            dismissButton = { TextButton(onClick = { prompt.result(false); done() }) { Text("Block") } },
        )
        is PagePrompt.Choice -> {
            val picked = remember(prompt) { mutableStateListOf<String>().apply { addAll(prompt.items.filter { it.selected }.map { it.id }) } }
            AlertDialog(
                onDismissRequest = { prompt.result(null); done() },
                text = {
                    LazyColumn(Modifier.heightIn(max = 440.dp)) {
                        items(prompt.items) { it ->
                            when {
                                it.separator -> Spacer(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(1.dp).background(th.border))
                                it.group -> Text(it.label, color = th.textDim, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
                                else -> Row(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(enabled = it.enabled) {
                                        if (prompt.multiple) { if (it.id in picked) picked.remove(it.id) else picked.add(it.id) }
                                        else { prompt.result(listOf(it.id)); done() }
                                    }.heightIn(min = 48.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (prompt.multiple) Checkbox(it.id in picked, null, enabled = it.enabled, colors = CheckboxDefaults.colors(checkedColor = th.accent))
                                    else RadioButton(it.selected, null, enabled = it.enabled, colors = RadioButtonDefaults.colors(selectedColor = th.accent))
                                    Spacer(Modifier.width(10.dp))
                                    Text(it.label, color = th.text.copy(alpha = if (it.enabled) 1f else 0.4f), modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                },
                confirmButton = { if (prompt.multiple) TextButton(onClick = { prompt.result(picked.toList()); done() }) { Text("Done") } },
                dismissButton = { TextButton(onClick = { prompt.result(null); done() }) { Text("Cancel") } },
            )
        }
    }
}

@Composable
private fun UpdateBanner(modifier: Modifier) {
    val th = LocalTheme.current
    val ctx = LocalContext.current
    val st by Updater.state.collectAsState()
    var hidden by remember(st) { mutableStateOf(false) }
    val message = when (val update = st) {
        is UpdateState.Ready -> "Ferrite ${update.version} is ready"
        is UpdateState.NeedsPermission -> "Allow Ferrite to install its updates"
        is UpdateState.WaitingForConfirmation -> "Waiting for Android to confirm the update…"
        is UpdateState.Failed -> update.message
        else -> null
    }
    AnimatedVisibility(!hidden && message != null, modifier = modifier.windowInsetsPadding(WindowInsets.safeDrawing), enter = fadeIn() + slideInVertically(), exit = fadeOut() + slideOutVertically()) {
        Column(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth().then(cardModifier())
                .verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(message.orEmpty(), color = th.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                IconBtn(Icons.Default.Close, "Later") { hidden = true }
            }
            val button = Modifier.heightIn(min = 44.dp)
            when (st) {
                is UpdateState.Ready -> PillButton("Update", button, primary = true) { Updater.install(ctx) }
                is UpdateState.NeedsPermission -> PillButton("Allow", button, primary = true) { Updater.openInstallPermissionSettings(ctx) }
                is UpdateState.Failed -> {
                    PillButton("Retry", button, primary = true) { Updater.install(ctx) }
                    PillButton("Download from GitHub", button) {
                        if (Updater.openReleasesPage(ctx)) hidden = true
                    }
                }
                else -> Unit
            }
        }
    }
}

@Suppress("unused")
private fun copy(ctx: android.content.Context, text: String) {
    val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
    cm.setPrimaryClip(ClipData.newPlainText("link", text))
}
