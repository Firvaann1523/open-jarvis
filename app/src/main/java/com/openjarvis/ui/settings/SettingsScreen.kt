package com.openjarvis.ui.settings

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openjarvis.llm.UniversalAdapter
import kotlinx.coroutines.delay
import com.openjarvis.ui.OverlayService
import com.openjarvis.voice.AndroidTTSEngine
import com.openjarvis.llm.ModelFetcher
import kotlinx.coroutines.launch
import com.openjarvis.ui.theme.VoidColor

@Composable
fun SettingsScreen(
    onNavigateBack: () -> Unit,
    onSaveProvider: (String, String, String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val store = remember { com.openjarvis.settings.AppSettings(ctx) }
    var refresh by remember { mutableStateOf(0) }
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) refresh++
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    val a11yOn = remember(refresh) { com.openjarvis.settings.AppSettings.isAccessibilityOn(ctx) }
    val overlayOn = remember(refresh) { com.openjarvis.settings.AppSettings.isOverlayOn(ctx) }
    val micOn = remember(refresh) {
        androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    val notifOn = remember(refresh) { com.openjarvis.messaging.MessageNotifListener.isEnabled(ctx) }
    val contactsOn = remember(refresh) {
        androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.READ_CONTACTS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    val contactsLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { refresh++ }
    val calendarOn = remember(refresh) {
        androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.READ_CALENDAR) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED &&
            androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.WRITE_CALENDAR) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    val callOn = remember(refresh) {
        androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.CALL_PHONE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    val calendarLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { refresh++ }
    val callLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { refresh++ }
    val micLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { refresh++ }
    var selectedProvider by remember { mutableStateOf(store.provider) }
    var baseUrl by remember { mutableStateOf(store.baseUrlFor(store.provider)) }
    var apiKey by remember { mutableStateOf(store.apiKeyFor(store.provider)) }
    var model by remember { mutableStateOf(store.modelFor(store.provider)) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelsMsg by remember { mutableStateOf("") }
    var showModels by remember { mutableStateOf(false) }
    var loadingModels by remember { mutableStateOf(false) }
    val uiScope = rememberCoroutineScope()
    var islandOn by remember { mutableStateOf(store.islandEnabled) }
    var wakeOn by remember { mutableStateOf(store.wakeWordEnabled) }
    var pitch by remember { mutableStateOf(store.voicePitch) }
    var voiceLabel by remember { mutableStateOf(store.voiceName.ifBlank { "Automática" }) }
    var premiumVoice by remember { mutableStateOf(store.premiumVoice) }
    val previewTts = remember {
        AndroidTTSEngine(ctx).also { e -> e.onError = { m -> voiceLabel = "Error de voz: $m" } }
    }
    DisposableEffect(Unit) { onDispose { previewTts.release() } }

    fun loadModels() {
        if (loadingModels) return
        loadingModels = true
        modelsMsg = "Conectando…"
        val p = selectedProvider
        val u = baseUrl
        val k = apiKey
        val current = model
        uiScope.launch {
            val r = ModelFetcher.fetch(p, u, k)
            val list = r.getOrNull() ?: emptyList()
            if (list.isNotEmpty()) models = list
            modelsMsg = "Probando qué modelo acepta tu clave…"
            val res = ModelFetcher.autoSelect(p, u, k, list, current)
            loadingModels = false
            when (res) {
                is ModelFetcher.AutoResult.Working -> {
                    model = res.model
                    modelsMsg = if (res.model == current) {
                        "✓ Conectado — «${res.model}» funciona con tu clave" + if (list.isNotEmpty()) " (${list.size} modelos)" else ""
                    } else {
                        "✓ Conectado. Tu clave puede usar «${res.model}», lo elegí automáticamente" +
                            (if (current.isNotBlank()) " (antes: «$current»)" else "")
                    }
                }
                is ModelFetcher.AutoResult.Failed -> modelsMsg = "⚠ ${res.message}"
            }
        }
    }
    LaunchedEffect(selectedProvider, apiKey, baseUrl) {
        models = emptyList()
        val ready = when (selectedProvider) {
            "Ollama (Local)", "Custom" -> baseUrl.isNotBlank()
            "OpenRouter" -> true
            else -> apiKey.length >= 10
        }
        if (ready) {
            delay(900)
            loadModels()
        }
    }
    var showBaseUrlField by remember { mutableStateOf(false) }
    var showProvidersDropdown by remember { mutableStateOf(false) }
    var showPassword by remember { mutableStateOf(false) }
    var lastSaved by remember { mutableStateOf(0L) }
    var savedVisible by remember { mutableStateOf(false) }
    var voiceEnabled by remember { mutableStateOf(store.voiceEnabled) }
    var speakResults by remember { mutableStateOf(store.speakResults) }
    var speechRate by remember { mutableStateOf(1.05f) }
    var sttMode by remember { mutableStateOf(if (store.sttModeName == "AUTO_VAD") "Auto (VAD)" else "Push to Talk") }
    
    LaunchedEffect(selectedProvider) {
        showBaseUrlField = selectedProvider == "Custom" || selectedProvider == "Ollama (Local)"
    }
    LaunchedEffect(selectedProvider, baseUrl, apiKey, model) {
        store.saveProvider(selectedProvider, baseUrl, apiKey, model)
    }
    LaunchedEffect(voiceEnabled, speakResults, sttMode) {
        store.voiceEnabled = voiceEnabled
        store.speakResults = speakResults
        store.sttModeName = if (sttMode == "Push to Talk") "PUSH_TO_TALK" else "AUTO_VAD"
    }
    
    val scrollState = rememberScrollState()
    
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(VoidColor.Void950)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            SettingsHeader(onNavigateBack = onNavigateBack)
            
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 24.dp, vertical = 16.dp)
            ) {
                SectionLabel("PROVEEDOR DE IA")
                
                Spacer(modifier = Modifier.height(12.dp))
                
                ProviderSelectorCard(
                    selectedProvider = selectedProvider,
                    isExpanded = showProvidersDropdown,
                    onToggle = { showProvidersDropdown = !showProvidersDropdown },
                    onSelect = { provider ->
                        selectedProvider = provider
                        apiKey = store.apiKeyFor(provider)
                        model = store.modelFor(provider)
                        baseUrl = store.baseUrlFor(provider)
                        showProvidersDropdown = false
                    }
                )
                
                Spacer(modifier = Modifier.height(16.dp))
                
                FloatingLabelTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = "URL base",
                    isFocused = showBaseUrlField,
                    visible = showBaseUrlField
                )
                
                FloatingLabelTextField(
                    value = apiKey,
                    onValueChange = { v ->
                        apiKey = v.trim()
                        ModelFetcher.detectProvider(v.trim())?.let { p ->
                            if (p != selectedProvider) {
                                selectedProvider = p
                                model = store.modelFor(p)
                                baseUrl = store.baseUrlFor(p)
                            }
                        }
                    },
                    label = "Clave API",
                    isFocused = false,
                    isPassword = !showPassword,
                    onTogglePassword = { showPassword = !showPassword }
                )
                
                FloatingLabelTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = "Modelo",
                    isFocused = false
                )
                
                TextButton(onClick = {
                    val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    val clip = cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
                    if (clip.isBlank()) {
                        modelsMsg = "El portapapeles está vacío. Copia tu clave API primero."
                    } else {
                        apiKey = clip
                        ModelFetcher.detectProvider(clip)?.let { p ->
                            if (p != selectedProvider) {
                                selectedProvider = p
                                model = store.modelFor(p)
                                baseUrl = store.baseUrlFor(p)
                            }
                        }
                    }
                }) {
                    Text("Pegar clave y conectar automáticamente", color = VoidColor.Cyan)
                }
                
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { loadModels() }) {
                        Text(if (loadingModels) "Buscando..." else "Cargar modelos", color = VoidColor.Violet)
                    }
                    Box {
                        TextButton(
                            onClick = { if (models.isNotEmpty()) showModels = true },
                            enabled = models.isNotEmpty()
                        ) {
                            Text("Elegir de la lista (${models.size}) ▾", color = VoidColor.Cyan)
                        }
                        DropdownMenu(expanded = showModels, onDismissRequest = { showModels = false }) {
                            models.forEach { m ->
                                DropdownMenuItem(
                                    text = { Text(m) },
                                    onClick = {
                                        model = m
                                        showModels = false
                                    }
                                )
                            }
                        }
                    }
                }
                if (modelsMsg.isNotEmpty()) {
                    Text(modelsMsg, color = VoidColor.TextSecondary, fontSize = 11.sp)
                }
                
                Text(
                    text = "Funciona con cualquier API compatible con OpenAI",
                    style = TextStyle(
                        fontFamily = FontFamily.Default,
                        fontWeight = FontWeight(400),
                        fontSize = 11.sp,
                        color = VoidColor.TextDisabled
                    )
                )
                
                Spacer(modifier = Modifier.height(24.dp))
                
                TestConnectionButton(
                    provider = selectedProvider,
                    apiKey = apiKey,
                    baseUrl = baseUrl,
                    model = model,
                    onSave = { name, url, key, mdl ->
                        store.saveProvider(name, url, key, mdl)
                        onSaveProvider(name, url, key, mdl)
                        lastSaved = System.currentTimeMillis()
                        savedVisible = true
                    }
                )
                
                Spacer(modifier = Modifier.height(32.dp))
                
                SectionLabel("VOZ")
                
                Spacer(modifier = Modifier.height(12.dp))
                
                SettingsToggleRow(
                    title = "Asistente de voz",
                    subtitle = "Pulsar para hablar · Compatible con VAD",
                    enabled = voiceEnabled,
                    onToggle = { voiceEnabled = !voiceEnabled }
                )
                
                if (voiceEnabled) {
                    Spacer(modifier = Modifier.height(8.dp))
                    
                    SettingsToggleRow(
                        title = "Leer resultados",
                        subtitle = "Jarvis lee los resultados en voz alta",
                        enabled = speakResults,
                        onToggle = { speakResults = !speakResults }
                    )
                    
                    Spacer(modifier = Modifier.height(8.dp))
                    
                    // STT Mode selector
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = VoidColor.Void900,
                        border = BorderStroke(1.dp, VoidColor.BorderSubtle)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { 
                                    sttMode = if (sttMode == "Push to Talk") "Auto (VAD)" else "Push to Talk"
                                }
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Modo de dictado",
                                    style = TextStyle(
                                        fontFamily = FontFamily.Default,
                                        fontWeight = FontWeight(500),
                                        fontSize = 14.sp,
                                        color = VoidColor.TextPrimary
                                    )
                                )
                                Text(
                                    text = if (sttMode == "Push to Talk") 
                                        "Mantén el micrófono para grabar, suelta para enviar" 
                                    else 
                                        "Toca para grabar, se envía solo al detectar silencio",
                                    style = TextStyle(
                                        fontFamily = FontFamily.Default,
                                        fontWeight = FontWeight(400),
                                        fontSize = 11.sp,
                                        color = VoidColor.TextDisabled
                                    )
                                )
                            }
                            Text(
                                text = if (sttMode == "Push to Talk") "Pulsar para hablar" else "Automático (VAD)",
                                style = TextStyle(
                                    fontFamily = FontFamily.Default,
                                    fontWeight = FontWeight(500),
                                    fontSize = 12.sp,
                                    color = VoidColor.Violet
                                )
                            )
                        }
                    }
                    
                    Spacer(modifier = Modifier.height(8.dp))
                    
                    // Model status
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = VoidColor.Void800,
                        border = BorderStroke(1.dp, VoidColor.BorderSubtle)
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Mic,
                                contentDescription = null,
                                tint = VoidColor.Green,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Reconocimiento de voz",
                                    style = TextStyle(
                                        fontFamily = FontFamily.Default,
                                        fontWeight = FontWeight(500),
                                        fontSize = 14.sp,
                                        color = VoidColor.TextPrimary
                                    )
                                )
                                Text(
                                    text = "Google Speech · En línea",
                                    style = TextStyle(
                                        fontFamily = FontFamily.Default,
                                        fontWeight = FontWeight(400),
                                        fontSize = 11.sp,
                                        color = VoidColor.TextDisabled
                                    )
                                )
                            }
                            Text(
                                text = "Listo",
                                style = TextStyle(
                                    fontFamily = FontFamily.Default,
                                    fontWeight = FontWeight(500),
                                    fontSize = 12.sp,
                                    color = VoidColor.Green
                                )
                            )
                        }
                    }
                }
                
                Spacer(modifier = Modifier.height(32.dp))
                
                SectionLabel("APODOS Y ATAJOS")
                
                Spacer(modifier = Modifier.height(8.dp))
                
                Text(
                    "Enséñale frases: cuando digas lo primero, Jarvis entenderá lo segundo. Ej.: «el vengador más fuerte» = «mamá». También puedes decirle: «cuando diga el vengador más fuerte me refiero a mamá».",
                    color = VoidColor.TextSecondary,
                    fontSize = 11.sp
                )
                var aliases by remember { mutableStateOf(com.openjarvis.agent.AliasStore.all(ctx)) }
                var aliasFrom by remember { mutableStateOf("") }
                var aliasTo by remember { mutableStateOf("") }
                aliases.forEach { (k, v) ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("«$k» → «$v»", color = VoidColor.TextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Text(
                            "✕",
                            color = VoidColor.TextSecondary,
                            fontSize = 18.sp,
                            modifier = Modifier
                                .clickable {
                                    com.openjarvis.agent.AliasStore.remove(ctx, k)
                                    aliases = com.openjarvis.agent.AliasStore.all(ctx)
                                }
                                .padding(8.dp)
                        )
                    }
                }
                OutlinedTextField(
                    value = aliasFrom,
                    onValueChange = { aliasFrom = it },
                    label = { Text("Cuando diga…") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = VoidColor.TextPrimary,
                        unfocusedTextColor = VoidColor.TextPrimary,
                        focusedBorderColor = VoidColor.Violet,
                        unfocusedBorderColor = VoidColor.BorderSubtle
                    )
                )
                OutlinedTextField(
                    value = aliasTo,
                    onValueChange = { aliasTo = it },
                    label = { Text("Quiero decir…") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = VoidColor.TextPrimary,
                        unfocusedTextColor = VoidColor.TextPrimary,
                        focusedBorderColor = VoidColor.Violet,
                        unfocusedBorderColor = VoidColor.BorderSubtle
                    )
                )
                TextButton(onClick = {
                    if (aliasFrom.isNotBlank() && aliasTo.isNotBlank()) {
                        com.openjarvis.agent.AliasStore.add(ctx, aliasFrom, aliasTo)
                        aliases = com.openjarvis.agent.AliasStore.all(ctx)
                        aliasFrom = ""
                        aliasTo = ""
                    }
                }) { Text("Agregar atajo", color = VoidColor.Violet) }
                
                var musicLabel by remember {
                    mutableStateOf(
                        com.openjarvis.agent.MediaCommands.installedMusicApps(ctx)
                            .firstOrNull { it.pkg == store.musicApp }?.label ?: "Automática"
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("App de música: $musicLabel", color = VoidColor.TextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        val apps = com.openjarvis.agent.MediaCommands.installedMusicApps(ctx)
                        if (apps.isEmpty()) {
                            musicLabel = "ninguna instalada"
                        } else {
                            val idx = apps.indexOfFirst { it.pkg == store.musicApp }
                            if (idx + 1 >= apps.size) {
                                store.musicApp = ""
                                musicLabel = "Automática"
                            } else {
                                store.musicApp = apps[idx + 1].pkg
                                musicLabel = apps[idx + 1].label
                            }
                        }
                    }) { Text("Cambiar", color = VoidColor.Violet) }
                }
                
                Spacer(modifier = Modifier.height(32.dp))
                
                SectionLabel("ISLA Y ACTIVACIÓN POR VOZ")
                
                Spacer(modifier = Modifier.height(12.dp))
                
                SettingsToggleRow(
                    title = "Isla flotante",
                    subtitle = "Acceso rápido a Jarvis sobre cualquier app",
                    enabled = islandOn,
                    onToggle = {
                        if (!islandOn) {
                            if (!overlayOn) {
                                ctx.startActivity(
                                    android.content.Intent(
                                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        android.net.Uri.parse("package:${ctx.packageName}")
                                    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            } else {
                                islandOn = true
                                store.islandEnabled = true
                                OverlayService.refresh(ctx)
                            }
                        } else {
                            islandOn = false
                            store.islandEnabled = false
                            OverlayService.refresh(ctx)
                        }
                    }
                )
                
                Spacer(modifier = Modifier.height(8.dp))
                
                SettingsToggleRow(
                    title = "Activar diciendo «Jarvis»",
                    subtitle = "Escucha en segundo plano y responde al oír su nombre",
                    enabled = wakeOn,
                    onToggle = {
                        if (!wakeOn) {
                            if (!micOn) {
                                micLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
                            } else {
                                wakeOn = true
                                store.wakeWordEnabled = true
                                OverlayService.refresh(ctx)
                            }
                        } else {
                            wakeOn = false
                            store.wakeWordEnabled = false
                            OverlayService.refresh(ctx)
                        }
                    }
                )
                
                Spacer(modifier = Modifier.height(8.dp))
                
                Text(
                    "Reconocimiento de tu voz: ${com.openjarvis.voice.VoiceInput(ctx).engineLabel()}",
                    color = VoidColor.TextSecondary,
                    fontSize = 11.sp
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Voz de Jarvis: $voiceLabel",
                        color = VoidColor.TextPrimary,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = {
                        val names = previewTts.spanishVoiceNames()
                        if (names.isEmpty()) {
                            voiceLabel = "sin voces en español instaladas"
                        } else {
                            val next = names[(names.indexOf(store.voiceName) + 1).mod(names.size)]
                            store.voiceName = next
                            voiceLabel = next
                            previewTts.setVoiceByName(next)
                            previewTts.speak("Hola, soy Jarvis. A sus órdenes.")
                        }
                    }) { Text("Cambiar voz", color = VoidColor.Violet) }
                    TextButton(onClick = { previewTts.speak("Hola, soy Jarvis. ¿En qué puedo ayudarte?") }) {
                        Text("Probar", color = VoidColor.Cyan)
                    }
                }
                Text("Tono de la voz", color = VoidColor.TextSecondary, fontSize = 11.sp)
                Slider(
                    value = pitch,
                    onValueChange = { pitch = it },
                    onValueChangeFinished = {
                        store.voicePitch = pitch
                        previewTts.setPitch(pitch)
                        previewTts.speak("Así sueno ahora.")
                    },
                    valueRange = 0.6f..1.2f
                )
                
                SettingsToggleRow(
                    title = "Voz premium (OpenAI)",
                    subtitle = "Voz grave y natural tipo Jarvis. Usa tu clave de OpenAI",
                    enabled = premiumVoice,
                    onToggle = {
                        if (!premiumVoice && store.apiKeyFor("OpenAI").isBlank()) {
                            voiceLabel = "Primero guarda una clave de OpenAI (Proveedor de IA → OpenAI)"
                        } else {
                            premiumVoice = !premiumVoice
                            store.premiumVoice = premiumVoice
                            previewTts.reloadSettings()
                            if (premiumVoice) previewTts.speak("Voz premium activada. A sus órdenes.")
                        }
                    }
                )
                
                Spacer(modifier = Modifier.height(32.dp))
                
                SectionLabel("PERMISOS")
                
                Spacer(modifier = Modifier.height(12.dp))
                
                PermissionRow(
                    title = "Accesibilidad",
                    subtitle = if (a11yOn) "Activado" else "Requerido — Toca para activar",
                    granted = a11yOn,
                    onClick = {
                        ctx.startActivity(
                            android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                )
                
                Spacer(modifier = Modifier.height(12.dp))
                
                PermissionRow(
                    title = "Superposición",
                    subtitle = if (overlayOn) "Activado" else "Requerido — Toca para activar",
                    granted = overlayOn,
                    onClick = {
                        ctx.startActivity(
                            android.content.Intent(
                                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                android.net.Uri.parse("package:${ctx.packageName}")
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                )
                
                Spacer(modifier = Modifier.height(12.dp))
                
                PermissionRow(
                    title = "Micrófono",
                    subtitle = if (micOn) "Activado" else "Requerido para hablar — Toca para activar",
                    granted = micOn,
                    onClick = { micLauncher.launch(android.Manifest.permission.RECORD_AUDIO) }
                )
                
                Spacer(modifier = Modifier.height(12.dp))
                
                PermissionRow(
                    title = "Acceso a notificaciones",
                    subtitle = if (notifOn) "Activado" else "Para leer y responder mensajes — Toca para activar",
                    granted = notifOn,
                    onClick = {
                        ctx.startActivity(
                            android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                )
                
                Spacer(modifier = Modifier.height(12.dp))
                
                PermissionRow(
                    title = "Contactos",
                    subtitle = if (contactsOn) "Activado" else "Para escribirle a tus contactos — Toca para activar",
                    granted = contactsOn,
                    onClick = { contactsLauncher.launch(android.Manifest.permission.READ_CONTACTS) }
                )
                
                Spacer(modifier = Modifier.height(12.dp))
                
                PermissionRow(
                    title = "Calendario",
                    subtitle = if (calendarOn) "Activado" else "Para leer y crear eventos — Toca para activar",
                    granted = calendarOn,
                    onClick = {
                        calendarLauncher.launch(
                            arrayOf(android.Manifest.permission.READ_CALENDAR, android.Manifest.permission.WRITE_CALENDAR)
                        )
                    }
                )
                
                Spacer(modifier = Modifier.height(12.dp))
                
                PermissionRow(
                    title = "Llamadas",
                    subtitle = if (callOn) "Activado" else "Para marcar solo al decir «llama a…» — Toca para activar",
                    granted = callOn,
                    onClick = { callLauncher.launch(android.Manifest.permission.CALL_PHONE) }
                )
                
                Spacer(modifier = Modifier.height(10.dp))
                
                Text(
                    "Mensajes capturados: ${com.openjarvis.messaging.MessageNotifListener.recent.size} · servicio de notificaciones " +
                        (if (com.openjarvis.messaging.MessageNotifListener.isConnected()) "conectado" else "desconectado"),
                    color = VoidColor.TextSecondary,
                    fontSize = 11.sp
                )
                Text(
                    "Si «Accesibilidad» o «Acceso a notificaciones» aparecen en gris (pasa con apps instaladas fuera de Play Store): abre la info de la app, toca ⋮ arriba a la derecha y elige «Permitir ajustes restringidos». Luego vuelve y actívalos.",
                    color = VoidColor.TextSecondary,
                    fontSize = 11.sp
                )
                TextButton(onClick = {
                    ctx.startActivity(
                        android.content.Intent(
                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse("package:${ctx.packageName}")
                        ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }) { Text("Abrir info de la app", color = VoidColor.Cyan) }
                
                Spacer(modifier = Modifier.height(32.dp))
                
                SectionLabel("ACERCA DE")
                
                Spacer(modifier = Modifier.height(12.dp))
                
                AboutSection()
                
                Spacer(modifier = Modifier.height(32.dp))
            }
        }
        
        SavedToast(
            visible = savedVisible,
            onDismiss = { savedVisible = false },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(16.dp)
        )
    }
}

@Composable
private fun SettingsHeader(onNavigateBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(88.dp)
            .padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onNavigateBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = "Atrás",
                tint = VoidColor.TextSecondary
            )
        }
        
        Text(
            text = "Ajustes",
            style = TextStyle(
                fontFamily = FontFamily.Default,
                fontWeight = FontWeight(600),
                fontSize = 20.sp,
                color = VoidColor.TextPrimary
            )
        )
    }
    
    Divider(
        modifier = Modifier.fillMaxWidth(),
        thickness = 1.dp,
        color = VoidColor.BorderSubtle
    )
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = TextStyle(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight(600),
            fontSize = 10.sp,
            letterSpacing = 3.sp,
            color = VoidColor.TextDisabled
        )
    )
}

@Composable
private fun ProviderSelectorCard(
    selectedProvider: String,
    isExpanded: Boolean,
    onToggle: () -> Unit,
    onSelect: (String) -> Unit
) {
    val borderColor by animateColorAsState(
        targetValue = if (isExpanded) VoidColor.BorderGlow else VoidColor.BorderSubtle,
        animationSpec = tween(200),
        label = "border"
    )
    
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clickable(onClick = onToggle),
        shape = RoundedCornerShape(16.dp),
        color = VoidColor.Void900,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ProviderDot(provider = selectedProvider)
            
            Spacer(modifier = Modifier.width(12.dp))
            
            Text(
                text = selectedProvider,
                style = TextStyle(
                    fontFamily = FontFamily.Default,
                    fontWeight = FontWeight(500),
                    fontSize = 14.sp,
                    color = VoidColor.TextPrimary
                ),
                modifier = Modifier.weight(1f)
            )
            
            val rotationAngle by animateFloatAsState(
                targetValue = if (isExpanded) 180f else 0f,
                animationSpec = tween(200),
                label = "rotation"
            )
            
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = VoidColor.TextDisabled,
                modifier = Modifier.graphicsLayer(rotationZ = rotationAngle)
            )
        }
    }
    
    AnimatedVisibility(
        visible = isExpanded,
        enter = expandVertically() + fadeIn(animationSpec = tween(200)),
        exit = shrinkVertically() + fadeOut(animationSpec = tween(200))
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = VoidColor.Void800,
            border = BorderStroke(1.dp, VoidColor.BorderSubtle)
        ) {
            Column {
                UniversalAdapter.AVAILABLE_PROVIDERS.forEach { provider ->
                    ProviderOption(
                        label = provider,
                        isSelected = provider == selectedProvider,
                        onClick = { onSelect(provider) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ProviderDot(provider: String) {
    val colors = mapOf(
        "Groq" to VoidColor.Violet,
        "Google Gemini" to VoidColor.Cyan,
        "OpenRouter" to VoidColor.Green,
        "Anthropic Claude" to VoidColor.Amber,
        "OpenAI" to VoidColor.Green,
        "Ollama (Local)" to VoidColor.Cyan,
        "Custom" to VoidColor.Violet
    )
    
    Box(
        modifier = Modifier
            .size(8.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(colors[provider] ?: VoidColor.Violet)
    )
}

@Composable
private fun ProviderOption(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isSelected) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(16.dp)
                    .background(VoidColor.Violet)
            )
            
            Spacer(modifier = Modifier.width(12.dp))
        } else {
            Spacer(modifier = Modifier.width(15.dp))
        }
        
        Text(
            text = label,
            style = TextStyle(
                fontFamily = FontFamily.Default,
                fontWeight = FontWeight(500),
                fontSize = 14.sp,
                color = if (isSelected) VoidColor.Violet else VoidColor.TextPrimary
            )
        )
    }
}

@Composable
fun FloatingLabelTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    isFocused: Boolean,
    isPassword: Boolean = false,
    visible: Boolean = true,
    onTogglePassword: (() -> Unit)? = null
) {
    val labelOffset by animateFloatAsState(
        targetValue = if (isFocused || value.isNotEmpty()) -20f else 0f,
        animationSpec = spring(stiffness = 300f, dampingRatio = 0.75f),
        label = "offset"
    )
    
    val labelScale by animateFloatAsState(
        targetValue = if (isFocused || value.isNotEmpty()) 0.75f else 1f,
        animationSpec = spring(stiffness = 300f, dampingRatio = 0.75f),
        label = "scale"
    )
    
    val borderColor by animateColorAsState(
        targetValue = if (isFocused) VoidColor.Violet else VoidColor.BorderSubtle,
        animationSpec = tween(200),
        label = "border"
    )
    
    if (!visible) return
    
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp),
        shape = RoundedCornerShape(14.dp),
        color = VoidColor.Void900,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Text(
                text = label,
                style = TextStyle(
                    fontFamily = FontFamily.Default,
                    fontWeight = FontWeight(400),
                    fontSize = 14.sp,
                    color = VoidColor.TextSecondary
                ),
                modifier = Modifier.graphicsLayer {
                    translationY = labelOffset.dp.toPx()
                    scaleX = labelScale
                    scaleY = labelScale
                }
            )
            
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp, start = 16.dp, end = 16.dp, bottom = 12.dp),
                textStyle = TextStyle(
                    fontFamily = FontFamily.Default,
                    fontWeight = FontWeight(400),
                    fontSize = 14.sp,
                    color = VoidColor.TextPrimary
                ),
                visualTransformation = if (isPassword) 
                    PasswordVisualTransformation() else VisualTransformation.None
            )
        }
    }
}

