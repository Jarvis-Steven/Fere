package com.fere.assistant

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import java.util.Locale

data class FerePalette(
    val name: String,
    val background: Color,
    val primary: Color,
    val surface: Color,
    val text: Color,
    val buttonText: Color,
    val dark: Boolean = false
)

class MainActivity : ComponentActivity() {

    private var tts: TextToSpeech? = null
    private var voiceReady = false

    private val prefs by lazy {
        getSharedPreferences("fere_preferences", MODE_PRIVATE)
    }

    private var connected by mutableStateOf(false)
    private var mode by mutableStateOf("Guided")
    private var page by mutableStateOf("Home")
    private var message by mutableStateOf(
        "Hello! How can I help you today?"
    )

    private var command by mutableStateOf("")
    private var themeIndex by mutableStateOf(0)
    private var mascotIndex by mutableStateOf(0)
    private var voiceEnabled by mutableStateOf(true)
    private var reduceMotion by mutableStateOf(false)

    private var onboardingComplete by mutableStateOf(false)

    private var profileName by mutableStateOf("")
    private var profileAge by mutableStateOf("Prefer not to say")
    private var profileNeeds by mutableStateOf(setOf<String>())

    private val history = mutableStateListOf<String>()

    private val palettes = listOf(
        FerePalette(
            "Friendly Sky",
            Color(0xFFF5FAFF),
            Color(0xFF2469AD),
            Color(0xFFE0F0FC),
            Color(0xFF19324A),
            Color.White
        ),
        FerePalette(
            "Warm Sunshine",
            Color(0xFFFFFBF2),
            Color(0xFFF5CB5C),
            Color(0xFFFFF0CC),
            Color(0xFF42311F),
            Color(0xFF42311F)
        ),
        FerePalette(
            "Midnight Companion",
            Color(0xFF111827),
            Color(0xFF87CEEB),
            Color(0xFF243449),
            Color(0xFFF0F6FF),
            Color(0xFF111827),
            true
        ),
        FerePalette(
            "Dark Mile",
            Color.Black,
            Color.White,
            Color(0xFF262626),
            Color.White,
            Color.Black,
            true
        )
    )

    private val mascotColors = listOf(
        Color(0xFF87CEEB),
        Color(0xFFB7A4E8),
        Color(0xFF91D9B0),
        Color(0xFFFFBAA3),
        Color(0xFFF5D76E),
        Color(0xFFEFA5C5)
    )

    private val colorNames = listOf(
        "Sky Blue",
        "Lavender",
        "Mint Green",
        "Peach",
        "Sunshine",
        "Rose Pink"
    )

