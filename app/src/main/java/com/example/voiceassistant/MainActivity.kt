package com.example.voiceassistant

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {

    private val viewModel: VoiceAssistantViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AssistantTheme { AssistantScreen(viewModel) }
        }
    }

    override fun onStop() {
        super.onStop()
        viewModel.cancelListening()
    }
}

private val BgTop = Color(0xFF0D1020)
private val BgBottom = Color(0xFF1A1F3C)
private val Accent = Color(0xFF7C9CFF)
private val ListeningRed = Color(0xFFFF5C7A)
private val ThinkingAmber = Color(0xFFFFB74D)
private val OpeningGreen = Color(0xFF4ADE80)
private val WarnOrange = Color(0xFFFF8A65)

@Composable
fun AssistantTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent,
            background = BgTop,
            surface = Color(0xFF171B30),
            onSurface = Color(0xFFE6E8F5)
        ),
        content = content
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantScreen(vm: VoiceAssistantViewModel) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showKey by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) vm.onMicTapped() else vm.onPermissionDenied() }

    fun onMic() {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) vm.onMicTapped() else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(BgTop, BgBottom)))
            .systemBarsPadding()
            .imePadding()
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Voice App Launcher", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text(
                "Say “Open WhatsApp”, “YouTube open chey”, “Camera open cheyi”",
                fontSize = 13.sp, color = Color(0xFF9AA3C7), textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp)
            )

            Spacer(Modifier.height(36.dp))
            MicButton(ui.state, onClick = ::onMic)
            Spacer(Modifier.height(24.dp))

            Text(
                ui.status, fontSize = 20.sp, fontWeight = FontWeight.Medium,
                color = statusColor(ui.state), textAlign = TextAlign.Center
            )
            if (ui.heard.isNotBlank()) {
                Text(
                    "“${ui.heard}”", fontSize = 16.sp, color = Color(0xFFC5CBE8),
                    textAlign = TextAlign.Center, modifier = Modifier.padding(top = 10.dp)
                )
            }

            Spacer(Modifier.height(32.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SpeechLanguage.entries.forEach { lang ->
                    FilterChip(
                        selected = ui.language == lang,
                        onClick = { vm.onLanguageChange(lang) },
                        label = { Text(lang.label) }
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            OutlinedTextField(
                value = ui.apiKey,
                onValueChange = vm::onApiKeyChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Gemini API key") },
                supportingText = { Text("Optional. Without it (or offline) local fuzzy matching is used.") },
                singleLine = true,
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }) {
                        Icon(
                            if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = if (showKey) "Hide key" else "Show key"
                        )
                    }
                }
            )
        }
    }
}

private fun statusColor(state: AssistantState): Color = when (state) {
    AssistantState.Listening -> ListeningRed
    AssistantState.Thinking -> ThinkingAmber
    AssistantState.Opening -> OpeningGreen
    AssistantState.NotFound, AssistantState.Error -> WarnOrange
    AssistantState.Idle -> Color(0xFFE6E8F5)
}

@Composable
fun MicButton(state: AssistantState, onClick: () -> Unit) {
    val listening = state == AssistantState.Listening
    val busy = state == AssistantState.Thinking || state == AssistantState.Opening

    val transition = rememberInfiniteTransition(label = "pulse")
    val pulse by transition.animateFloat(
        initialValue = 1f, targetValue = 1.6f,
        animationSpec = infiniteRepeatable(tween(1200, easing = FastOutSlowInEasing), RepeatMode.Restart),
        label = "pulseScale"
    )
    val pulseAlpha by transition.animateFloat(
        initialValue = 0.45f, targetValue = 0f,
        animationSpec = infiniteRepeatable(tween(1200), RepeatMode.Restart),
        label = "pulseAlpha"
    )
    val color by animateColorAsState(
        targetValue = when (state) {
            AssistantState.Listening -> ListeningRed
            AssistantState.Thinking -> ThinkingAmber
            AssistantState.Opening -> OpeningGreen
            AssistantState.NotFound, AssistantState.Error -> WarnOrange
            AssistantState.Idle -> Accent
        },
        label = "micColor"
    )

    Box(Modifier.size(220.dp), contentAlignment = Alignment.Center) {
        if (listening) {
            Box(
                Modifier
                    .size(140.dp)
                    .scale(pulse)
                    .alpha(pulseAlpha)
                    .background(color, CircleShape)
            )
        }
        if (busy) {
            CircularProgressIndicator(Modifier.size(168.dp), color = color, strokeWidth = 4.dp)
        }
        Surface(
            onClick = onClick,
            enabled = !busy,
            shape = CircleShape,
            color = color,
            shadowElevation = 12.dp,
            modifier = Modifier.size(140.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Rounded.Mic, contentDescription = "Microphone",
                    tint = Color.White, modifier = Modifier.size(64.dp)
                )
            }
        }
    }
}
