package app.ferrite.android.ui

import android.content.Intent
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ferrite.android.BuildConfig
import app.ferrite.android.browser.Browser
import app.ferrite.android.browser.SEARCH_ENGINES
import app.ferrite.android.data.EngineRule
import app.ferrite.android.data.Secrets
import app.ferrite.android.update.UpdateState
import app.ferrite.android.update.Updater
import java.text.DateFormat
import java.util.Date

private data class Choice(val label: String, val value: String, val sub: String? = null)

@Composable
fun SettingsScreen(browser: Browser, secrets: Secrets, onBack: () -> Unit, onThemes: () -> Unit) {
    val th = LocalTheme.current
    val ctx = LocalContext.current
    val s by browser.settings.state.collectAsState()
    var picker by remember { mutableStateOf<Triple<String, List<Choice>, (String) -> Unit>?>(null) }
    var currentPick by remember { mutableStateOf("") }
    var edit by remember { mutableStateOf<Triple<String, String, (String) -> Unit>?>(null) }
    var keyDialog by remember { mutableStateOf(false) }
    var ruleDialog by remember { mutableStateOf(false) }
    var keyTick by remember { mutableStateOf(0) }
    val theme = remember(s.theme) { Themes.byId(ctx, s.theme) }
    fun pick(title: String, current: String, choices: List<Choice>, f: (String) -> Unit) { currentPick = current; picker = Triple(title, choices, f) }
    val engines = listOf(Choice("Chromium", "chromium", "Android System WebView"), Choice("Firefox", "firefox", "GeckoView, Firefox's engine"))
    val providers = listOf(
        Choice("Anthropic", "anthropic", "Claude models, your API key"),
        Choice("OpenAI", "openai", "GPT models, your API key"),
        Choice("OpenAI-compatible", "openai-compatible", "OpenRouter, LM Studio, vLLM… needs a base URL"),
        Choice("Ollama", "ollama", "A local model server on your network"),
    )

    ScreenScaffold("Settings", onBack) {
        LazyColumn(Modifier.fillMaxSize()) {
            item { SectionTitle("General") }
            item {
                SettingRow("Default engine", engines.first { it.value == s.engine }.let { "${it.label} — ${it.sub}" }, onClick = {
                    pick("Default engine", s.engine, engines) { v -> browser.settings.update { it.copy(engine = v) } }
                })
            }
            item {
                val name = SEARCH_ENGINES.firstOrNull { it.second == s.search }?.first ?: "Custom"
                SettingRow("Search engine", name, onClick = {
                    pick("Search engine", s.search, SEARCH_ENGINES.map { Choice(it.first, it.second) } + Choice("Custom…", "custom")) { v ->
                        if (v == "custom") edit = Triple("Search URL (use %s for the query)", s.search) { u -> if (u.isNotBlank()) browser.settings.update { it.copy(search = u.trim()) } }
                        else browser.settings.update { it.copy(search = v) }
                    }
                })
            }
            item {
                SettingRow("Homepage", if (s.homepage == "ferrite://newtab") "New tab page" else s.homepage, onClick = {
                    edit = Triple("Homepage (ferrite://newtab for the start page)", s.homepage) { u -> browser.settings.update { it.copy(homepage = u.trim().ifEmpty { "ferrite://newtab" }) } }
                })
            }
            item { SwitchRow("Block ads and trackers", "Use Ferrite's blocklist in normal tabs. It is always on in Privacy mode.", s.blockAds) { browser.applyBlockAds(it) } }
            item { SwitchRow("Restore tabs", "Reopen your tabs when Ferrite starts", s.restoreSession) { v -> browser.settings.update { it.copy(restoreSession = v) } } }
            item { SwitchRow("Toolbar at the bottom", "Easier to reach with one hand", s.toolbarBottom) { v -> browser.settings.update { it.copy(toolbarBottom = v) } } }
            item { SwitchRow("Desktop sites", "Ask sites for their desktop version", s.desktopMode) { browser.setDesktopMode(it) } }
            item {
                SettingRow("Default browser", "Open links from other apps in Ferrite", onClick = {
                    runCatching { ctx.startActivity(Intent(AndroidSettings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
                })
            }

            item { SectionTitle("Engine rules") }
            item { Dim("Open matching sites in a specific engine. A pattern is a site (youtube.com) or a * pattern over the URL.", Modifier.padding(horizontal = 20.dp)) }
            items(s.engineRules) { r ->
                SettingRow(r.pattern, if (r.engine == "firefox") "Firefox" else "Chromium") {
                    IconBtn(Icons.Default.Delete, "Remove rule", tint = th.textDim) {
                        browser.settings.update { it.copy(engineRules = it.engineRules - r) }
                    }
                }
            }
            item { Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) { PillButton("Add rule") { ruleDialog = true } } }

            item { SectionTitle("Appearance") }
            item { SettingRow("Theme", theme.name, onClick = onThemes) }

            item { SectionTitle("Agent") }
            item {
                SettingRow("Provider", providers.first { it.value == s.agentProvider }.label, onClick = {
                    pick("Provider", s.agentProvider, providers) { v ->
                        val model = when (v) {
                            "anthropic" -> "claude-opus-5-5"
                            "openai" -> if (s.agentProvider == "openai") s.agentModel else "gpt-5"
                            else -> s.agentModel
                        }
                        browser.settings.update { it.copy(agentProvider = v, agentModel = model) }
                    }
                })
            }
            item { SettingRow("Model", s.agentModel, onClick = { edit = Triple("Model", s.agentModel) { m -> if (m.isNotBlank()) browser.settings.update { it.copy(agentModel = m.trim()) } } }) }
            if (s.agentProvider != "anthropic" && s.agentProvider != "openai" || s.agentBaseUrl.isNotBlank()) item {
                SettingRow("Base URL", s.agentBaseUrl.ifBlank { "Not set" }, onClick = {
                    edit = Triple("Base URL (e.g. http://192.168.1.10:11434/v1)", s.agentBaseUrl) { u -> browser.settings.update { it.copy(agentBaseUrl = u.trim()) } }
                })
            }
            item {
                @Suppress("UNUSED_VARIABLE") val k = keyTick
                val has = secrets.has(s.agentProvider)
                SettingRow("API key", if (has) "Saved, encrypted on this phone" else if (s.agentProvider == "ollama") "Not needed for Ollama" else "Not set", onClick = { keyDialog = true })
            }
            item {
                SettingRow("Max steps per request", s.agentMaxTurns.toString(), onClick = {
                    edit = Triple("Max steps (1–200)", s.agentMaxTurns.toString()) { v -> v.toIntOrNull()?.let { n -> browser.settings.update { it.copy(agentMaxTurns = n.coerceIn(1, 200)) } } }
                })
            }
            item { Dim("Claude Code and Codex need a computer. Connecting to your own server is planned for a later version.", Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) }

            item { SectionTitle("Updates") }
            item { UpdateSettings(onBack) }
            item { SwitchRow("Check automatically", "Looks for new releases on GitHub every few hours", s.autoUpdate) { v -> browser.settings.update { it.copy(autoUpdate = v) } } }
            item { SwitchRow("Install automatically", "Installs downloaded updates when you leave Ferrite. Settings, tabs and keys are kept.", s.autoInstall) { v -> browser.settings.update { it.copy(autoInstall = v) } } }

            item { SectionTitle("Privacy") }
            item {
                if (s.privacyTor) {
                    SettingRow("Private engine", "Firefox (required for Tor)")
                } else {
                    SwitchRow("Random private engine", "Choose Firefox or Chromium for each new private tab when both are available.", s.privacyRandomEngine) { on ->
                        browser.settings.update { it.copy(privacyRandomEngine = on) }
                    }
                }
            }
            item { SwitchRow("Use Tor in Privacy mode", "Wait for Tor before private pages load.", s.privacyTor, browser::setTor) }
            item {
                SwitchRow("Let the agent use private tabs", "The agent can send page content to your configured model provider.", s.privacyAgent, browser::setPrivateAgent)
            }
            item {
                var confirm by remember { mutableStateOf(false) }
                SettingRow("Clear history", "Removes all browsing history", onClick = { confirm = true })
                if (confirm) AlertDialog(
                    onDismissRequest = { confirm = false },
                    title = { Text("Clear all history?") },
                    text = { Text("This can't be undone.") },
                    confirmButton = { TextButton(onClick = { browser.library.clearHistory(); confirm = false }) { Text("Clear") } },
                    dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
                )
            }
            item { Spacer(Modifier.height(32.dp)) }
        }
    }

    picker?.let { (title, choices, f) ->
        AlertDialog(
            onDismissRequest = { picker = null },
            title = { Text(title) },
            text = {
                LazyColumn(Modifier.heightIn(max = 460.dp)) {
                    items(choices) { c ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { picker = null; f(c.value) }.heightIn(min = 52.dp).padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(c.value == currentPick, null, colors = RadioButtonDefaults.colors(selectedColor = th.accent))
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Text(c.label, fontSize = 16.sp)
                                c.sub?.let { Text(it, fontSize = 13.sp, color = th.textDim) }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { picker = null }) { Text("Cancel") } },
        )
    }

    edit?.let { (title, initial, f) ->
        // Starts with the current value selected, so typing replaces it.
        var v by remember(edit) { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial, androidx.compose.ui.text.TextRange(0, initial.length))) }
        val fr = remember { androidx.compose.ui.focus.FocusRequester() }
        androidx.compose.runtime.LaunchedEffect(edit) { runCatching { fr.requestFocus() } }
        AlertDialog(
            onDismissRequest = { edit = null },
            title = { Text(title, fontSize = 18.sp) },
            text = { OutlinedTextField(v, { v = it }, singleLine = true, modifier = Modifier.fillMaxWidth().focusRequester(fr), colors = fieldColors()) },
            confirmButton = { TextButton(onClick = { f(v.text); edit = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { edit = null }) { Text("Cancel") } },
        )
    }

    if (keyDialog) {
        var v by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { keyDialog = false },
            title = { Text("API key") },
            text = {
                Column {
                    Text("Stored encrypted with the Android Keystore. Leave empty and save to remove it.", fontSize = 14.sp, color = th.textDim)
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        v, { v = it }, singleLine = true, placeholder = { Text(if (secrets.has(s.agentProvider)) "•••••••• (saved)" else "Paste your key") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(), colors = fieldColors(),
                    )
                }
            },
            confirmButton = { TextButton(onClick = { secrets.set(s.agentProvider, v); keyTick++; keyDialog = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { keyDialog = false }) { Text("Cancel") } },
        )
    }

    if (ruleDialog) {
        var pattern by remember { mutableStateOf("") }
        var engine by remember { mutableStateOf("firefox") }
        AlertDialog(
            onDismissRequest = { ruleDialog = false },
            title = { Text("Add engine rule") },
            text = {
                Column {
                    OutlinedTextField(pattern, { pattern = it }, singleLine = true, placeholder = { Text("youtube.com") }, modifier = Modifier.fillMaxWidth(), colors = fieldColors(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false))
                    Spacer(Modifier.height(8.dp))
                    engines.forEach { c ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { engine = c.value }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(engine == c.value, null, colors = RadioButtonDefaults.colors(selectedColor = th.accent))
                            Text(c.label, modifier = Modifier.padding(start = 10.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (pattern.isNotBlank()) browser.settings.update { it.copy(engineRules = it.engineRules + EngineRule(pattern.trim(), engine)) }
                    ruleDialog = false
                }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { ruleDialog = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun UpdateSettings(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val th = LocalTheme.current
    val update by Updater.state.collectAsState()
    val lastResult by Updater.lastInstallResult.collectAsState()
    fun openReleases() {
        // The ACTION_VIEW can open a tab in this activity when Ferrite is the default browser.
        if (Updater.openReleasesPage(ctx)) onBack()
    }
    val status = when (val current = update) {
        UpdateState.Idle -> "Version ${BuildConfig.VERSION_NAME}"
        UpdateState.Checking -> "Checking…"
        is UpdateState.UpToDate -> "Version ${current.version} · up to date"
        is UpdateState.Downloading -> "Downloading ${current.version}" +
            if (current.progress >= 0) " · ${(current.progress * 100).toInt()}%" else ""
        is UpdateState.Ready -> "Version ${current.version} is ready to install"
        is UpdateState.Installing -> "Installing ${current.version}…"
        is UpdateState.WaitingForConfirmation -> "Waiting for Android to confirm the ${current.version} update…"
        is UpdateState.NeedsPermission -> "Allow “Install unknown apps” for Ferrite to update"
        is UpdateState.Failed -> if (lastResult?.message == current.message) "Version ${BuildConfig.VERSION_NAME}" else current.message
    }
    SettingRow("Ferrite for Android", status)

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        lastResult?.let { result ->
            val date = remember(result.timestamp) { DateFormat.getDateTimeInstance().format(Date(result.timestamp)) }
            Dim("Last attempt: ${result.message}")
            Dim("$date · ${result.statusName}")
            result.statusMessage?.takeIf { it.isNotBlank() }?.let { Dim(it) }
            result.otherPackageName?.let { Dim("Other package: $it") }
            result.storagePath?.let { Dim("Storage path: $it") }
        }

        val button = Modifier.heightIn(min = 44.dp)
        when (update) {
            is UpdateState.Ready -> PillButton("Install now", button, primary = true) { Updater.install(ctx) }
            is UpdateState.NeedsPermission -> PillButton("Allow installs", button, primary = true) { Updater.openInstallPermissionSettings(ctx) }
            is UpdateState.Failed -> {
                PillButton("Retry", button, primary = true) { Updater.install(ctx) }
                PillButton("Download from GitHub", button, onClick = ::openReleases)
            }
            is UpdateState.Installing, is UpdateState.WaitingForConfirmation -> Unit
            else -> PillButton("Check for updates", button, enabled = update !is UpdateState.Checking && update !is UpdateState.Downloading) {
                Updater.checkNow(ctx)
            }
        }

        TextButton(onClick = ::openReleases, modifier = button) {
            Text("Open releases page", color = th.accent, fontSize = 13.sp)
        }
        Dim("Installing the release APK over Ferrite keeps your data.")
    }
}

@Composable
fun fieldColors() = LocalTheme.current.let { th ->
    OutlinedTextFieldDefaults.colors(
        focusedBorderColor = th.accent, unfocusedBorderColor = th.border, cursorColor = th.accent,
        focusedTextColor = th.text, unfocusedTextColor = th.text,
    )
}