    private val speechLauncher =
        registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            if (result.resultCode == RESULT_OK) {
                val spoken=FereTaskRouter.speechCandidate(
                    result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS).orEmpty()
                )
                if(spoken.isNullOrBlank()) message="No speech received. Try again."
                else if(FereTaskRouter.isLocalSpeech(spoken)) executeCommand(spoken)
                else {
                    command=spoken
                    message = "I heard: $spoken. Check the words, then tap Send."
                }
            } else {
                message = "Voice input cancelled."
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        onboardingComplete =
            prefs.getBoolean("onboarding_complete", false)

        profileName =
            prefs.getString("profile_name", "") ?: ""

        profileAge =
            prefs.getString(
                "profile_age",
                "Prefer not to say"
            ) ?: "Prefer not to say"

        profileNeeds =
            prefs.getStringSet(
                "profile_needs",
                emptySet()
            )?.toSet() ?: emptySet()

        themeIndex = prefs.getInt("theme", 0)
            .coerceIn(0, palettes.lastIndex)

        mascotIndex = prefs.getInt("mascot", 0)
            .coerceIn(0, mascotColors.lastIndex)

        mode = prefs.getString("mode", "Guided")
            ?: "Guided"

        voiceEnabled = prefs.getBoolean("voice", true)
        reduceMotion = prefs.getBoolean("motion", false)

        try {
            val saved = JSONArray(
                prefs.getString("history", "[]") ?: "[]"
            )

            for (i in 0 until saved.length()) {
                history.add(saved.getString(i))
            }
        } catch (_: Exception) {
            // Invalid local history is ignored.
        }

        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.getDefault()
                tts?.setSpeechRate(0.78f)
                voiceReady = true
            }
        }

        setContent {
            val p = palettes[themeIndex]

            val scheme = if (p.dark) {
                darkColorScheme(
                    primary = p.primary,
                    onPrimary = p.buttonText,
                    background = p.background,
                    onBackground = p.text,
                    surface = p.surface,
                    onSurface = p.text
                )
            } else {
                lightColorScheme(
                    primary = p.primary,
                    onPrimary = p.buttonText,
                    background = p.background,
                    onBackground = p.text,
                    surface = p.surface,
                    onSurface = p.text
                )
            }

            MaterialTheme(colorScheme = scheme) {

                if (onboardingComplete) {
                    FereApp()
                } else {
                    OnboardingScreen()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        mode = prefs.getString("mode", "Guided") ?: "Guided"
        connected = FereAccessibilityService.instance != null
        try {
            val saved = JSONArray(prefs.getString("history", "[]") ?: "[]")
            history.clear()
            for (i in 0 until saved.length()) history.add(saved.optString(i))
        } catch (_: Exception) {}
    }

    private fun savePreferences() {
        prefs.edit()
            .putInt("theme", themeIndex)
            .putInt("mascot", mascotIndex)
            .putString("mode", mode)
            .putBoolean("voice", voiceEnabled)
            .putBoolean("motion", reduceMotion)
            .apply()
    }

    private fun record(entry: String) {
        history.add(0, entry)
        while (history.size > 100) {
            history.removeAt(history.lastIndex)
        }
        prefs.edit()
            .putString("history", JSONArray(history).toString())
            .apply()
    }

    private fun speak(text: String) {
        message = text

        if (voiceReady && voiceEnabled) {
            tts?.speak(
                text,
                TextToSpeech.QUEUE_ADD,
                null,
                System.nanoTime().toString()
            )
        }

        Toast.makeText(
            this,
            text,
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun listen() {
        try {
            val intent = Intent(
                RecognizerIntent.ACTION_RECOGNIZE_SPEECH
            ).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )

                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE,
                    Locale.getDefault().toLanguageTag()
                )

                putExtra(
                    RecognizerIntent.EXTRA_PROMPT,
                    "Talk to FERE"
                )
            }

            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            speechLauncher.launch(intent)

        } catch (_: Exception) {
            speak(
                "Voice recognition is unavailable. " +
                        "You can type your request instead."
            )
        }
    }

    private fun executeCommand(input: String) {
        command = ""
        FereTaskRouter.modeSelection(input)?.let {
            mode=it
            savePreferences()
            message="Mode: $it"
            return
        }
        tts?.stop()
        val service = FereAccessibilityService.instance
        if (service != null) {
            // Shared dispatcher handles all local and online requests for both entry points.
            message = "FERE is handling your request. Check the floating companion."
            service.submitRequest(input,mode)
            return
        }
        // Simple explicit launches and local information still work without Accessibility.
        val request = FereTaskRouter.resolve(input)
        when (request.kind) {
            FereTaskRouter.Kind.APP -> {
                val app=LocalAppCommands.find(this,request.value)
                val ok=app!=null && LocalAppCommands.open(this,app)
                speak(if(ok) "Opening ${app?.name}." else "I couldn't open that app.")
            }
            FereTaskRouter.Kind.INFO -> speak(PhoneTaskActions.info(this,request.value))
            FereTaskRouter.Kind.STOP -> speak("Stopped. You're in control.")
            FereTaskRouter.Kind.GREETING -> speak("Hello! I'm FERE, your digital companion.")
            FereTaskRouter.Kind.CLARIFY -> speak(request.value)
            FereTaskRouter.Kind.WEB_SEARCH,FereTaskRouter.Kind.YOUTUBE_SEARCH,
            FereTaskRouter.Kind.MAP_SEARCH,FereTaskRouter.Kind.MAP_DIRECTIONS,FereTaskRouter.Kind.PLAY_SEARCH ->
                speak(if(PhoneTaskActions.search(this,request.kind,request.value)) "Opening search." else "I couldn't open search.")
            FereTaskRouter.Kind.DIAL,FereTaskRouter.Kind.SMS ->
                speak(if(PhoneTaskActions.dialOrText(this,request.value,request.kind==FereTaskRouter.Kind.SMS))
                    "Review the number and take the final action yourself." else "I couldn't open that app.")
            else -> {
                // Do not guess or silently downgrade Guided when the service is disabled.
                speak("Enable FERE Accessibility Assistant to use floating guidance, then repeat your request.")
                try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (_: Exception) {}
            }
        }
    }

    @Composable
    private fun Mascot() {

        val transition = rememberInfiniteTransition(
            label = "FereIdle"
        )

        val bounce by transition.animateFloat(
            initialValue = 0f,
            targetValue = 8f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    1000,
                    easing = FastOutSlowInEasing
                ),
                repeatMode = RepeatMode.Reverse
            ),
            label = "Bounce"
        )

        val color = mascotColors[mascotIndex]

        Canvas(
            modifier = Modifier.size(200.dp)
        ) {
            val cx = size.width / 2
            val cy = size.height / 2 -
                    if (reduceMotion) 0f else bounce.dp.toPx()

            val unit = size.width / 180f

            drawCircle(
                color, 12 * unit,
                Offset(cx - 67 * unit, cy + 15 * unit)
            )
            drawCircle(
                color, 12 * unit,
                Offset(cx + 67 * unit, cy + 15 * unit)
            )
            drawCircle(
                color, 13 * unit,
                Offset(cx - 24 * unit, cy + 58 * unit)
            )
            drawCircle(
                color, 13 * unit,
                Offset(cx + 24 * unit, cy + 58 * unit)
            )

            drawCircle(
                color, 58 * unit,
                Offset(cx, cy)
            )

            drawCircle(
                Color.Black, 5 * unit,
                Offset(cx - 18 * unit, cy - 3 * unit)
            )
            drawCircle(
                Color.Black, 5 * unit,
                Offset(cx + 18 * unit, cy - 3 * unit)
            )
        }
    }

    @Composable
    private fun FereApp() {
        val p = palettes[themeIndex]

        Scaffold(
            containerColor = p.background,
            bottomBar = {
                NavigationBar(
                    containerColor = p.surface
                ) {
                    listOf("Home", "History", "Settings")
                        .forEach { tab ->
                            NavigationBarItem(
                                selected = page == tab,
                                onClick = { page = tab },
                                icon = {
                                    Text(
                                        when (tab) {
                                            "Home" -> "⌂"
                                            "History" -> "◷"
                                            else -> "⚙"
                                        },
                                        fontSize = 24.sp
                                    )
                                },
                                label = { Text(tab) }
                            )
                        }
                }
            }
        ) { padding ->

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                horizontalAlignment =
                    Alignment.CenterHorizontally
            ) {

                when (page) {
                    "Home" -> HomeScreen()
                    "History" -> HistoryScreen()
                    "Settings" -> SettingsScreen()
                }
            }
        }
    }

    @Composable
    private fun HomeScreen() {

        val p = palettes[themeIndex]

        Text(
            "fere.",
            fontSize = 38.sp,
            color = p.text
        )

        Text(
            if (connected) "Assistant ready"
            else "Accessibility service disconnected",
            color = p.text
        )

        Mascot()

        Text(
            message,
            fontSize = 19.sp,
            color = p.text
        )

        Spacer(Modifier.height(20.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement =
                Arrangement.SpaceEvenly
        ) {
            listOf(
                "Guided", "Autonomous", "Advisory"
            ).forEach { item ->

                FilterChip(
                    selected = mode == item,
                    onClick = {
                        mode = item
                        savePreferences()
                    },
                    label = { Text(item) }
                )
            }
        }

        Spacer(Modifier.height(20.dp))

        Button(
            onClick = { listen() },
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp),
            shape = RoundedCornerShape(20.dp)
        ) {
            Text("Start speaking", fontSize = 18.sp)
        }

        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = command,
            onValueChange = { command = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Type your request") }
        )

        Spacer(Modifier.height(8.dp))

        Button(
            onClick = {
                executeCommand(command)
            },
            enabled = command.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Send")
        }

        TextButton(
            onClick = {
                executeCommand("open display settings")
            }
        ) {
            Text("Try: Open display settings")
        }

        if (!connected) {
            OutlinedButton(
                onClick = {
                    startActivity(
                        Intent(
                            Settings.ACTION_ACCESSIBILITY_SETTINGS
                        )
                    )
                }
            ) {
                Text("Enable Accessibility")
            }
        }

        OutlinedButton(
            onClick = {
                val service = FereAccessibilityService.instance

                if (service != null) {

                    service.showCompanion()

                    startActivity(
                        Intent(Settings.ACTION_SETTINGS)
                    )

                } else {
                    speak("Please enable FERE accessibility first.")

                    startActivity(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Launch Floating FERE")
        }

        TextButton(
            onClick = {
                FereAccessibilityService.instance?.hideCompanion()
            }
        ) {
            Text("Hide Floating FERE")
        }

        TextButton(
            onClick = {
                executeCommand("stop")
            }
        ) {
            Text("Stop assistance")
        }
    }

    @Composable
    private fun HistoryScreen() {

        Text(
            "Activity History",
            fontSize = 28.sp
        )

        Spacer(Modifier.height(16.dp))

        if (history.isEmpty()) {
            Text("No activity recorded yet.")
        }

        history.forEach { item ->

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 5.dp)
            ) {
                Text(
                    item,
                    modifier = Modifier.padding(16.dp)
                )
            }
        }

        TextButton(
            onClick = {
                history.clear()
                prefs.edit()
                    .remove("history")
                    .apply()
            }
        ) {
            Text("Clear history")
        }
    }

    @Composable
    private fun SettingsScreen() {

        Text("Settings", fontSize = 28.sp)

        OutlinedButton(
            onClick = {
                onboardingComplete = false
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Edit accessibility profile")
        }

        Spacer(Modifier.height(16.dp))

        Text("Application theme", fontSize = 20.sp)

        palettes.forEachIndexed { index, palette ->

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment =
                    Alignment.CenterVertically
            ) {

                RadioButton(
                    selected = themeIndex == index,
                    onClick = {
                        themeIndex = index
                        savePreferences()
                    }
                )

                Text(palette.name)
            }
        }

        HorizontalDivider()

        Spacer(Modifier.height(16.dp))

        Text("Customize FERE", fontSize = 20.sp)

        Mascot()

        colorNames.forEachIndexed { index, name ->

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment =
                    Alignment.CenterVertically
            ) {

                RadioButton(
                    selected = mascotIndex == index,
                    onClick = {
                        mascotIndex = index
                        savePreferences()
                    }
                )

                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .background(
                            mascotColors[index],
                            RoundedCornerShape(12.dp)
                        )
                )

                Spacer(Modifier.width(12.dp))

                Text(name)
            }
        }

        HorizontalDivider()

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment =
                Alignment.CenterVertically
        ) {
            Text(
                "Voice narration",
                modifier = Modifier.weight(1f)
            )

            Switch(
                checked = voiceEnabled,
                onCheckedChange = {
                    voiceEnabled = it
                    if (!it) tts?.stop()
                    savePreferences()
                }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment =
                Alignment.CenterVertically
        ) {
            Text(
                "Reduce motion",
                modifier = Modifier.weight(1f)
            )

            Switch(
                checked = reduceMotion,
                onCheckedChange = {
                    reduceMotion = it
                    savePreferences()
                }
            )
        }

        OutlinedButton(
            onClick = {
                startActivity(
                    Intent(
                        Settings.ACTION_ACCESSIBILITY_SETTINGS
                    )
                )
            }
        ) {
            Text("Accessibility permissions")
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    @Composable
    private fun OnboardingScreen() {

        val p = palettes[themeIndex]

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(p.background)
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {

            Mascot()

            Text(
                "Welcome to FERE",
                fontSize = 30.sp,
                color = p.text
            )

            Text(
                "Let's personalize your experience.",
                color = p.text
            )

            Spacer(Modifier.height(24.dp))

            OutlinedTextField(
                value = profileName,
                onValueChange = { profileName = it },
                label = { Text("Your name (optional)") },
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(20.dp))

            Text(
                "What is your age group?",
                fontSize = 20.sp,
                color = p.text
            )

            listOf(
                "Under 18",
                "18–35",
                "36–59",
                "60 and above",
                "Prefer not to say"
            ).forEach { age ->

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment =
                        Alignment.CenterVertically
                ) {

                    RadioButton(
                        selected = profileAge == age,
                        onClick = { profileAge = age }
                    )

                    Text(age, color = p.text)
                }
            }

            HorizontalDivider()

            Spacer(Modifier.height(20.dp))

            Text(
                "How can FERE assist you?",
                fontSize = 20.sp,
                color = p.text
            )

            Text(
                "Optional. Select all that apply.",
                color = p.text
            )

            listOf(
                "Blindness or low vision",
                "Hearing difficulties",
                "Speech or communication difficulties",
                "Limited hand or arm mobility",
                "Difficulty using technology",
                "Reading or language difficulties"
            ).forEach { need ->

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment =
                        Alignment.CenterVertically
                ) {

                    Checkbox(
                        checked = need in profileNeeds,
                        onCheckedChange = { checked ->
                            profileNeeds = if (checked) {
                                profileNeeds + need
                            } else {
                                profileNeeds - need
                            }
                        }
                    )

                    Text(
                        need,
                        color = p.text,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(Modifier.height(24.dp))

            Button(
                onClick = { finishOnboarding() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                shape = RoundedCornerShape(20.dp)
            ) {
                Text("Let's get started")
            }

            TextButton(
                onClick = {
                    profileName = ""
                    profileAge = "Prefer not to say"
                    profileNeeds = emptySet()
                    finishOnboarding()
                }
            ) {
                Text("Continue without personalization")
            }

            Text(
                "Your profile is stored locally on this device.",
                fontSize = 12.sp,
                color = p.text
            )
        }
    }

    private fun finishOnboarding() {

        if ("Hearing difficulties" in profileNeeds) {
            voiceEnabled = false
        }

        if ("Difficulty using technology" in profileNeeds) {
            mode = "Guided"
        }

        prefs.edit()
            .putString("profile_name", profileName)
            .putString("profile_age", profileAge)
            .putStringSet("profile_needs", profileNeeds)
            .putBoolean("onboarding_complete", true)
            .apply()

        savePreferences()

        message = if (profileName.isBlank()) {
            "Hello! How can I help you today?"
        } else {
            "Hello, ${profileName.trim()}! How can I help you?"
        }

        page = "Home"
        onboardingComplete = true
    }
}