@Composable
private fun TestConnectionButton(
    provider: String,
    apiKey: String,
    baseUrl: String,
    model: String,
    onSave: (String, String, String, String) -> Unit
) {
    var testState by remember { mutableStateOf<TestState>(TestState.Idle) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    
    val borderColor by animateColorAsState(
        targetValue = when (testState) {
            is TestState.Idle -> VoidColor.VioletDim
            is TestState.Loading -> VoidColor.Violet
            is TestState.Success -> VoidColor.Green
            is TestState.Error -> VoidColor.Red
        },
        animationSpec = tween(200),
        label = "btn_border"
    )
    
    val textColor = when (testState) {
        is TestState.Idle -> VoidColor.Violet
        is TestState.Loading -> VoidColor.Violet
        is TestState.Success -> VoidColor.Green
        is TestState.Error -> VoidColor.Red
    }
    
    OutlinedButton(
        onClick = {
            onSave(provider, baseUrl, apiKey, model)
            testState = TestState.Loading
            scope.launch {
                val t0 = System.currentTimeMillis()
                val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    try {
                        UniversalAdapter(ctx).complete("Responde solo con OK.", "ping")
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
                testState = if (r.isSuccess) TestState.Success(System.currentTimeMillis() - t0)
                else TestState.Error(r.exceptionOrNull()?.message ?: "error")
            }
        },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, borderColor),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = textColor
        )
    ) {
        when (val state = testState) {
            is TestState.Idle -> Text("Probar conexión")
            is TestState.Loading -> CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = VoidColor.Violet
            )
            is TestState.Success -> {
                Icon(Icons.Default.Check, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Conectado — ${state.ms}ms")
            }
            is TestState.Error -> {
                Text("Falló — ${state.message.take(140)}")
            }
        }
    }
}

