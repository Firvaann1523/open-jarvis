package com.openjarvis.ui.chat

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.openjarvis.ui.OverlayService
import com.openjarvis.ui.components.JarvisOrb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.openjarvis.agent.AgentCore
import com.openjarvis.agent.CommandRouter
import com.openjarvis.agent.AliasStore
import com.openjarvis.agent.MessagingAssistant
import com.openjarvis.agent.ProductivityAssistant
import com.openjarvis.voice.VoiceInput
import com.openjarvis.graphify.GraphifyRepository
import com.openjarvis.agent.AgentState
import com.openjarvis.llm.UniversalAdapter
import com.openjarvis.settings.AppSettings
import com.openjarvis.ui.theme.VoidColor
import com.openjarvis.voice.VoiceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ChatMessage(val text: String, val fromUser: Boolean)

private const val SYSTEM_PROMPT =
    "Eres Jarvis, un asistente personal amable, claro y conciso. Responde siempre en español."

@Composable
fun ChatScreen(
    agentCore: AgentCore,
    voiceManager: VoiceManager,
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    val settings = remember { AppSettings(ctx) }
    val scope = rememberCoroutineScope()
    var convId by remember { mutableStateOf(ChatStore.openLatest(ctx)) }
    val greeting = ChatMessage(
        "¡Hola! Soy Jarvis. Puedes charlar conmigo o pedirme cosas como \"abre WhatsApp\", \"pon una alarma a las 7\" o \"enciende la linterna\".",
        false
    )
    val messages = remember(convId) {
        mutableStateListOf<ChatMessage>().apply {
            val saved = ChatStore.messages(ctx, convId)
            if (saved.isEmpty()) add(greeting) else addAll(saved)
        }
    }
    var showHistory by remember { mutableStateOf(false) }
    fun addMsg(m: ChatMessage) {
        messages.add(m)
        ChatStore.append(ctx, convId, m)
    }
    var input by remember { mutableStateOf("") }
    var commandMode by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var pendingCommand by remember { mutableStateOf(false) }
    var sawRunning by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val agentState by agentCore.state.collectAsState()
    val voiceState by voiceManager.state.collectAsState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    fun say(text: String) {
        if (settings.voiceEnabled && settings.speakResults) voiceManager.speak(text)
    }

    fun send(raw: String) {
        val t = raw.trim()
        if (t.isEmpty() || busy) return
        addMsg(ChatMessage(t, true))
        input = ""
        busy = true
        scope.launch {
            // 0) apodos y atajos («el vengador más fuerte» = «mamá»)
            val processed = AliasStore.process(ctx, t)
            if (processed.reply != null) {
                addMsg(ChatMessage(processed.reply, false))
                say(processed.reply)
                busy = false
                return@launch
            }
            val cmd = processed.text
            // 1) calendario y correo
            val prod = try {
                ProductivityAssistant.handle(ctx, cmd)
            } catch (e: Exception) {
                CommandRouter.Outcome("⚠ Error: ${e.message ?: e.javaClass.simpleName}", false)
            }
            if (prod != null) {
                addMsg(ChatMessage((if (prod.success || prod.message.startsWith("⚠")) "" else "⚠ ") + prod.message, false))
                say(prod.message)
                try { GraphifyRepository(ctx).logTask(t, prod.message, "productividad") } catch (e: Exception) {}
                busy = false
                return@launch
            }
            // 2) comandos directos del sistema (apps, alarmas, llamadas, música...)
            val routed = try { CommandRouter.tryHandle(ctx, cmd) } catch (e: Exception) { null }
            if (routed != null) {
                addMsg(ChatMessage((if (routed.success) "" else "⚠ ") + routed.message, false))
                say(routed.message)
                try { GraphifyRepository(ctx).logTask(t, routed.message, "comando") } catch (e: Exception) {}
                busy = false
                return@launch
            }
            // 2) mensajes de WhatsApp / Instagram / etc.
            val msg = try {
                MessagingAssistant.handle(ctx, cmd)
            } catch (e: Exception) {
                CommandRouter.Outcome("Error de mensajería: ${e.message ?: e.javaClass.simpleName}", false)
            }
            if (msg != null) {
                addMsg(ChatMessage((if (msg.success || msg.message.startsWith("⚠")) "" else "⚠ ") + msg.message, false))
                say(msg.message)
                try { GraphifyRepository(ctx).logTask(t, msg.message, "mensajes") } catch (e: Exception) {}
                busy = false
                return@launch
            }
            // 3) agente con accesibilidad (modo Comando) o charla con memoria
            if (commandMode) {
                if (!AppSettings.isAccessibilityOn(ctx)) {
                    addMsg(ChatMessage("⚠ Para controlar apps por dentro activa el servicio de accesibilidad en Ajustes → Permisos. (Abrir apps, alarmas, linterna y mensajes funcionan sin él.)", false))
                    busy = false
                    return@launch
                }
                sawRunning = false
                pendingCommand = true
                agentCore.executeTask(cmd)
            } else {
                val turns = messages
                    .filter { !it.text.startsWith("⚠") && it != greeting }
                    .takeLast(24)
                    .map { (if (it.fromUser) "user" else "assistant") to it.text }
                val reply = withContext(Dispatchers.IO) {
                    try {
                        UniversalAdapter(ctx).chat(SYSTEM_PROMPT, turns)
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
                val out = reply.getOrNull()
                if (out != null) {
                    addMsg(ChatMessage(out.trim(), false))
                    say(out)
                } else {
                    addMsg(
                        ChatMessage(
                            "⚠ No pude responder: ${reply.exceptionOrNull()?.message ?: "error"}. Revisa tu proveedor, modelo y clave API en Ajustes.",
                            false
                        )
                    )
                }
                busy = false
            }
        }
    }

    LaunchedEffect(agentState) {
        if (!pendingCommand) return@LaunchedEffect
        when (val s = agentState) {
            is AgentState.Running -> sawRunning = true
            is AgentState.Done -> if (sawRunning) {
                addMsg(ChatMessage("Listo ✓", false))
                say("Listo")
                pendingCommand = false
                busy = false
            }
            is AgentState.Error -> if (sawRunning) {
                addMsg(ChatMessage("⚠ Error: ${s.message}", false))
                pendingCommand = false
                busy = false
            }
            else -> {}
        }
    }

    LaunchedEffect(pendingCommand) {
        if (pendingCommand) {
            delay(60000)
            if (pendingCommand) {
                addMsg(ChatMessage("El comando tardó demasiado. Inténtalo de nuevo.", false))
                pendingCommand = false
                busy = false
            }
        }
    }

    val voiceInput = remember { VoiceInput(ctx) }
    var listening by remember { mutableStateOf(false) }
    var transcribing by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { voiceInput.cancel() } }

    val startVoice: () -> Unit = {
        OverlayService.instance?.pauseWake(25000)
        listening = true
        transcribing = false
        voiceInput.start(object : VoiceInput.Callback {
            override fun onListening() { listening = true; transcribing = false }
            override fun onTranscribing() { listening = false; transcribing = true }
            override fun onResult(text: String) {
                listening = false
                transcribing = false
                send(text)
            }
            override fun onError(message: String) {
                listening = false
                transcribing = false
                addMsg(ChatMessage("⚠ $message", false))
            }
        })
    }

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startVoice()
        else addMsg(ChatMessage("⚠ Necesito el permiso del micrófono para escucharte.", false))
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(VoidColor.Void950, Color(0xFF0E1124))))
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            JarvisOrb(size = 36.dp, active = busy)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Jarvis", color = VoidColor.TextPrimary, fontSize = 22.sp)
                Text(
                    if (busy) "pensando..." else "en línea",
                    color = VoidColor.TextSecondary,
                    fontSize = 11.sp
                )
            }
            ModeChip("Charla", !commandMode) { commandMode = false }
            Spacer(Modifier.width(8.dp))
            ModeChip("Comando", commandMode) { commandMode = true }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ModeChip(if (showHistory) "Volver al chat" else "Historial", showHistory) { showHistory = !showHistory }
            ModeChip("＋ Nuevo", false) {
                convId = ChatStore.create(ctx)
                showHistory = false
            }
        }
        Spacer(Modifier.height(6.dp))
        if (showHistory) {
            HistoryPanel(
                ctx = ctx,
                onOpen = { id ->
                    convId = id
                    showHistory = false
                },
                onDeleted = { id -> if (id == convId) convId = ChatStore.openLatest(ctx) },
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp)
            )
        } else {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(messages) { m -> Bubble(m) }
            if (listening || transcribing) {
                item {
                    Text(
                        if (listening) "🎙 Te escucho… toca el micrófono para enviar" else "Transcribiendo…",
                        color = VoidColor.Cyan,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(start = 8.dp, top = 4.dp)
                    )
                }
            }
            if (busy) {
                item {
                    val step = (agentState as? AgentState.Running)?.step
                    Text(
                        if (pendingCommand && step != null) step else "Jarvis está pensando...",
                        color = VoidColor.TextDisabled,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(start = 8.dp, top = 4.dp)
                    )
                }
            }
        }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = {
                if (listening) {
                    voiceInput.stop()
                } else if (!transcribing) {
                    val ok = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                    if (ok) startVoice() else micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }) {
                Icon(
                    Icons.Filled.Mic,
                    contentDescription = "Hablar",
                    tint = if (listening) VoidColor.Red else VoidColor.Violet
                )
            }
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                placeholder = {
                    Text(
                        if (commandMode) "Ej.: abre Chrome y busca el clima" else "Escribe un mensaje...",
                        color = VoidColor.TextDisabled
                    )
                },
                shape = RoundedCornerShape(20.dp),
                maxLines = 4,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = VoidColor.TextPrimary,
                    unfocusedTextColor = VoidColor.TextPrimary,
                    focusedBorderColor = VoidColor.Violet,
                    unfocusedBorderColor = VoidColor.BorderSubtle,
                    cursorColor = VoidColor.Violet
                )
            )
            IconButton(onClick = { send(input) }, enabled = !busy) {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = "Enviar",
                    tint = if (busy) VoidColor.TextDisabled else VoidColor.Violet
                )
            }
        }
    }
}

