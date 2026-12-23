package com.agentoxa.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agentoxa.app.living.FigureColour
import com.agentoxa.app.living.LivingPermissions
import com.agentoxa.app.living.LivingPrefs
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Speech.init(this)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF8B6CFF),
                    secondary = Color(0xFF22D3EE),
                    background = Color(0xFF0B1020),
                    surface = Color(0xFF151B33),
                    onBackground = Color(0xFFF4F2FF),
                    onSurface = Color(0xFFF4F2FF)
                )
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    OxaScreen()
                }
            }
        }
    }
}

@Composable
private fun OxaScreen() {
    val context = LocalContext.current
    val initial = remember { SettingsStore.load(context) }

    var command by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    var endpoints by remember { mutableStateOf(initial.endpoints.joinToString("\n")) }
    var model by remember { mutableStateOf(initial.model) }
    var apiKey by remember { mutableStateOf(initial.apiKey) }
    var savedNote by remember { mutableStateOf("") }
    var accessibilityOn by remember { mutableStateOf(OxaAccessibilityService.isConnected) }
    var livingPermissions by remember { mutableStateOf(LivingPrefs.load(context)) }

    fun updateLiving(updated: LivingPermissions) {
        livingPermissions = updated
        LivingPrefs.save(context, updated)
        OxaAccessibilityService.instance?.applyLivingPermissions(updated)
    }

    LaunchedEffect(Unit) {
        while (true) {
            accessibilityOn = OxaAccessibilityService.isConnected
            delay(1_000)
        }
    }

    val voiceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                .orEmpty()
            if (spoken.isNotBlank()) {
                if (AgentEngine.pendingQuestionBn.value != null) {
                    answer = spoken
                } else {
                    command = spoken
                }
            }
        }
    }
    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* The recogniser can still be tried; it will explain if blocked. */ }

    fun listenBengali() {
        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "bn-BD")
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, true)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "বাংলায় বলুন")
        }
        try {
            voiceLauncher.launch(intent)
        } catch (e: Exception) {
            savedNote = "এই ফোনে ভয়েস শোনার ব্যবস্থা পাওয়া যায়নি। লিখে দিন।"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Agent Oxa", fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Text(
            "আপনার মোবাইলের বাংলা সঙ্গী। কাজটি বলুন, আমি স্ক্রিন দেখে ধাপে ধাপে করে দেব।",
            fontSize = 16.sp,
            color = Color(0xFFC9C4E8)
        )

        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1B2342)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    if (accessibilityOn) "চোখ ও হাত: চালু আছে"
                    else "চোখ ও হাত: Accessibility অনুমতি বন্ধ আছে",
                    fontWeight = FontWeight.SemiBold
                )
                Text(AgentEngine.statusBn.value)
                if (!accessibilityOn) {
                    Button(
                        onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Accessibility অনুমতি চালু করুন")
                    }
                    Text(
                        "সেটিংসে Agent Oxa খুঁজে চালু করুন। এটি ছাড়া আমি স্ক্রিন দেখতে বা চাপ দিতে পারব না।",
                        fontSize = 13.sp,
                        color = Color(0xFFC9C4E8)
                    )
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1B2342)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("জীবন্ত Oxa", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text(
                    "ছোট্ট stick figure-টা স্ক্রিনে হাঁটবে, icon-এর উপর উঠবে, " +
                        "আপনার টাইপিং দেখে প্রতিক্রিয়া দেবে। এখন সে কোনো কাজ করবে না, " +
                        "শুধু বাঁচবে। টাইপ করা লেখা সে পড়ে না, শুধু গতি বোঝে।",
                    fontSize = 13.sp,
                    color = Color(0xFFC9C4E8)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("স্ক্রিনে দেখা যাবে")
                    Switch(
                        checked = livingPermissions.overlayEnabled,
                        onCheckedChange = {
                            updateLiving(livingPermissions.copy(overlayEnabled = it))
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("টাইপিং দেখে প্রতিক্রিয়া")
                    Switch(
                        checked = livingPermissions.observeTypingEnabled,
                        onCheckedChange = {
                            updateLiving(livingPermissions.copy(observeTypingEnabled = it))
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("নিজে নিজে ঘুরে বেড়াবে")
                    Switch(
                        checked = livingPermissions.wanderEnabled,
                        onCheckedChange = {
                            updateLiving(livingPermissions.copy(wanderEnabled = it))
                        }
                    )
                }
                Text("ওর স্বভাব", fontWeight = FontWeight.Bold)
                Text("দুষ্টুমি", fontSize = 13.sp)
                Slider(
                    value = livingPermissions.personality.playfulness,
                    onValueChange = {
                        updateLiving(
                            livingPermissions.copy(
                                personality = livingPermissions.personality
                                    .copy(playfulness = it)
                            )
                        )
                    }
                )
                Text("লজ্জা", fontSize = 13.sp)
                Slider(
                    value = livingPermissions.personality.shyness,
                    onValueChange = {
                        updateLiving(
                            livingPermissions.copy(
                                personality = livingPermissions.personality
                                    .copy(shyness = it)
                            )
                        )
                    }
                )
                Text("কৌতূহল", fontSize = 13.sp)
                Slider(
                    value = livingPermissions.personality.curiosityTrait,
                    onValueChange = {
                        updateLiving(
                            livingPermissions.copy(
                                personality = livingPermissions.personality
                                    .copy(curiosityTrait = it)
                            )
                        )
                    }
                )
                Text("আকার", fontSize = 13.sp)
                Slider(
                    value = livingPermissions.appearance.sizeScale,
                    onValueChange = {
                        updateLiving(
                            livingPermissions.copy(
                                appearance = livingPermissions.appearance
                                    .copy(sizeScale = it)
                            )
                        )
                    },
                    valueRange = 0.7f..1.4f
                )
                Text("রং", fontSize = 13.sp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    for (colour in FigureColour.values()) {
                        OutlinedButton(
                            onClick = {
                                updateLiving(
                                    livingPermissions.copy(
                                        appearance = livingPermissions.appearance
                                            .copy(colour = colour)
                                    )
                                )
                            }
                        ) {
                            Text(
                                if (livingPermissions.appearance.colour == colour) {
                                    "✓ " + colour.bengaliName
                                } else {
                                    colour.bengaliName
                                },
                                fontSize = 11.sp
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("নড়াচড়ার ছাপ (trails)")
                    Switch(
                        checked = livingPermissions.appearance.motionTrails,
                        onCheckedChange = {
                            updateLiving(
                                livingPermissions.copy(
                                    appearance = livingPermissions.appearance
                                        .copy(motionTrails = it)
                                )
                            )
                        }
                    )
                }
                if (!accessibilityOn) {
                    Text(
                        "ওকে দেখতে Accessibility অনুমতি চালু থাকতে হবে।",
                        fontSize = 13.sp,
                        color = Color(0xFFC9C4E8)
                    )
                }
            }
        }

        AgentEngine.pendingQuestionBn.value?.let { question ->
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF33235E)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("আমার প্রশ্ন", fontWeight = FontWeight.Bold)
                    Text(question)
                    OutlinedTextField(
                        value = answer,
                        onValueChange = { answer = it },
                        label = { Text("বাংলায় উত্তর লিখুন") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                AgentEngine.answerQuestion(answer)
                                answer = ""
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("উত্তর পাঠান") }
                        OutlinedButton(
                            onClick = { listenBengali() },
                            modifier = Modifier.weight(1f)
                        ) { Text("বলে উত্তর দিন") }
                    }
                }
            }
        }

        OutlinedTextField(
            value = command,
            onValueChange = { command = it },
            label = { Text("বাংলায় কাজটি লিখুন") },
            placeholder = { Text("যেমন: ফেসবুকে এই ক্যাপশন দিয়ে পোস্ট করো…") },
            minLines = 3,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = { listenBengali() },
                enabled = !AgentEngine.isRunning.value,
                modifier = Modifier.weight(1f)
            ) { Text("বলে বলুন") }
            if (AgentEngine.isRunning.value) {
                Button(
                    onClick = { AgentEngine.stop("আপনি কাজটি থামিয়েছেন।") },
                    modifier = Modifier.weight(1f)
                ) { Text("থামাও") }
            } else {
                Button(
                    onClick = { AgentEngine.start(context, command) },
                    enabled = command.isNotBlank(),
                    modifier = Modifier.weight(1f)
                ) { Text("কাজ শুরু করো") }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF151B33)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("মস্তিষ্কের সেটিংস", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text(
                    "আপনার Groq প্রক্সি সার্ভারের ঠিকানা প্রতি লাইনে একটি করে বসান (সর্বোচ্চ ৬টি)। চাবিটি শুধু এই ফোনেই সুরক্ষিতভাবে থাকবে।",
                    fontSize = 13.sp,
                    color = Color(0xFFC9C4E8)
                )
                OutlinedTextField(
                    value = endpoints,
                    onValueChange = { endpoints = it },
                    label = { Text("প্রক্সি সার্ভারের ঠিকানা") },
                    placeholder = { Text("https://your-proxy.example.com") },
                    minLines = 3,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("মডেলের নাম") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API চাবি (যদি লাগে)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        SettingsStore.save(context, endpoints, model, apiKey)
                        savedNote = "সেটিংস সেভ হয়েছে।"
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("সেটিংস সেভ করুন") }
                if (savedNote.isNotBlank()) Text(savedNote, color = Color(0xFF22D3EE))
            }
        }

        Text("কাজের বিবরণ", fontSize = 19.sp, fontWeight = FontWeight.Bold)
        if (AgentEngine.log.isEmpty()) {
            Text("এখনো কোনো কাজ হয়নি।", color = Color(0xFFC9C4E8))
        } else {
            AgentEngine.log.forEach { entry ->
                Text("• $entry", fontSize = 14.sp)
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "নিরাপত্তা: আমি শুধু আপনার নির্দেশ মানব। পোস্ট, পাঠানো, মোছা, কেনা বা কল করার আগে অনুমতি চাইব। পাসওয়ার্ড বা ওটিপি আমি বসাব না।",
            fontSize = 13.sp,
            color = Color(0xFFC9C4E8)
        )
    }
}
