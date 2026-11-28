package app.ferrite.android.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ferrite.android.agent.Agent
import app.ferrite.android.agent.ChatItem
import app.ferrite.android.browser.Browser
import app.ferrite.android.data.Secrets

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgentPanel(browser: Browser, agent: Agent, secrets: Secrets, onClose: () -> Unit, onSettings: () -> Unit, modifier: Modifier) {
    val th = LocalTheme.current
    val settings by browser.settings.state.collectAsState()
    val items by agent.items.collectAsState()
    val busy by agent.busy.collectAsState()
    var input by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    val needsKey = settings.agentProvider in setOf("anthropic", "openai") && !secrets.has(settings.agentProvider)

    LaunchedEffect(items.size) { if (items.isNotEmpty()) list.animateScrollToItem(items.size - 1) }

    Column(modifier.background(th.panel)) {
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(th.border))
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Agent", color = th.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text("${settings.agentProvider} · ${settings.agentModel}", color = th.textDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconBtn(Icons.Default.AddComment, "New chat") { agent.reset() }
            IconBtn(Icons.Default.Close, "Close agent", onClick = onClose)
        }

        LazyColumn(
            state = list,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (needsKey) item {
                Column(cardModifier().fillMaxWidth().padding(14.dp)) {
                    Text("Add your API key", color = th.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Dim("The agent uses your own ${if (settings.agentProvider == "anthropic") "Anthropic" else "OpenAI"} key. It's encrypted on this phone and never leaves it except to call the API.")
                    Spacer(Modifier.height(10.dp))
                    PillButton("Open agent settings", primary = true, onClick = onSettings)
                }
            }
            if (items.isEmpty()) item {
                Column {
                    Dim("I can read and operate pages in your tabs: summarize, search, fill in forms (I ask before submitting), compare things across tabs.")
                    Spacer(Modifier.height(10.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Summarize this page", "What are the key points?", "Find the cheapest option here", "Translate this page to English").forEach { s ->
                            PillButton(s, enabled = !busy && !needsKey) { agent.send(s) }
                        }
                    }
                }
            }
            items(items) { ChatRow(it) }
            if (busy) item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = th.accent, strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Dim("Working…")
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            val shape = RoundedCornerShape(22.dp)
            BasicTextField(
                value = input,
                onValueChange = { input = it },
                textStyle = TextStyle(color = th.text, fontSize = 15.sp),
                cursorBrush = SolidColor(th.accent),
                maxLines = 5,
                decorationBox = { inner ->
                    Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        if (input.isEmpty()) Text("Ask the agent…", color = th.textDim, fontSize = 15.sp, maxLines = 1)
                        inner()
                    }
                },
                modifier = Modifier.weight(1f).heightIn(min = 44.dp).clip(shape).background(th.omnibox).border(1.dp, th.border, shape),
            )
            Spacer(Modifier.width(6.dp))
            if (busy) IconBtn(Icons.Default.Stop, "Stop", tint = th.danger) { agent.stop() }
            else IconBtn(Icons.AutoMirrored.Filled.Send, "Send", tint = th.accent, enabled = input.isNotBlank()) {
                agent.send(input.trim())
                input = ""
            }
        }
    }
}

@Composable
private fun ChatRow(item: ChatItem) {
    val th = LocalTheme.current
    when (item) {
        is ChatItem.User -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Text(
                item.text, color = th.accentText, fontSize = 15.sp,
                modifier = Modifier.widthIn(max = 320.dp).clip(RoundedCornerShape(16.dp)).background(th.accent).padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        is ChatItem.Assistant -> SelectionContainer { Text(item.text, color = th.text, fontSize = 15.sp, lineHeight = 21.sp) }
        is ChatItem.Error -> Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Default.ErrorOutline, null, tint = th.danger, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(item.text, color = th.danger, fontSize = 14.sp, modifier = Modifier.weight(1f))
        }
        is ChatItem.Tool -> {
            var open by remember { mutableStateOf(false) }
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(th.card)
                    .clickable(enabled = item.result.isNotEmpty()) { open = !open }
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .animateContentSize()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    when (item.status) {
                        ChatItem.Status.Running -> CircularProgressIndicator(Modifier.size(14.dp), color = th.accent, strokeWidth = 2.dp)
                        ChatItem.Status.Done -> Icon(Icons.Default.CheckCircle, null, tint = th.success, modifier = Modifier.size(16.dp))
                        ChatItem.Status.Failed -> Icon(Icons.Default.ErrorOutline, null, tint = th.danger, modifier = Modifier.size(16.dp))
                        ChatItem.Status.Denied -> Icon(Icons.Default.Block, null, tint = th.warning, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Icon(Icons.Default.Build, null, tint = th.textDim, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(item.name, color = th.text, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    if (item.summary.isNotEmpty()) {
                        Spacer(Modifier.width(6.dp))
                        Text(item.summary, color = th.textDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    }
                }
                if (open) {
                    Spacer(Modifier.height(6.dp))
                    SelectionContainer {
                        Text(item.result.take(1500), color = th.textDim, fontSize = 12.sp, fontFamily = FontFamily.Monospace, lineHeight = 16.sp)
                    }
                }
            }
        }
    }
}