@Composable
private fun ModeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) VoidColor.Violet else VoidColor.Void800)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp)
    ) {
        Text(
            label,
            color = if (selected) VoidColor.TextPrimary else VoidColor.TextSecondary,
            fontSize = 13.sp
        )
    }
}

@Composable
private fun Bubble(m: ChatMessage) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (m.fromUser) Arrangement.End else Arrangement.Start
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 300.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(
                    if (m.fromUser) Brush.linearGradient(listOf(VoidColor.Violet, VoidColor.VioletDim))
                    else Brush.linearGradient(listOf(VoidColor.Void800, VoidColor.Void700))
                )
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Text(m.text, color = VoidColor.TextPrimary, fontSize = 15.sp)
        }
    }
}


@Composable
private fun HistoryPanel(
    ctx: android.content.Context,
    onOpen: (String) -> Unit,
    onDeleted: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var list by remember { mutableStateOf(ChatStore.load(ctx).sortedByDescending { it.updatedAt }) }
    val fmt = remember { java.text.SimpleDateFormat("d MMM, HH:mm", java.util.Locale("es")) }
    if (list.isEmpty()) {
        Text("Aún no hay conversaciones guardadas.", color = VoidColor.TextSecondary, fontSize = 14.sp, modifier = modifier)
        return
    }
    LazyColumn(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(list, key = { it.id }) { c ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(VoidColor.Void800)
                    .clickable { onOpen(c.id) }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(c.title, color = VoidColor.TextPrimary, fontSize = 15.sp, maxLines = 1)
                    Text(
                        "${fmt.format(java.util.Date(c.updatedAt))} · ${c.messages.size} mensajes",
                        color = VoidColor.TextDisabled,
                        fontSize = 11.sp
                    )
                }
                Text(
                    "✕",
                    color = VoidColor.TextSecondary,
                    fontSize = 18.sp,
                    modifier = Modifier
                        .clickable {
                            ChatStore.delete(ctx, c.id)
                            list = list.filter { it.id != c.id }
                            onDeleted(c.id)
                        }
                        .padding(8.dp)
                )
            }
        }
    }
}
