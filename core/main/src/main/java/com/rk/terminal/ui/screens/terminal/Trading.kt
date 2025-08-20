package com.rk.terminal.ui.screens.terminal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rk.terminal.ui.activities.terminal.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.rk.terminal.llm.LlmProvider
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import com.rk.libcommons.application
import com.rk.settings.Settings

private data class TradingMessage(val role: String, val content: String)

@Composable
fun TradingView(mainActivityActivity: MainActivity) {
    val sessionId = mainActivityActivity.sessionBinder?.getService()?.currentSession?.value?.first ?: return

    // Trading chat session storage (separate folder)
    val tradingRoot = remember { File(application!!.filesDir, "trading").apply { mkdirs() } }
    val tradingSessions = remember { mutableStateOf(tradingRoot.listFiles()?.filter { it.isDirectory }?.map { it.name } ?: emptyList()) }
    val currentTradingId = remember(sessionId) { mutableStateOf("trading-$sessionId") }
    var showSessionManager by remember { mutableStateOf(false) }
    val newSessionName = remember { mutableStateOf("") }

    fun refreshTradingSessions() {
        tradingSessions.value = tradingRoot.listFiles()?.filter { it.isDirectory }?.map { it.name } ?: emptyList()
    }

    // Messages storage keyed by currentTradingId
    val messagesByChat = remember { mutableMapOf<String, MutableList<TradingMessage>>() }
    val messages = messagesByChat.getOrPut(currentTradingId.value) { mutableStateListOf() }

    // Inputs
    var currency by remember { mutableStateOf("") } // e.g., BTC, ETH, SOL
    var links by remember { mutableStateOf("") }     // newline or comma-separated URLs
    var notes by remember { mutableStateOf("") }     // chart/observations
    var prompt by remember { mutableStateOf("") }    // extra instruction

    val scope = rememberCoroutineScope()

    // Persistence
    val chatDir = remember(currentTradingId.value) { File(application!!.filesDir, "trading/${currentTradingId.value}").apply { mkdirs() } }
    val historyFile = remember(currentTradingId.value) { File(chatDir, "history.json") }
    val formFile = remember(currentTradingId.value) { File(chatDir, "form.json") }
    val responsesDir = remember(currentTradingId.value) { File(chatDir, "responses").apply { mkdirs() } }

    fun saveHistory() {
        runCatching {
            val arr = JSONArray()
            messages.forEach { m ->
                arr.put(JSONObject().put("role", m.role).put("content", m.content))
            }
            historyFile.writeText(arr.toString(2))
        }
    }

    fun saveForm() {
        runCatching {
            val obj = JSONObject()
                .put("currency", currency)
                .put("links", links)
                .put("notes", notes)
                .put("prompt", prompt)
            formFile.writeText(obj.toString(2))
        }
    }

    fun loadForm() {
        runCatching {
            if (formFile.exists()) {
                val obj = JSONObject(formFile.readText())
                currency = obj.optString("currency", "")
                links = obj.optString("links", "")
                notes = obj.optString("notes", "")
                prompt = obj.optString("prompt", "")
            }
        }
    }

    fun saveAssistantOutputToFile(content: String) {
        runCatching {
            if (content.isBlank()) return@runCatching
            val ts = System.currentTimeMillis()
            File(responsesDir, "assistant_${ts}.md").writeText(content)
        }
    }

    LaunchedEffect(currentTradingId.value) {
        messages.clear()
        runCatching {
            if (historyFile.exists()) {
                val txt = historyFile.readText()
                val arr = JSONArray(txt)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    messages.add(TradingMessage(o.optString("role"), o.optString("content")))
                }
            }
        }
        loadForm()
    }

    DisposableEffect(messages.size, currentTradingId.value) {
        onDispose { saveHistory() }
    }

    // Reuse core Agent for research/synthesis
    val agent = remember(currentTradingId.value) {
        AgentOrchestrator(
            context = mainActivityActivity,
            sessionId = currentTradingId.value,
            workingDirProvider = {
                val svc2 = mainActivityActivity.sessionBinder?.getService()
                svc2?.fileManagerWorkingDirBySession?.get(sessionId) ?: "/sdcard"
            }
        )
    }

    fun postAssistant(text: String) { messages.add(TradingMessage("assistant", text)) }

    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding().imePadding().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Header: session switch + hint
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(text = "Trading Research", style = MaterialTheme.typography.titleMedium)
            IconButton(onClick = { showSessionManager = true }) { Text("Sessions") }
        }

        // Inputs card
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth().heightIn(min = 260.dp)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = currency,
                    onValueChange = { currency = it.uppercase(); saveForm() },
                    singleLine = true,
                    label = { Text("Target digital currency (e.g., BTC, ETH)") },
                    placeholder = { Text("BTC") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = links,
                    onValueChange = { links = it; saveForm() },
                    singleLine = false,
                    minLines = 2,
                    label = { Text("Links to analyze (comma or newline-separated)") },
                    placeholder = { Text("https://tradingview.com/...\nhttps://binance.com/...\nhttps://coinmarketcap.com/...") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it; saveForm() },
                    singleLine = false,
                    minLines = 2,
                    label = { Text("Chart notes / timeframe / indicators / context") },
                    placeholder = { Text("4H downtrend, RSI divergence, key support 58k…") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it; saveForm() },
                    singleLine = false,
                    minLines = 2,
                    label = { Text("Additional instruction (optional)") },
                    placeholder = { Text("Focus on breakout strategies and risk management.") },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        // Infer currency from inputs if not explicitly set
                        val known = setOf("BTC","ETH","SOL","BNB","XRP","ADA","DOGE","TON","DOT","AVAX","SHIB","LINK","MATIC","LTC","BCH","ATOM","ETC","NEAR","APT","ARB","OP","SUI","PEPE","WIF")
                        var cur = currency.trim().ifBlank { "" }
                        if (cur.isBlank()) {
                            val text = (links + "\n" + notes + "\n" + prompt).uppercase()
                            cur = known.firstOrNull { t -> text.contains(" "+t+" ") || text.startsWith(t+" ") || text.endsWith(" "+t) || text.contains("/"+t+"/") || text.contains("#"+t) } ?: ""
                            if (cur.isNotBlank()) currency = cur
                        }
                        val urlList = links.split('\n', ',', ';').map { it.trim() }.filter { it.isNotBlank() }
                        val extra = prompt.trim()
                        val preamble = "You are a crypto trading research assistant. Analyze the provided sources and notes and propose a targeted trading plan specifically for the selected currency."
                        val instruction = buildString {
                            appendLine(preamble)
                            if (cur.isNotBlank()) appendLine("Target currency: $cur")
                            if (urlList.isNotEmpty()) appendLine("Links to fetch and analyze:\n" + urlList.joinToString("\n"))
                            if (notes.isNotBlank()) appendLine("Chart/Context notes: ${notes}")
                            if (extra.isNotBlank()) appendLine("Additional instruction: ${extra}")
                            appendLine()
                            appendLine("Deliverables:")
                            appendLine("- Market summary for $cur with cited sources")
                            appendLine("- Short-term strategy (entry, invalidation, targets, timeframe)")
                            appendLine("- Risk management (position sizing, stop criteria)")
                            appendLine("- Scenario analysis (bull/bear) with triggers")
                            appendLine("- Clear action checklist")
                        }

                        messages.add(TradingMessage("user", instruction))
                        messages.add(TradingMessage("assistant", "Researching…"))
                        saveHistory()

                        scope.launch(Dispatchers.IO) {
                            try {
                                // Prime observations with links to bias the agent's search
                                val goal = "Trading research for ${if (cur.isBlank()) "crypto" else cur}"
                                agent.generatePlan(goal)
                                // Use think-and-act with explicit instruction to fetch and analyze the provided links
                                val res = agent.thinkAndAct(
                                    "Research $cur using documentation and web pages from these links: ${urlList.joinToString(", ")}. Context: ${notes}. Produce a concise, actionable trading plan with citations to the fetched pages."
                                ) { status ->
                                    scope.launch(Dispatchers.Main) { postAssistant(status); saveHistory() }
                                }
                                if (!res.answer.isNullOrBlank()) {
                                    scope.launch(Dispatchers.Main) {
                                        postAssistant(res.answer)
                                        saveHistory()
                                        saveAssistantOutputToFile(res.answer)
                                    }
                                }

                                // As a robust fallback, ask LLM directly with links embedded; agent will curl when needed
                                val answer = buildString {
                                    appendLine("Please synthesize a trading strategy for $cur from the given links and notes.")
                                    appendLine("Links:\n" + (links.ifBlank { "(none)" }))
                                    appendLine("Notes:\n" + (notes.ifBlank { "(none)" }))
                                }
                                LlmProvider.current().generate(
                                    listOf(
                                        com.rk.terminal.llm.LlmMessage("system", "You are a disciplined crypto trading strategist. Prioritize risk management, clarity, and citations to the given URLs. Do not give financial advice; present as research and scenarios."),
                                        com.rk.terminal.llm.LlmMessage("user", answer)
                                    )
                                ).collect { token ->
                                    scope.launch(Dispatchers.Main) {
                                        val lastIndex = messages.indexOfLast { it.role == "assistant" }
                                        if (lastIndex != -1) {
                                            val curMsg = messages[lastIndex]
                                            val next = if (curMsg.content == "Researching…") token else curMsg.content + token
                                            messages[lastIndex] = curMsg.copy(content = next)
                                            saveHistory()
                                        }
                                    }
                                }
                                // After stream completes, persist final assistant message to a file
                                scope.launch(Dispatchers.Main) {
                                    val final = messages.lastOrNull { it.role == "assistant" }?.content ?: ""
                                    if (final.isNotBlank() && final != "Researching…") {
                                        saveAssistantOutputToFile(final)
                                    }
                                }
                            } catch (e: Exception) {
                                scope.launch(Dispatchers.Main) { postAssistant("Error: ${e.message}"); saveHistory() }
                            }
                        }
                    }) { Text("Research & Plan") }
                }
            }
        }

        // Messages
        Card(modifier = Modifier.fillMaxWidth().weight(1f), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            LazyColumn(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(messages) { msg ->
                    val isUser = msg.role == "user"
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = if (isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = if (isUser) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(if (isUser) "You" else "Assistant", style = MaterialTheme.typography.labelSmall)
                            Text(msg.content)
                        }
                    }
                }
            }
        }

        // Session manager dialog
        if (showSessionManager) {
            AlertDialog(
                onDismissRequest = { showSessionManager = false },
                title = { Text("Trading Sessions") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val sessions = tradingSessions.value
                        if (sessions.isEmpty()) {
                            Text("No trading sessions yet.")
                        } else {
                            LazyColumn(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                                items(sessions) { cid ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                currentTradingId.value = cid
                                                showSessionManager = false
                                            }
                                            .padding(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        val isCurrent = cid == currentTradingId.value
                                        Text(
                                            text = if (isCurrent) "$cid (current)" else cid,
                                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(onClick = {
                                            runCatching { File(tradingRoot, cid).deleteRecursively() }
                                            refreshTradingSessions()
                                            if (currentTradingId.value == cid) {
                                                currentTradingId.value = tradingSessions.value.firstOrNull() ?: "trading-$sessionId"
                                            }
                                        }) { Text("Delete") }
                                    }
                                }
                            }
                        }
                        OutlinedTextField(
                            value = newSessionName.value,
                            onValueChange = { newSessionName.value = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            placeholder = { Text("New trading session name…") }
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val name = newSessionName.value.trim().ifBlank { "trading-${System.currentTimeMillis()}" }
                        File(tradingRoot, name).mkdirs()
                        refreshTradingSessions()
                        currentTradingId.value = name
                        newSessionName.value = ""
                        showSessionManager = false
                    }) { Text("Create / Switch") }
                },
                dismissButton = { TextButton(onClick = { showSessionManager = false }) { Text("Close") } }
            )
        }
    }
}

