package com.example.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NightlightRound
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.BuildConfig
import com.example.R
import com.example.ZoyaForegroundService
import com.example.kws.KwsDiagnostics
import com.example.kws.KwsMode
import com.example.kws.VoiceprintRepository
import com.example.live.ZoyaState
import kotlinx.coroutines.launch

@Composable
fun ZoyaScreen() {
    val navController = rememberNavController()

    NavHost(navController = navController, startDestination = "home") {
        composable("home") {
            HomeScreen(
                onNavigateToChat = { navController.navigate("chat") }
            )
        }
        composable("chat") {
            ChatScreen(
                onNavigateBack = { navController.popBackStack() }
            )
        }
    }
}

private fun resolveConfiguredKey(prefsKey: String): String {
    if (prefsKey.isNotBlank() && prefsKey != "YOUR_API_KEY") return prefsKey
    val secretKey = try {
        BuildConfig.GEMINI_API_KEY.trim()
    } catch (_: Throwable) {
        ""
    }
    return if (secretKey.isNotBlank() && secretKey != "MY_GEMINI_API_KEY") secretKey else ""
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onNavigateToChat: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("ZoyaPrefs", Context.MODE_PRIVATE) }
    val kwsRepo = remember { VoiceprintRepository(context) }

    var savedPrefsKey by remember { mutableStateOf(prefs.getString("api_key", "") ?: "") }
    val effectiveApiKey = resolveConfiguredKey(savedPrefsKey)

    var showApiKeyDialog by remember { mutableStateOf(false) }
    var showKwsSettingsDialog by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }

    var wakeWordEnabled by remember { mutableStateOf(kwsRepo.isWakeWordEnabled()) }
    var kwsMode by remember { mutableStateOf(kwsRepo.getKwsMode()) }
    var sensitivity by remember { mutableFloatStateOf(kwsRepo.getSensitivity()) }
    var autoSleepSeconds by remember { mutableIntStateOf(kwsRepo.getAutoSleepSeconds()) }
    var enrolledCount by remember { mutableIntStateOf(kwsRepo.getTemplates().size) }

    val zoyaState by ZoyaForegroundService.stateFlow.collectAsState()
    val kwsDiagnostics by ZoyaForegroundService.kwsDiagnostics.collectAsState()
    var serviceStarted by remember { mutableStateOf(ZoyaForegroundService.activeService != null) }

    val startServiceAction: (Boolean) -> Unit = { useStandby ->
        val action = if (useStandby) {
            ZoyaForegroundService.ACTION_START_STANDBY
        } else {
            ZoyaForegroundService.ACTION_START_ACTIVE
        }
        val intent = Intent(context, ZoyaForegroundService::class.java).apply {
            this.action = action
        }
        ContextCompat.startForegroundService(context, intent)
        serviceStarted = true
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        if (permissions[Manifest.permission.RECORD_AUDIO] == true) {
            startServiceAction(wakeWordEnabled)
        } else {
            Toast.makeText(context, "Microphone permission is required!", Toast.LENGTH_SHORT).show()
        }
    }

    val requestMicAndStart: () -> Unit = {
        val hasMic = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (hasMic) {
            startServiceAction(wakeWordEnabled)
        } else {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.RECORD_AUDIO,
                    Manifest.permission.READ_CONTACTS,
                    Manifest.permission.CALL_PHONE
                )
            )
        }
    }

    val isServiceActive = serviceStarted || ZoyaForegroundService.activeService != null

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                modifier = Modifier.statusBarsPadding(),
                title = {
                    Column {
                        Text(
                            text = "Z.O.Y.A.",
                            color = Color.White,
                            fontWeight = FontWeight.Light,
                            fontSize = 24.sp,
                            letterSpacing = 2.sp
                        )
                        Text(
                            text = if (wakeWordEnabled) "Hey Mona Wake Word Ready" else "Direct Voice Mode",
                            color = Color(0xFF80D8FF).copy(alpha = 0.8f),
                            fontSize = 11.sp,
                            letterSpacing = 0.6.sp
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                actions = {
                    IconButton(
                        onClick = { showMenu = !showMenu },
                        modifier = Modifier
                            .size(48.dp)
                            .background(Color.White.copy(alpha = 0.1f), RoundedCornerShape(12.dp))
                            .testTag("settings_menu_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = "Settings Menu",
                            tint = Color.White
                        )
                    }
                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false },
                        modifier = Modifier
                            .background(Color(0xFF1E1E2E).copy(alpha = 0.95f))
                            .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
                    ) {
                        DropdownMenuItem(
                            text = { Text("Wake Word & Voiceprint", color = Color.White) },
                            onClick = {
                                showMenu = false
                                showKwsSettingsDialog = true
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("View Session Logs", color = Color.White) },
                            onClick = {
                                showMenu = false
                                onNavigateToChat()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("API Key Settings", color = Color.White) },
                            onClick = {
                                showMenu = false
                                showApiKeyDialog = true
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Accessibility (Auto-Click)", color = Color.White) },
                            onClick = {
                                showMenu = false
                                val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                }
                                context.startActivity(intent)
                            }
                        )
                    }
                }
            )
        },
        containerColor = Color.Transparent
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(Color(0xFF1A1A2E), Color(0xFF0C0C16)),
                        radius = 1600f
                    )
                )
                .padding(paddingValues)
                .navigationBarsPadding(),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .background(
                        color = Color.White.copy(alpha = 0.05f),
                        shape = RoundedCornerShape(32.dp)
                    )
                    .border(
                        width = 1.dp,
                        color = Color.White.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(32.dp)
                    )
                    .padding(24.dp)
            ) {
                ZoyaOrb(
                    state = zoyaState,
                    ambientDbFs = kwsDiagnostics.ambientDbFs,
                    speechDetected = kwsDiagnostics.speechActivityDetected,
                    onClick = {
                        if (isServiceActive && zoyaState == ZoyaState.STANDBY) {
                            ZoyaForegroundService.activeService?.wakeUpNow()
                        } else if (!isServiceActive && effectiveApiKey.isNotEmpty()) {
                            requestMicAndStart()
                        }
                    }
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Status Pill
                val statusLabel = when {
                    !isServiceActive -> "Offline • Tap below to start"
                    zoyaState == ZoyaState.STANDBY -> "Low-Power Standby • Say \"Hey Mona\""
                    zoyaState == ZoyaState.LISTENING -> "Gemini Live • Listening..."
                    zoyaState == ZoyaState.THINKING -> "Processing Command..."
                    zoyaState == ZoyaState.SPEAKING -> "Zoya Speaking..."
                    else -> "Uplink Idle"
                }
                Text(
                    text = statusLabel,
                    color = when (zoyaState) {
                        ZoyaState.STANDBY -> Color(0xFF80D8FF)
                        ZoyaState.SPEAKING -> Color(0xFF69F0AE)
                        ZoyaState.THINKING -> Color(0xFFFFD180)
                        ZoyaState.LISTENING -> Color(0xFFB388FF)
                        else -> Color.White.copy(alpha = 0.85f)
                    },
                    fontWeight = FontWeight.Medium,
                    fontSize = 15.sp,
                    modifier = Modifier
                        .background(Color.White.copy(alpha = 0.06f), RoundedCornerShape(16.dp))
                        .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 18.dp, vertical = 10.dp)
                )

                Spacer(modifier = Modifier.height(18.dp))

                // Low-Power "Hey Mona" Keyword Spotting Panel
                HeyMonaStatusCard(
                    wakeWordEnabled = wakeWordEnabled,
                    kwsMode = kwsMode,
                    enrolledCount = if (kwsDiagnostics.enrolledCount > 0) kwsDiagnostics.enrolledCount else enrolledCount,
                    zoyaState = zoyaState,
                    diagnostics = kwsDiagnostics,
                    onToggleWakeWord = { enabled ->
                        wakeWordEnabled = enabled
                        kwsRepo.setWakeWordEnabled(enabled)
                        val svc = ZoyaForegroundService.activeService
                        if (svc != null) {
                            if (enabled && zoyaState == ZoyaState.IDLE) {
                                svc.enterStandbyMode()
                            } else if (!enabled && zoyaState == ZoyaState.STANDBY) {
                                svc.activateGeminiSession(wakeTriggered = false)
                            }
                        }
                    },
                    onOpenKwsSettings = { showKwsSettingsDialog = true }
                )

                Spacer(modifier = Modifier.height(20.dp))

                // Primary Controls
                if (!isServiceActive) {
                    if (effectiveApiKey.isEmpty()) {
                        Button(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .testTag("setup_api_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF00B0FF).copy(alpha = 0.22f),
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(24.dp),
                            border = BorderStroke(1.dp, Color(0xFF00B0FF).copy(alpha = 0.45f)),
                            onClick = { showApiKeyDialog = true }
                        ) {
                            Text(
                                text = stringResource(R.string.wake_word_setup_key),
                                fontWeight = FontWeight.Medium,
                                fontSize = 16.sp
                            )
                        }
                    } else {
                        Button(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .testTag("start_zoya_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF00B0FF).copy(alpha = 0.22f),
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(24.dp),
                            border = BorderStroke(1.dp, Color(0xFF00B0FF).copy(alpha = 0.5f)),
                            onClick = requestMicAndStart
                        ) {
                            Icon(
                                imageVector = if (wakeWordEnabled) Icons.Filled.Hearing else Icons.Filled.Mic,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (wakeWordEnabled) {
                                    stringResource(R.string.wake_word_start_standby)
                                } else {
                                    stringResource(R.string.wake_word_start_direct)
                                },
                                fontWeight = FontWeight.Medium,
                                fontSize = 16.sp
                            )
                        }
                    }
                } else if (zoyaState == ZoyaState.STANDBY) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Button(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 50.dp)
                                .testTag("wake_now_button"),
                            onClick = { ZoyaForegroundService.activeService?.wakeUpNow() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF651FFF).copy(alpha = 0.35f),
                                contentColor = Color.White
                            ),
                            border = BorderStroke(1.dp, Color(0xFFB388FF).copy(alpha = 0.5f)),
                            shape = RoundedCornerShape(24.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Bolt,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.wake_word_wake_now),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }

                        Button(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 50.dp)
                                .testTag("disconnect_button"),
                            onClick = {
                                context.stopService(Intent(context, ZoyaForegroundService::class.java))
                                serviceStarted = false
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFE53935).copy(alpha = 0.2f),
                                contentColor = Color(0xFFEF9A9A)
                            ),
                            border = BorderStroke(1.dp, Color(0xFFE53935).copy(alpha = 0.35f)),
                            shape = RoundedCornerShape(24.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.wake_word_disconnect),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                } else if (zoyaState == ZoyaState.IDLE) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Button(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 50.dp)
                                .testTag("reconnect_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.White.copy(alpha = 0.12f),
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(24.dp),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                            onClick = {
                                val svc = ZoyaForegroundService.activeService
                                if (svc != null) {
                                    if (wakeWordEnabled) svc.enterStandbyMode() else svc.reconnectSession()
                                } else {
                                    startServiceAction(wakeWordEnabled)
                                }
                            }
                        ) {
                            Text("Reconnect", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        }
                        Button(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 50.dp)
                                .testTag("disconnect_button"),
                            onClick = {
                                context.stopService(Intent(context, ZoyaForegroundService::class.java))
                                serviceStarted = false
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFE53935).copy(alpha = 0.2f),
                                contentColor = Color(0xFFEF9A9A)
                            ),
                            border = BorderStroke(1.dp, Color(0xFFE53935).copy(alpha = 0.35f)),
                            shape = RoundedCornerShape(24.dp)
                        ) {
                            Text("Stop", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (wakeWordEnabled) {
                            Button(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 50.dp)
                                    .testTag("sleep_standby_button"),
                                onClick = { ZoyaForegroundService.activeService?.returnToStandby() },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF00B0FF).copy(alpha = 0.2f),
                                    contentColor = Color(0xFF80D8FF)
                                ),
                                border = BorderStroke(1.dp, Color(0xFF00B0FF).copy(alpha = 0.4f)),
                                shape = RoundedCornerShape(24.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.NightlightRound,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Standby", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            }
                        }

                        Button(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 50.dp)
                                .testTag("disconnect_button"),
                            onClick = {
                                context.stopService(Intent(context, ZoyaForegroundService::class.java))
                                serviceStarted = false
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFE53935).copy(alpha = 0.2f),
                                contentColor = Color(0xFFEF9A9A)
                            ),
                            border = BorderStroke(1.dp, Color(0xFFE53935).copy(alpha = 0.35f)),
                            shape = RoundedCornerShape(24.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.wake_word_disconnect),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }

    if (showApiKeyDialog) {
        var tempKey by remember { mutableStateOf(savedPrefsKey) }
        AlertDialog(
            onDismissRequest = { showApiKeyDialog = false },
            title = { Text("Gemini API Key") },
            text = {
                Column {
                    Text("Enter your Gemini API key to activate Z.O.Y.A. (or configure GEMINI_API_KEY in AI Studio Secrets).")
                    Spacer(modifier = Modifier.height(8.dp))
                    TextField(
                        value = tempKey,
                        onValueChange = { tempKey = it },
                        placeholder = { Text("AIza...") },
                        visualTransformation = PasswordVisualTransformation(),
                        trailingIcon = {
                            if (tempKey.isNotEmpty()) {
                                IconButton(onClick = { tempKey = "" }) {
                                    Icon(
                                        imageVector = Icons.Filled.Clear,
                                        contentDescription = "Clear text"
                                    )
                                }
                            }
                        }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Get your API key here",
                        color = Color(0xFF00B0FF),
                        modifier = Modifier.clickable {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/app/apikey"))
                            context.startActivity(intent)
                        }
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        prefs.edit().putString("api_key", tempKey.trim()).apply()
                        savedPrefsKey = tempKey.trim()
                        showApiKeyDialog = false
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showApiKeyDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showKwsSettingsDialog) {
        WakeWordSettingsDialog(
            kwsMode = kwsMode,
            sensitivity = sensitivity,
            autoSleepSeconds = autoSleepSeconds,
            enrolledCount = enrolledCount,
            onModeChange = { mode ->
                kwsMode = mode
                kwsRepo.setKwsMode(mode)
                ZoyaForegroundService.activeService?.reloadWakeWordConfig()
            },
            onSensitivityChange = { value ->
                sensitivity = value
                kwsRepo.setSensitivity(value)
            },
            onAutoSleepChange = { seconds ->
                autoSleepSeconds = seconds
                kwsRepo.setAutoSleepSeconds(seconds)
            },
            onEnrollChanged = { newCount ->
                enrolledCount = newCount
                ZoyaForegroundService.activeService?.reloadWakeWordConfig()
            },
            onClearTemplates = {
                kwsRepo.clearTemplates()
                enrolledCount = 0
                ZoyaForegroundService.activeService?.reloadWakeWordConfig()
            },
            onDismiss = { showKwsSettingsDialog = false }
        )
    }
}

@Composable
private fun HeyMonaStatusCard(
    wakeWordEnabled: Boolean,
    kwsMode: KwsMode,
    enrolledCount: Int,
    zoyaState: ZoyaState,
    diagnostics: KwsDiagnostics,
    onToggleWakeWord: (Boolean) -> Unit,
    onOpenKwsSettings: () -> Unit
) {
    Surface(
        color = Color.White.copy(alpha = 0.04f),
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(
            1.dp,
            if (zoyaState == ZoyaState.STANDBY && diagnostics.speechActivityDetected) {
                Color(0xFF00E5FF).copy(alpha = 0.65f)
            } else {
                Color.White.copy(alpha = 0.12f)
            }
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF00B0FF).copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.GraphicEq,
                            contentDescription = "Keyword Spotting",
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.wake_word_card_title),
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (zoyaState == ZoyaState.STANDBY) {
                                diagnostics.activeEngine
                            } else {
                                "${kwsMode.label} • $enrolledCount voiceprint(s)"
                            },
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Switch(
                    checked = wakeWordEnabled,
                    onCheckedChange = onToggleWakeWord,
                    modifier = Modifier.testTag("wake_word_toggle"),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = Color(0xFF00B0FF),
                        uncheckedThumbColor = Color.LightGray,
                        uncheckedTrackColor = Color.White.copy(alpha = 0.15f)
                    )
                )
            }

            AnimatedVisibility(visible = wakeWordEnabled) {
                Column(modifier = Modifier.padding(top = 12.dp)) {
                    if (zoyaState == ZoyaState.STANDBY) {
                        val levelFraction = ((diagnostics.ambientDbFs + 60f) / 60f).coerceIn(0.02f, 1f)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (diagnostics.speechActivityDetected) Color(0xFF00E676)
                                        else Color(0xFF80D8FF).copy(alpha = 0.5f)
                                    )
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            LinearProgressIndicator(
                                progress = { levelFraction },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                                color = if (diagnostics.speechActivityDetected) Color(0xFF00E676) else Color(0xFF80D8FF),
                                trackColor = Color.White.copy(alpha = 0.1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "${diagnostics.ambientDbFs.toInt()} dB",
                                color = Color.White.copy(alpha = 0.6f),
                                fontSize = 11.sp
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = diagnostics.statusNote,
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!diagnostics.lastDetectedText.isNullOrBlank()) {
                            Text(
                                text = "Last heard: \"${diagnostics.lastDetectedText}\"",
                                color = Color(0xFF80D8FF).copy(alpha = 0.85f),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    } else {
                        Text(
                            text = "Gemini WebSocket stays closed in Standby until \"Hey Mona\" is heard.",
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 12.sp
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedButton(
                        onClick = onOpenKwsSettings,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("train_wake_word_button"),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (enrolledCount == 0) {
                                "Train 'Hey Mona' Voiceprint (Offline DSP)"
                            } else {
                                "Configure Engine & Voiceprints ($enrolledCount/3)"
                            },
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WakeWordSettingsDialog(
    kwsMode: KwsMode,
    sensitivity: Float,
    autoSleepSeconds: Int,
    enrolledCount: Int,
    onModeChange: (KwsMode) -> Unit,
    onSensitivityChange: (Float) -> Unit,
    onAutoSleepChange: (Int) -> Unit,
    onEnrollChanged: (Int) -> Unit,
    onClearTemplates: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isRecordingSample by remember { mutableStateOf(false) }
    var feedbackMessage by remember { mutableStateOf("Tap Record and say \"Hey Mona\" clearly.") }

    AlertDialog(
        onDismissRequest = { if (!isRecordingSample) onDismiss() },
        title = { Text("'Hey Mona' Spotter Settings") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Local Detection Engine", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    KwsMode.entries.forEach { mode ->
                        FilterChip(
                            selected = kwsMode == mode,
                            onClick = { onModeChange(mode) },
                            label = {
                                Text(
                                    text = when (mode) {
                                        KwsMode.SMART_AUTO -> "Auto"
                                        KwsMode.ON_DEVICE_SPEECH -> "Speech"
                                        KwsMode.ACOUSTIC_DSP -> "DSP"
                                    },
                                    fontSize = 12.sp
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Color(0xFF00B0FF).copy(alpha = 0.25f)
                            )
                        )
                    }
                }
                Text(
                    text = kwsMode.description,
                    fontSize = 12.sp,
                    color = Color.Gray
                )

                Text(
                    text = "Offline Acoustic Voiceprints ($enrolledCount / 3)",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                )
                Text(
                    text = feedbackMessage,
                    fontSize = 12.sp,
                    color = if (feedbackMessage.startsWith("Saved")) Color(0xFF00C853) else Color.Gray
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        enabled = !isRecordingSample,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("record_voiceprint_button"),
                        onClick = {
                            val svc = ZoyaForegroundService.activeService
                            if (svc == null) {
                                feedbackMessage = "Start Standby service first so the microphone pipeline is active."
                                return@Button
                            }
                            isRecordingSample = true
                            feedbackMessage = "Listening... say \"Hey Mona\" now!"
                            scope.launch {
                                val result = svc.enrollVoiceprintSample()
                                isRecordingSample = false
                                feedbackMessage = result.message
                                if (result.success) {
                                    onEnrollChanged(result.totalEnrolled)
                                }
                            }
                        }
                    ) {
                        Text(if (isRecordingSample) "Recording..." else "Record Sample")
                    }

                    if (enrolledCount > 0) {
                        OutlinedButton(
                            enabled = !isRecordingSample,
                            modifier = Modifier.heightIn(min = 48.dp),
                            onClick = {
                                onClearTemplates()
                                feedbackMessage = "Cleared saved voiceprints."
                            }
                        ) {
                            Text("Clear")
                        }
                    }
                }

                Column {
                    Text(
                        text = "DSP Match Threshold: ${(sensitivity * 100).toInt()}%",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    Slider(
                        value = sensitivity,
                        onValueChange = onSensitivityChange,
                        valueRange = 0.55f..0.85f,
                        colors = SliderDefaults.colors(thumbColor = Color(0xFF00B0FF))
                    )
                }

                Text("Auto-Sleep After Silence", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(0 to "Off", 15 to "15s", 25 to "25s", 45 to "45s").forEach { (sec, label) ->
                        FilterChip(
                            selected = autoSleepSeconds == sec,
                            onClick = { onAutoSleepChange(sec) },
                            label = { Text(label, fontSize = 12.sp) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isRecordingSample,
                onClick = onDismiss
            ) {
                Text("Done")
            }
        }
    )
}

@Composable
fun ZoyaOrb(
    state: ZoyaState,
    ambientDbFs: Float = -60f,
    speechDetected: Boolean = false,
    onClick: () -> Unit = {}
) {
    val radiusScale = remember { Animatable(1f) }
    val glowAlpha = remember { Animatable(0.5f) }

    val ring1Angle = remember { Animatable(0f) }
    val ring2Angle = remember { Animatable(120f) }
    val ring3Angle = remember { Animatable(240f) }
    val ring4Angle = remember { Animatable(45f) }

    androidx.compose.runtime.LaunchedEffect(state) {
        when (state) {
            ZoyaState.IDLE -> {
                radiusScale.animateTo(0.95f, animationSpec = tween(900))
                glowAlpha.animateTo(
                    targetValue = 0.35f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(2600, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse
                    )
                )
            }
            ZoyaState.STANDBY -> {
                radiusScale.animateTo(1.02f, animationSpec = tween(700))
                glowAlpha.animateTo(
                    targetValue = 0.62f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(1800, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse
                    )
                )
            }
            ZoyaState.LISTENING -> {
                radiusScale.animateTo(1.12f, animationSpec = tween(450))
                glowAlpha.animateTo(
                    targetValue = 0.85f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(800, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse
                    )
                )
            }
            ZoyaState.THINKING -> {
                radiusScale.animateTo(1.06f, animationSpec = tween(350))
                glowAlpha.animateTo(
                    targetValue = 0.7f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(1000, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse
                    )
                )
            }
            ZoyaState.SPEAKING -> {
                radiusScale.animateTo(1.22f, animationSpec = tween(200))
                glowAlpha.animateTo(
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(300, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse
                    )
                )
            }
        }
    }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        launch {
            ring1Angle.animateTo(
                targetValue = 360f,
                animationSpec = infiniteRepeatable(
                    animation = tween(6000, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                )
            )
        }
        launch {
            ring2Angle.animateTo(
                targetValue = 360f + 120f,
                animationSpec = infiniteRepeatable(
                    animation = tween(7000, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                )
            )
        }
        launch {
            ring3Angle.animateTo(
                targetValue = 360f + 240f,
                animationSpec = infiniteRepeatable(
                    animation = tween(5500, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                )
            )
        }
        launch {
            ring4Angle.animateTo(
                targetValue = -360f + 45f,
                animationSpec = infiniteRepeatable(
                    animation = tween(8000, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                )
            )
        }
    }

    val audioLift = if (state == ZoyaState.STANDBY) {
        ((ambientDbFs + 60f) / 60f).coerceIn(0f, 1f) * 0.08f
    } else 0f

    Box(
        modifier = Modifier
            .size(240.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = "Zoya voice assistant orb, state ${state.name}" }
            .testTag("zoya_orb"),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val baseRadius = size.minDimension / 4f
            val currentRadius = baseRadius * (radiusScale.value + audioLift)

            val coreInnerColor = when (state) {
                ZoyaState.IDLE -> Color(0xFF78909C)
                ZoyaState.STANDBY -> if (speechDetected) Color(0xFF40C4FF) else Color(0xFF80D8FF)
                ZoyaState.LISTENING -> Color(0xFFB388FF)
                ZoyaState.THINKING -> Color(0xFFFFD180)
                ZoyaState.SPEAKING -> Color(0xFF69F0AE)
            }

            val coreOuterColor = when (state) {
                ZoyaState.IDLE -> Color(0xFF37474F)
                ZoyaState.STANDBY -> if (speechDetected) Color(0xFF00E5FF) else Color(0xFF0091EA)
                ZoyaState.LISTENING -> Color(0xFF651FFF)
                ZoyaState.THINKING -> Color(0xFFFF9100)
                ZoyaState.SPEAKING -> Color(0xFF00E676)
            }

            // 1. Ambient Background Glow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(coreOuterColor.copy(alpha = glowAlpha.value * 0.55f), Color.Transparent),
                    center = center,
                    radius = currentRadius * 2.4f
                ),
                radius = currentRadius * 2.4f
            )

            // 2. Core Glass Sphere
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.9f),
                        coreInnerColor.copy(alpha = 0.85f),
                        coreOuterColor.copy(alpha = 0.9f),
                        Color.Black.copy(alpha = 0.45f)
                    ),
                    center = Offset(center.x - currentRadius * 0.3f, center.y - currentRadius * 0.3f),
                    radius = currentRadius * 1.2f
                ),
                radius = currentRadius
            )

            drawCircle(
                color = Color.White.copy(alpha = 0.38f),
                center = Offset(center.x - currentRadius * 0.38f, center.y - currentRadius * 0.38f),
                radius = currentRadius * 0.28f
            )

            // 3. Orbital Rings
            val ringRadiusX = currentRadius * 1.75f
            val ringRadiusY = currentRadius * 0.58f

            fun drawNeonRing(angle: Float, startColor: Color, endColor: Color, strokeWidth: Float) {
                rotate(angle, center) {
                    drawOval(
                        brush = Brush.sweepGradient(
                            colors = listOf(startColor, endColor, startColor, Color.Transparent, startColor),
                            center = center
                        ),
                        topLeft = Offset(center.x - ringRadiusX, center.y - ringRadiusY),
                        size = Size(ringRadiusX * 2, ringRadiusY * 2),
                        style = Stroke(width = strokeWidth)
                    )
                    drawOval(
                        color = startColor.copy(alpha = 0.25f),
                        topLeft = Offset(center.x - ringRadiusX, center.y - ringRadiusY),
                        size = Size(ringRadiusX * 2, ringRadiusY * 2),
                        style = Stroke(width = strokeWidth * 2.5f)
                    )
                }
            }

            val speedMultiplier = when (state) {
                ZoyaState.THINKING, ZoyaState.SPEAKING -> 1.8f
                ZoyaState.STANDBY -> 0.7f
                else -> 1f
            }

            drawNeonRing(ring1Angle.value * speedMultiplier, Color(0xFFFF1744), Color(0xFFD50000), 3.5f)
            drawNeonRing(ring2Angle.value * speedMultiplier, Color(0xFF00E676), Color(0xFF76FF03), 3.5f)
            drawNeonRing(ring3Angle.value * speedMultiplier, Color(0xFF00E5FF), Color(0xFF2979FF), 3.5f)
            drawNeonRing(ring4Angle.value * speedMultiplier, Color.White.copy(alpha = 0.45f), Color.White.copy(alpha = 0.1f), 2f)

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color.Transparent, Color.White.copy(alpha = 0.12f), Color.White.copy(alpha = 0.26f)),
                    center = center,
                    radius = currentRadius * 2.15f
                ),
                radius = currentRadius * 2.15f,
                style = Stroke(width = 2f)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(onNavigateBack: () -> Unit) {
    val state by ZoyaForegroundService.stateFlow.collectAsState()
    val messages by ZoyaForegroundService.messages.collectAsState()

    Scaffold(
        containerColor = Color(0xFF141422),
        topBar = {
            TopAppBar(
                modifier = Modifier.statusBarsPadding(),
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF1A1A2E)),
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White
                        )
                    }
                },
                title = {
                    Text("Session & Wake Logs", color = Color.White, fontSize = 18.sp)
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .navigationBarsPadding()
                .padding(16.dp)
        ) {
            Text(
                text = "State: ${state.name}",
                color = Color(0xFF00E5FF),
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(bottom = 12.dp)
            )

            if (messages.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No session logs yet. Say \"Hey Mona\" in standby or start a voice session.",
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 14.sp
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(messages) { message ->
                        Text(
                            text = message,
                            color = Color.White.copy(alpha = 0.9f),
                            fontSize = 14.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    onClick = { ZoyaForegroundService.activeService?.wakeUpNow() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF80D8FF)),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Text("Wake Session", color = Color.Black)
                }
                OutlinedButton(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    onClick = { ZoyaForegroundService.activeService?.returnToStandby() },
                    shape = RoundedCornerShape(24.dp),
                    border = BorderStroke(1.dp, Color(0xFF80D8FF).copy(alpha = 0.5f))
                ) {
                    Text("Standby", color = Color(0xFF80D8FF))
                }
            }
        }
    }
}