sealed class TestState {
    data object Idle : TestState()
    data object Loading : TestState()
    data class Success(val ms: Long) : TestState()
    data class Error(val message: String) : TestState()
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    enabled: Boolean,
    onToggle: (() -> Unit)? = null
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .then(
                if (onToggle != null) Modifier.clickable { onToggle() }
                else Modifier
            ),
        shape = RoundedCornerShape(16.dp),
        color = VoidColor.Void900,
        border = BorderStroke(1.dp, VoidColor.BorderSubtle)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Mic,
                contentDescription = null,
                tint = VoidColor.TextSecondary,
                modifier = Modifier.size(24.dp)
            )
            
            Spacer(modifier = Modifier.width(16.dp))
            
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = TextStyle(
                        fontFamily = FontFamily.Default,
                        fontWeight = FontWeight(500),
                        fontSize = 14.sp,
                        color = VoidColor.TextPrimary
                    )
                )
                Text(
                    text = subtitle,
                    style = TextStyle(
                        fontFamily = FontFamily.Default,
                        fontWeight = FontWeight(400),
                        fontSize = 11.sp,
                        color = VoidColor.TextDisabled
                    )
                )
            }
            
            Switch(
                checked = enabled,
                onCheckedChange = { onToggle?.invoke() },
                enabled = onToggle != null,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = VoidColor.TextPrimary,
                    checkedTrackColor = VoidColor.Violet,
                    uncheckedThumbColor = VoidColor.TextDisabled,
                    uncheckedTrackColor = VoidColor.Void600
                )
            )
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    onClick: () -> Unit
) {
    val isGranted = granted
    val stateColor = if (isGranted) VoidColor.Green else VoidColor.Red
    
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = VoidColor.Void900,
        border = BorderStroke(1.dp, VoidColor.BorderSubtle)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(stateColor.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = stateColor,
                    modifier = Modifier.size(20.dp)
                )
            }
            
            Spacer(modifier = Modifier.width(16.dp))
            
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = TextStyle(
                        fontFamily = FontFamily.Default,
                        fontWeight = FontWeight(500),
                        fontSize = 14.sp,
                        color = VoidColor.TextPrimary
                    )
                )
                Text(
                    text = subtitle,
                    style = TextStyle(
                        fontFamily = FontFamily.Default,
                        fontWeight = FontWeight(400),
                        fontSize = 11.sp,
                        color = stateColor
                    )
                )
            }
            
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = stateColor
            )
        }
    }
}

