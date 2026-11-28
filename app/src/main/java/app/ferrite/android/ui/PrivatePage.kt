package app.ferrite.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Masks
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ferrite.android.browser.Browser
import app.ferrite.android.privacy.TorStatus

@Composable
fun PrivatePage(browser: Browser, modifier: Modifier) {
    val theme = LocalTheme.current
    val settings by browser.settings.state.collectAsState()
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(Icons.Default.Masks, null, tint = theme.accent)
        Text("Privacy mode", color = theme.text, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
        val error = browser.privacyError
        if (error != null) Text(error, color = theme.warning)
        else Text(
            when {
                browser.leavingPrivacy -> "Restoring your regular tabs…"
                browser.torStatus == TorStatus.Ready -> "Connected through Tor"
                browser.privateReady -> "Connected directly"
                else -> "Private pages will load when the connection is ready."
            },
            color = theme.textDim,
        )
        Text(
            "Search or enter a URL",
            color = theme.accent,
            modifier = Modifier.fillMaxWidth().then(cardModifier()).clickable(enabled = !browser.leavingPrivacy) {
                browser.editing = true
            }.heightIn(min = 48.dp).padding(14.dp),
        )
        PrivacyFact("Temporary profiles", "Ferrite skips history and saved tabs. Bookmarks can be saved by tapping Bookmark. Downloads are unavailable.")
        PrivacyFact("Tracking protection", "Ferrite strips common tracking parameters, sends Global Privacy Control where supported, and limits device fingerprinting.")
        if (!browser.canUsePrivateChromium) {
            PrivacyFact("Firefox", "This WebView can't run private Chromium tabs with the required protections.")
        }
        SwitchRow("Use Tor", "Private pages stay offline while Tor connects or if it becomes unavailable.", settings.privacyTor, browser::setTor)
        PillButton("New identity", Modifier.fillMaxWidth().heightIn(min = 44.dp), enabled = !browser.leavingPrivacy, onClick = browser::newIdentity)
        Text(
            if (settings.privacyAgent) "The agent can use private tabs." else "Agent access to private tabs is off.",
            color = theme.textDim,
        )
    }
}

@Composable
private fun PrivacyFact(title: String, detail: String) {
    val theme = LocalTheme.current
    Column(Modifier.fillMaxWidth().then(cardModifier()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, color = theme.text, fontWeight = FontWeight.SemiBold)
        Text(detail, color = theme.textDim)
    }
}
