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
    val messages = remember {
        mutableStateListOf(
            ChatMessage(
                "¡Hola! Soy Jarvis. En modo Charla conversamos; en modo Comando controlo tu teléfono (por ejemplo: \"abre WhatsApp\").",
                false
            )
        )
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
        messages.add(ChatMessage(t, true))
        input = ""
        busy = true
        if (commandMode) {
            if (!AppSettings.isAccessibilityOn(ctx)) {
                messages.add(ChatMessage("Para ejecutar comandos activa el servicio de accesibilidad en Ajustes → Permisos.", false))
                busy = false
                return
            }
            sawRunning = false
            pendingCommand = true
            agentCore.executeTask(t)
        } else {
            scope.launch {
                val history = messages.takeLast(10).joinToString("\n") {
                    (if (it.fromUser) "Usuario: " else "Jarvis: ") + it.text
                }
                val reply = withContext(Dispatchers.IO) {
                    try {
                        UniversalAdapter(ctx).complete(SYSTEM_PROMPT, "$history\nJarvis:")
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
                val out = reply.getOrNull()
                if (out != null) {
                    messages.add(ChatMessage(out.trim(), false))
                    say(out)
                } else {
                    messages.add(
                        ChatMessage(
                            "No pude responder: ${reply.exceptionOrNull()?.message ?: "error"}. Revisa tu proveedor y tu clave API en Ajustes.",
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
                messages.add(ChatMessage("Listo ✓", false))
                say("Listo")
                pendingCommand = false
                busy = false
            }
            is AgentState.Error -> if (sawRunning) {
                messages.add(ChatMessage("Error: ${s.message}", false))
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
                messages.add(ChatMessage("El comando tardó demasiado. Inténtalo de nuevo.", false))
                pendingCommand = false
                busy = false
            }
        }
    }

    val startVoice: () -> Unit = {
        if (!settings.voiceEnabled) {
            messages.add(ChatMessage("Activa el asistente de voz en Ajustes → Voz para usar el micrófono.", false))
        } else {
            OverlayService.instance?.pauseWake(15000)
            voiceManager.startListening()
        }
    }

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startVoice()
        else messages.add(ChatMessage("Necesito el permiso del micrófono para escucharte.", false))
    }

    LaunchedEffect(voiceState) {
        when (val v = voiceState) {
            is VoiceManager.VoiceState.Result -> {
                voiceManager.resetState()
                send(v.text)
            }
            is VoiceManager.VoiceState.Error -> {
                messages.add(ChatMessage("Voz: ${v.message}", false))
                voiceManager.resetState()
            }
            else -> {}
        }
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

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(messages) { m -> Bubble(m) }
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

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = {
                val ok = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                if (ok) startVoice() else micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }) {
                Icon(
                    Icons.Filled.Mic,
                    contentDescription = "Hablar",
                    tint = if (voiceState is VoiceManager.VoiceState.Recording) VoidColor.Red else VoidColor.Violet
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