@Composable
private fun AboutSection() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = VoidColor.Void900,
        border = BorderStroke(1.dp, VoidColor.BorderSubtle)
    ) {
        Column {
            AboutRow(title = "Versión", value = "M1.0 (build 1)")
            Divider(thickness = 1.dp, color = VoidColor.BorderSubtle)
            AboutRow(title = "Licencia", value = "Código abierto MIT")
            Divider(thickness = 1.dp, color = VoidColor.BorderSubtle)
            AboutRow(title = "GitHub", value = "tokenarc/open-jarvis", isLink = true)
            Divider(thickness = 1.dp, color = VoidColor.BorderSubtle)
            
            Text(
                text = "Hecho en Android · Desde Termux con cariño",
                style = TextStyle(
                    fontFamily = FontFamily.Default,
                    fontWeight = FontWeight(400),
                    fontSize = 12.sp,
                    color = VoidColor.TextDisabled
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            )
        }
    }
}

@Composable
private fun AboutRow(
    title: String,
    value: String,
    isLink: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            style = TextStyle(
                fontFamily = FontFamily.Default,
                fontWeight = FontWeight(400),
                fontSize = 14.sp,
                color = VoidColor.TextSecondary
            )
        )
        
        Text(
            text = value,
            style = TextStyle(
                fontFamily = FontFamily.Default,
                fontWeight = FontWeight(400),
                fontSize = 14.sp,
                color = if (isLink) VoidColor.Violet else VoidColor.TextPrimary
            )
        )
    }
}

@Composable
private fun SavedToast(
    visible: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    LaunchedEffect(visible) {
        if (visible) {
            kotlinx.coroutines.delay(1500)
            onDismiss()
        }
    }
    
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically { 40 } + fadeIn(),
        exit = slideOutVertically { 40 } + fadeOut(),
        modifier = modifier
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = VoidColor.Void800,
            border = BorderStroke(1.dp, VoidColor.Green.copy(alpha = 0.25f))
        ) {
            Text(
                text = "✓ guardado",
                style = TextStyle(
                    fontFamily = FontFamily.Default,
                    fontWeight = FontWeight(500),
                    fontSize = 12.sp,
                    color = VoidColor.Green
                ),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }
    }
}