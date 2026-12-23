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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agentoxa.app.brain.BrainLinkStatus
import com.agentoxa.app.brain.BrainProtocol
import com.agentoxa.app.brain.BrainServerClient
import com.agentoxa.app.brain.BrainSettingsStore
import com.agentoxa.app.living.LivingPermissions
import com.agentoxa.app.living.LivingPrefs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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

    var command by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    var savedNote by remember { mutableStateOf("") }
    var accessibilityOn by remember { mutableStateOf(OxaAccessibilityService.isConnected) }
    var livingPermissions by remember { mutableStateOf(LivingPrefs.load(context)) }

    // Brain server (শরীর ফোনে, মন সার্ভারে). URL/code are typed by
    // Mr Dulal here; code + tokens are stored encrypted on the phone.
    val initialBrain = remember { BrainSettingsStore.load(context) }
    var brainUrl by remember { mutableStateOf(initialBrain.baseUrl) }
    var brainCode by remember { mutableStateOf(initialBrain.pairingCode) }
    var brainEnabled by remember { mutableStateOf(initialBrain.brainEnabled) }
    var brainSpeech by remember { mutableStateOf(initialBrain.speechEnabled) }
    var brainVision by remember { mutableStateOf(initialBrain.visionEnabled) }
    var brainTap by remember { mutableStateOf(initialBrain.tapEnabled) }
    var brainNote by remember { mutableStateOf("") }
    val uiScope = rememberCoroutineScope()

    fun persistBrainSettings(
        enabled: Boolean = brainEnabled,
        speech: Boolean = brainSpeech,
        vision: Boolean = brainVision,
        tap: Boolean = brainTap
    ) {
        BrainSettingsStore.saveUserSettings(
            context,
            BrainProtocol.normalizeBaseUrl(brainUrl) ?: brainUrl.trim(),
            brainCode,
            enabled,
            speech,
            vision,
            tap
        )
        OxaAccessibilityService.instance?.refreshBrainSettings()
    }

    fun updateLiving(updated: LivingPermissions) {
        livingPermissions = updated
        LivingPrefs.save(context, updated)
        OxaAccessibilityService.instance?.applyLivingPermissions(updated)
    }

    LaunchedEffect(Unit) {
        BrainLinkStatus.refreshFromSettings(context)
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
                        "কৌতূহলে হাত বাড়িয়ে ছুঁয়ে দেখবে, আপনার টাইপিং দেখে " +
                        "প্রতিক্রিয়া দেবে। টাইপ করা লেখা সে পড়ে না, শুধু গতি বোঝে।",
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
                    valueRange = 0.65f..1.25f
                )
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


        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1B2342)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("সার্ভার মস্তিষ্ক (Brain Server)", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text(
                    "শরীর এই ফোনে, মন আপনার সার্ভারে। সার্ভার শুধু নড়াচড়ার " +
                        "সিদ্ধান্ত নেবে — ক্লিক, টাইপ বা অ্যাপ খোলা এখনো নয়। " +
                        "কোড আর টোকেন শুধু এই ফোনেই সুরক্ষিতভাবে (encrypted) থাকবে। " +
                        "সার্ভার বন্ধ থাকলে ও নিজের বুদ্ধিতেই চলবে, থামবে না।",
                    fontSize = 13.sp,
                    color = Color(0xFFC9C4E8)
                )
                Text(BrainLinkStatus.statusBn.value, fontWeight = FontWeight.SemiBold)
                Text(BrainLinkStatus.lastThinkBn.value, fontSize = 13.sp)
                Text(BrainLinkStatus.lastTapBn.value, fontSize = 13.sp)
                OutlinedTextField(
                    value = brainUrl,
                    onValueChange = { brainUrl = it },
                    label = { Text("Brain server-এর ঠিকানা") },
                    placeholder = { Text("https://your-brain.onrender.com") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = brainCode,
                    onValueChange = { brainCode = it },
                    label = { Text("জোড়া দেওয়ার কোড (pairing code)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            val normalized = BrainProtocol.normalizeBaseUrl(brainUrl)
                            if (normalized == null) {
                                brainNote = "ঠিকানাটা ঠিক মনে হচ্ছে না। " +
                                    "https:// দিয়ে পুরো ঠিকানা দিন।"
                            } else if (brainCode.isBlank()) {
                                brainNote = "জোড়া দেওয়ার কোডটা লিখুন।"
                            } else {
                                brainUrl = normalized
                                persistBrainSettings()
                                BrainLinkStatus.busy.value = true
                                brainNote = "জোড়া দেওয়া হচ্ছে… সার্ভার ঘুমিয়ে থাকলে একটু সময় লাগতে পারে।"
                                uiScope.launch {
                                    try {
                                        BrainServerClient(context)
                                            .register(normalized, brainCode)
                                        brainNote = "হয়ে গেছে! এখন ও সার্ভারের মন নিয়ে চলবে।"
                                    } catch (e: Exception) {
                                        brainNote = e.message
                                            ?: "জোড়া দেওয়া যায়নি। আবার চেষ্টা করুন।"
                                    } finally {
                                        BrainLinkStatus.busy.value = false
                                        BrainLinkStatus.refreshFromSettings(context)
                                        OxaAccessibilityService.instance
                                            ?.refreshBrainSettings()
                                    }
                                }
                            }
                        },
                        enabled = !BrainLinkStatus.busy.value &&
                            brainUrl.isNotBlank() && brainCode.isNotBlank(),
                        modifier = Modifier.weight(1f)
                    ) { Text("জোড়া দিন (pair)") }
                    OutlinedButton(
                        onClick = {
                            BrainLinkStatus.busy.value = true
                            uiScope.launch {
                                try {
                                    BrainServerClient(context).unpair()
                                    brainCode = ""
                                    brainNote = "জোড়া খুলে দেওয়া হয়েছে। " +
                                        "ও এখন নিজের বুদ্ধিতে চলবে।"
                                } catch (e: Exception) {
                                    brainNote = e.message
                                        ?: "জোড়া খোলা যায়নি। আবার চেষ্টা করুন।"
                                } finally {
                                    BrainLinkStatus.busy.value = false
                                    BrainLinkStatus.refreshFromSettings(context)
                                    OxaAccessibilityService.instance
                                        ?.refreshBrainSettings()
                                }
                            }
                        },
                        enabled = !BrainLinkStatus.busy.value &&
                            BrainLinkStatus.paired.value,
                        modifier = Modifier.weight(1f)
                    ) { Text("জোড়া খুলুন (unpair)") }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("সার্ভার মস্তিষ্ক চালু")
                    Switch(
                        checked = brainEnabled,
                        onCheckedChange = {
                            brainEnabled = it
                            persistBrainSettings(enabled = it)
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("মাঝে মাঝে কথা বলতে পারবে (খুব কম)")
                    Switch(
                        checked = brainSpeech,
                        onCheckedChange = {
                            brainSpeech = it
                            persistBrainSettings(speech = it)
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("চোখ (eyes / vision)")
                    Switch(
                        checked = brainVision,
                        onCheckedChange = {
                            brainVision = it
                            persistBrainSettings(vision = it)
                        }
                    )
                }
                Text(
                    "চোখ চালু থাকলে সার্ভার চাইলে Oxa স্ক্রিনের লেখা/বোতামের " +
                        "তালিকা (accessibility scan) সার্ভারে পাঠাবে, যাতে ও বুঝতে " +
                        "পারে স্ক্রিনে কী আছে। পাসওয়ার্ড বা আপনার টাইপ করা লেখা " +
                        "কখনো পাঠানো হয় না। ছবি (screenshot) শুধু সার্ভার বিশেষভাবে " +
                        "চাইলে, খুব কমই পাঠানো হবে। বন্ধ করলে ও অন্ধের মতো শুধু " +
                        "নিজের বুদ্ধিতে ঘুরবে।",
                    fontSize = 13.sp,
                    color = Color(0xFFC9C4E8)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("নিরাপদ জায়গায় হাত দিয়ে চাপ (tap)")
                    Switch(
                        checked = brainTap,
                        onCheckedChange = {
                            brainTap = it
                            persistBrainSettings(tap = it)
                        }
                    )
                }
                Text(
                    "সতর্কতা: চালু থাকলে সার্ভার বললে Oxa হেঁটে গিয়ে হাত বাড়িয়ে " +
                        "নিরাপদ বোতামে চাপ দিতে পারবে (মিনিটে সর্বোচ্চ ৩ বার)। " +
                        "পাসওয়ার্ড, পেমেন্ট/ব্যাংক, মুছে ফেলা, পাঠানো, কল, কেনা, " +
                        "নিশ্চিত করা বা সেটিংস-নিরাপত্তা জাতীয় জায়গায় ও কখনোই " +
                        "চাপ দেবে না — ফোন নিজে যাচাই করে আটকে দেবে।",
                    fontSize = 13.sp,
                    color = Color(0xFFFFD166)
                )
                Text(
                    "ঠিকানা https:// হতে হবে; http:// হলে Android আটকে দিতে পারে।",
                    fontSize = 13.sp,
                    color = Color(0xFFC9C4E8)
                )
                if (brainNote.isNotBlank()) {
                    Text(brainNote, color = Color(0xFF22D3EE))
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
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("প্রক্সি সেটিংস আর নেই", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(
                    "আগের প্রক্সি সার্ভারের ঠিকানা/মডেল/API চাবি বসানোর জায়গা " +
                        "তুলে দেওয়া হয়েছে। এখন সব ভাবনা শুধু উপরের মূল brain " +
                        "server-এই হয় — ওখানে জোড়া দিলেই Oxa চলবে।",
                    fontSize = 13.sp,
                    color = Color(0xFFC9C4E8)
                )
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
