package com.fere.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityWindowInfo
import android.content.Intent
import android.app.KeyguardManager
import android.provider.Settings
import org.json.JSONArray
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import com.fere.assistant.FereTaskRouter.Kind
import com.fere.assistant.FereTaskRouter.Route
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.HapticFeedbackConstants
import android.util.DisplayMetrics
import android.content.pm.ApplicationInfo
import org.json.JSONObject
import java.net.URL
import java.net.HttpURLConnection
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ScrollView
import java.util.Locale

data class FereStep(
    val instruction: String,
    val targets: List<String> = emptyList(),
    val autoAdvance: Boolean = false
)

class FereAccessibilityService : AccessibilityService() {
    companion object {
        var instance: FereAccessibilityService? = null
            private set
    }

    private val handler = Handler(Looper.getMainLooper())
    private val wm get() = getSystemService(WINDOW_SERVICE) as WindowManager
    private val prefs by lazy { getSharedPreferences("fere_preferences", MODE_PRIVATE) }
    private var highlight: View? = null
    private var highlightBounds: Rect? = null
    private var highlightedLabel: String? = null
    private var companionEnabled = false
    private var expanded = false
    private var inputOpen = false
    private var idleMessage = ""
    private var floatingGeneration = 0
    private var pendingAction: String? = null
    private val fadeIdleThought=Runnable { fadeThoughtIfIdle() }
    private var companionView: View? = null
    private var tts: TextToSpeech? = null
    private var voiceReady = false
    private var pendingSpeech: String? = null
    private var steps = emptyList<FereStep>()
    private var stepIndex = 0
    private var title = ""
    private var sessionMode = "Advisory"
    private var targetPackage: String? = null
    private var sessionActive = false
    private var completed = false
    private var allowTryGuided = false
    private var fixedPackage: String? = null
    private var mascotX = -1
    private var mascotY = -1
    private var thoughtView: View? = null
    private var thoughtText: TextView? = null
    private var thoughtParams: WindowManager.LayoutParams? = null
    private var mascotParams: WindowManager.LayoutParams? = null
    private var recoveryMessage = ""
    private var recoveryTarget: String? = null
    private var recoveryKind = ""
    private var recoveryPending = false
    private var recoveryGeneration = 0
    private var recoveryStarted = 0L
    private var recoveryWasVisible = false
    private var lastRecoveryRequest = 0L
    private var googleScanBusy = false
    private var lastGoogleScan = 0L
    private var googleStage = "waiting"
    private var googleMessage = ""
    private var googleReady = false
    private var googleDoneRequested = false
    private var googleScanScheduled = false
    private var googleUnknownSince = 0L
    private var lastGoogleOpen = 0L
    private data class GoogleSnapshot(val packageName: String, val labels: Map<String, Rect>, val formUrl: Boolean? = null)
    private data class GooglePage(val id: String, val heading: String, val message: String,
                                  val targets: List<String> = emptyList())
    private val googleScanEvent = Runnable {
        googleScanScheduled = false
        if (isFormTask()) requestFormScan() else requestGoogleScan()
    }
    private var dragging = false
    private var fullThought = false
    private var stepStartedAt = 0L
    private var status = ""

    private var advancePending = false
    private var stepGeneration = 0
    private val refresh = object : Runnable {
        override fun run() {
            if (!companionEnabled) return
            if (inputOpen || phoneAdjusting) {
                handler.postDelayed(this, 3200)
                return
            }
            if (companionView == null) createCompanionView()
            if (sessionActive) {
                if (phonePlan != null) requestPhoneScan()
                else if (isFormTask()) requestFormScan()
                else if (isGoogleTask()) requestGoogleScan()
                else if (recoveryKind.isNotEmpty()) checkRecovery()
                else if (sessionMode == "Guided") checkTarget()
            }
            if (companionEnabled && (sessionActive || companionView == null))
                handler.postDelayed(this, if (isFormTask() || phonePlan != null) 2200L else 3200L)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // Chrome can remain the application window while FERE or the keyboard has focus.
        serviceInfo = serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        tts = TextToSpeech(this) { result ->
            if (result == TextToSpeech.SUCCESS) {
                tts?.language = Locale.getDefault()
                tts?.setSpeechRate(0.78f)
                voiceReady = true
                pendingSpeech?.let { speak(it) }
            }
        }
    }

    private fun speak(text: String) {
        if (!prefs.getBoolean("voice", true)) return
        if (!voiceReady) {
            pendingSpeech = text
            return
        }
        pendingSpeech = null
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, System.nanoTime().toString())
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (inputOpen) return
        if (sessionActive && phonePlan != null) {
            if (event != null && permittedPhonePackage(phoneRoute,event.packageName?.toString().orEmpty()) &&
                event.eventType in setOf(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                    AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, AccessibilityEvent.TYPE_VIEW_SCROLLED)) {
                handler.removeCallbacks(phoneScanEvent)
                handler.postDelayed(phoneScanEvent,400)
            }
            return
        }
        if (sessionActive && (isGoogleTask() || isFormTask())) {
            if (event == null) return
            // Debounce browser content changes; no synchronous tree queries here.
            if (event.packageName?.toString() == "com.android.chrome" &&
                event.eventType in setOf(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                    AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, AccessibilityEvent.TYPE_VIEW_CLICKED,
                    AccessibilityEvent.TYPE_VIEW_SCROLLED) && !googleScanScheduled) {
                googleScanScheduled = true
                handler.postDelayed(googleScanEvent, 400)
            }
            return
        }
        if (!sessionActive || recoveryKind.isNotEmpty() || sessionMode != "Guided" || advancePending) return
        if (event?.eventType != AccessibilityEvent.TYPE_VIEW_CLICKED) return
        val step = steps.getOrNull(stepIndex) ?: return
        val label = highlightedLabel ?: return
        if (!step.autoAdvance || event.packageName?.toString() != targetPackage) return
        val node = event.source ?: return
        if (node.isPassword || node.isEditable) return
        val matches = node.text?.toString().equals(label, true) ||
            node.contentDescription?.toString().equals(label, true)
        if (!matches) return
        val expectedIndex = stepIndex
        val generation = stepGeneration
        advancePending = true
        handler.postDelayed({
            if (generation != stepGeneration) return@postDelayed
            advancePending = false
            if (sessionActive && sessionMode == "Guided" && stepIndex == expectedIndex &&
                rootInActiveWindow?.packageName?.toString() == targetPackage &&
                findElement(label) == null) {
                nextStep()
            }
        }, 1200)
    }

    override fun onInterrupt() {
        stopGuidance()
    }

    override fun onDestroy() {
        hideCompanion()
        handler.removeCallbacksAndMessages(null)
        clearHighlight()
        tts?.shutdown()
        instance = null
        super.onDestroy()
    }

    fun findElement(label: String): AccessibilityNodeInfo? {
        if (label.isBlank()) return null
        val root = rootInActiveWindow ?: return null
        return root.findAccessibilityNodeInfosByText(label).firstOrNull {
            it.isVisibleToUser && !it.isPassword && !it.isEditable &&
                (it.text?.toString().equals(label, true) ||
                    it.contentDescription?.toString().equals(label, true))
        }
    }

    fun highlightElement(label: String): Boolean {
        val node = findElement(label) ?: return false
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        return highlightBoundsFor(label, bounds)
    }

    private fun highlightBoundsFor(label: String, bounds: Rect): Boolean {
        if (bounds.isEmpty) return false
        if (highlight != null && bounds == highlightBounds && highlightedLabel == label) return true
        clearHighlight()
        val border = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setStroke(dp(4), Color.rgb(36, 105, 173))
            cornerRadius = dp(10).toFloat()
        }
        val view = View(this).apply {
            background = border
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val params = WindowManager.LayoutParams(
            bounds.width(), bounds.height(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = bounds.left
            y = bounds.top
        }
        return try {
            wm.addView(view, params)
            highlight = view
            highlightBounds = Rect(bounds)
            highlightedLabel = label
            placeThought()
            handler.postDelayed({
                if (highlight === view && !sessionActive) clearHighlight()
            }, 10000)
            true
        } catch (_: Exception) { false }
    }

    fun clearHighlight() {
        highlight?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        highlight = null
        highlightBounds = null
        highlightedLabel = null
    }

    fun clickDisplaySetting(): Boolean {
        if (rootInActiveWindow?.packageName?.toString() != "com.android.settings") return false
        return clickKnown(findElement("Display & touch") ?: findElement("Display"))
    }

    fun clickPracticeElement(label: String): Boolean {
        if (label !in setOf("Certificates", "Income certificate")) return false
        if (rootInActiveWindow?.packageName?.toString() != "com.fere.assistant") return false
        if (findElement("FERE practice portal") == null) return false
        return clickKnown(findElement(label))
    }

    private fun clickKnown(initial: AccessibilityNodeInfo?): Boolean {
        var node = initial ?: return false
        while (!node.isClickable) node = node.parent ?: return false
        if (node.isPassword || node.isEditable) return false
        clearHighlight()
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun refreshLoop() {
        handler.removeCallbacks(refresh)
        handler.post(refresh)
    }

    fun showCompanion() {
        companionEnabled = true
        expanded = false
        createCompanionView()
        refreshLoop()
    }

    fun hideCompanion() {
        stepGeneration++
        floatingGeneration++
        handler.removeCallbacks(fadeIdleThought)
        thoughtView?.animate()?.cancel()
        phonePlan = null
        phoneAdjusting = false
        phoneOpened = false
        phoneHighlighted = false
        handler.removeCallbacks(phoneScanEvent)
        inputOpen = false
        idleMessage = ""
        pendingAction = null
        sessionActive = false
        completed = false
        steps = emptyList()
        resetRecovery()
        companionEnabled = false
        advancePending = false
        pendingSpeech = null
        tts?.stop()
        clearHighlight()
        handler.removeCallbacks(refresh)
        handler.removeCallbacks(googleScanEvent)
        googleScanScheduled = false
        removeCompanionView()
    }

    fun startGuidance(
        taskTitle: String,
        taskSteps: List<FereStep>,
        requestedMode: String,
        expectedPackage: String? = null
    ) {
        if (taskSteps.isEmpty()) return
        hideCompanion()
        title = taskTitle.take(80)
        steps = taskSteps.take(12)
        stepIndex = 0
        targetPackage = expectedPackage
        fixedPackage = expectedPackage
        allowTryGuided = requestedMode == "Guided"
        sessionMode = if (requestedMode == "Guided" && expectedPackage != null)
            "Guided" else "Advisory"
        sessionActive = true
        companionEnabled = true
        expanded = false
        stepStartedAt = android.os.SystemClock.elapsedRealtime()
        status = if (requestedMode != sessionMode)
            "Advisory for this task; I'll stay with you." else ""
        if (isFormTask()) {
            formDone.clear()
            formEmptyScans=0
            formManualReview=false
            formHistory.clear()
            formCurrent = null
            formReview = false
            formNextPage = false
            formVerified = false
            formReadRequested = true
            formReselect = false
            lastGoogleScan = 0L
            sessionMode = if (allowTryGuided) "Guided" else "Advisory"
            formHasHighlight = false
            formMessage = "Looking at the form in Chrome."
            createCompanionView()
            speak(formMessage)
        } else if (isGoogleTask()) {
            googleStage = "waiting"
            googleHeading = "Waiting for browser"
            googleMessage = "Waiting for Google to load. I'll check the actual page."
            googleReady = false
            googleDoneRequested = false
            googleUnknownSince = android.os.SystemClock.elapsedRealtime()
            lastGoogleScan = 0L
            lastGoogleOpen = android.os.SystemClock.elapsedRealtime()
            sessionMode = "Waiting"
            createCompanionView()
            speak(googleMessage)
        } else showStep(status)
        refreshLoop()
    }

    fun stopGuidance() {
        hideCompanion()
    }

    private fun currentInstruction(): String = steps.getOrNull(stepIndex)?.instruction.orEmpty()

    private fun showStep(prefix: String = "") {
        stepGeneration++
        advancePending = false
        resetRecovery()
        clearHighlight()
        stepStartedAt = android.os.SystemClock.elapsedRealtime()
        status = prefix
        if (sessionMode == "Guided" && steps[stepIndex].targets.isEmpty()) {
            sessionMode = "Advisory"
            status = "I'll guide this part verbally and in text."
        }
        expanded = false
        createCompanionView()
        speak(listOf(status, currentInstruction(), "Tap me when done.")
            .filter { it.isNotBlank() }.joinToString(" "))
    }

    private fun setStatus(value: String) {
        status = value
        updateThought()
    }

    private fun checkTarget() {
        val step = steps.getOrNull(stepIndex) ?: return
        val pkg = rootInActiveWindow?.packageName?.toString()
        val permitted = pkg == targetPackage &&
            (pkg != "com.fere.assistant" || findElement("FERE practice portal") != null)
        val found = if (permitted)
            step.targets.firstOrNull { highlightElement(it) } else null
        if (found != null) {
            setStatus("Highlighted: " + found)
            return
        }
        clearHighlight()
        if (android.os.SystemClock.elapsedRealtime() - stepStartedAt >= 15000L) {
            fallback("I can't highlight this control yet. Tap me and choose Can't find for another route.")
        } else {
            setStatus("Looking…")
        }
    }

    private fun tryHighlightHere() {
        if (!sessionActive || !allowTryGuided) return
        val step = steps.getOrNull(stepIndex) ?: return
        if (step.targets.isEmpty()) {
            setRecovery("manual_step", "This step needs your manual confirmation. Tap me when done.")
            return
        }
        val pkg = rootInActiveWindow?.packageName?.toString()
        if (pkg == null || pkg == "com.android.systemui" ||
            pkg.contains("permissioncontroller") || pkg.contains("inputmethod") ||
            (pkg == "com.fere.assistant" && findElement("FERE practice portal") == null) ||
            (fixedPackage != null && pkg != fixedPackage)) {
            setRecovery("manual", "Open the intended app or page first, then tap me to recheck.")
            return
        }
        targetPackage = pkg
        resetRecovery()
        sessionMode = "Guided"
        stepStartedAt = android.os.SystemClock.elapsedRealtime()
        setStatus("Looking for the suggested control…")
        createCompanionView()
        checkTarget()
    }

    private fun fallback(reason: String) {
        if (!sessionActive) return
        sessionMode = "Advisory"
        clearHighlight()
        setRecovery("manual", reason)
    }

    private fun nextStep() {
        if (!sessionActive) return
        if (phonePlan != null) { advancePhone(1); return }
        if (isFormTask()) {
            nextFormQuestion()
            return
        }
        if (isGoogleTask()) {
            googleDoneRequested = true
            requestGoogleScan(force = true)
            return
        }
        if (recoveryKind == "manual_step") {
            resetRecovery()
        } else if (recoveryKind.isNotEmpty()) {
            if (recoveryTarget != null && findElement(recoveryTarget!!) != null) {
                speak("That option is still on screen. Try it first, then tap Done.")
                return
            }
            finishRecovery()
            return
        }
        if (stepIndex + 1 >= steps.size) {
            showIdleMessage("Guidance finished. Check the result in the app.")
            return
        }
        stepIndex++
        showStep()
    }

    private fun previousStep() {
        if (!sessionActive) return
        if (phonePlan != null) { advancePhone(-1); return }
        if (isFormTask()) {
            val previous=formHistory.lastOrNull()
            if(previous!=null) {
                formHistory.removeAt(formHistory.lastIndex)
                formDone.remove(previous.key)
                formCurrent=previous
                formReview=false
                formManualReview=false
                formNextPage=false
                formHasHighlight=false
                stepGeneration++
                clearHighlight()
                formMessage="Scroll back to the previous question. I'll locate it again."
                createCompanionView()
                speak(formMessage)
                requestFormScan(force=true)
            } else speak("There is no earlier confirmed question yet.")
            return
        }
        if (isGoogleTask()) {
            googleMessage = "Use the browser's Back button if you want to revisit the previous page. I'll check again."
            createCompanionView()
            speak(googleMessage)
            return
        }
        if (stepIndex <= 0) return
        stepIndex--
        showStep()
    }

    private fun isGoogleTask(): Boolean = title == "Create a Google Account"

    private fun resetRecovery() {
        recoveryGeneration++
        recoveryKind = ""
        recoveryMessage = ""
        recoveryTarget = null
        recoveryWasVisible = false
        recoveryPending = false
        fullThought = false
    }

    private fun setRecovery(kind: String, message: String, target: String? = null) {
        if (recoveryKind == kind && recoveryMessage == message && recoveryTarget == target) return
        recoveryGeneration++
        recoveryPending = false
        clearHighlight()
        recoveryKind = kind
        recoveryMessage = message
        recoveryTarget = target
        recoveryWasVisible = false
        recoveryStarted = android.os.SystemClock.elapsedRealtime()
        expanded = false
        createCompanionView()
        speak(message)
    }

    private fun activePackage(): String? = rootInActiveWindow?.packageName?.toString()

    // The browser's actual visible heading determines the task state, never
    // the index of a pre-written list. Only fixed labels are retained locally.
    private val googleKnownLabels = setOf(
        "Stay signed out", "Use without an account", "Continue without an account",
        "Add account to device", "Create account", "Create an account", "Sign up",
        "For my personal use", "For myself", "For personal use", "Personal use",
        "For my child", "To manage my business", "For work or my business",
        "Enter your name", "What's your name?", "First name", "Last name",
        "Basic information", "Enter your birthday and gender", "Month", "Gender",
        "Choose your Gmail address", "Choose a Gmail address", "Create your own Gmail address",
        "Choose how you'll sign in", "Use your existing email", "Create a Gmail address",
        "Choose your username", "Choose a username", "Create a strong password",
        "Create your password", "Show password", "Verify your phone number",
        "Verify your email", "Verify it's you", "Confirm you're not a robot",
        "Prove you're not a robot", "Add phone number", "Add a phone number", "Add recovery email",
        "Add a recovery email", "Privacy and Terms", "Review your account info",
        "Review your account information", "You're all set", "Account created",
        "Next", "Continue", "Search or type URL", "Search or type web address"
    ).associateBy { it.lowercase(Locale.ROOT) }

    @Suppress("DEPRECATION")
    private fun readGoogleSnapshot(knownLabels: Map<String,String> = googleKnownLabels, scanForm: Boolean = false): GoogleSnapshot {
        val root = rootInActiveWindow ?: return GoogleSnapshot("", emptyMap())
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg != "com.android.chrome") {
            root.recycle()
            return GoogleSnapshot(pkg, emptyMap())
        }
        val found = linkedMapOf<String, Rect>()
        var formUrl: Boolean? = null
        val queue = java.util.ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        val beginning = android.os.SystemClock.elapsedRealtime()
        var visited = 0
        try {
            // One bounded traversal, on a worker, instead of many searches on UI thread.
            while (queue.isNotEmpty() && visited < 160 &&
                android.os.SystemClock.elapsedRealtime() - beginning < 550L) {
                val node = queue.removeFirst()
                visited++
                try {
                    if (scanForm && node.isVisibleToUser && !node.isPassword &&
                        node.viewIdResourceName?.endsWith("/url_bar") == true) {
                        // Inspect only Chrome's address bar to scope the demo; do not retain the URL.
                        val address = node.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                            .removePrefix("https://").removePrefix("http://")
                        if (address.startsWith("docs.google.com/forms") ||
                            address.startsWith("forms.gle")) formUrl = true
                        else if (address.contains(".") && !address.startsWith("docs.google.com") &&
                            !address.contains(" ")) formUrl = false
                    }
                    if (node.isVisibleToUser && !node.isEditable && !node.isPassword) {
                        val values = listOf(node.text, node.contentDescription)
                        for (value in values) {
                            val key = value?.toString()?.trim()?.replace('’', '\'')?.lowercase(Locale.ROOT)
                            val normalized = if (scanForm) key?.replace(Regex("\\s+"), " ")
                                ?.trim()?.removeSuffix(" required")?.trim()?.trimEnd('*', ',')?.trim()
                                else key
                            val label = knownLabels[normalized ?: continue] ?: continue
                            val bounds = Rect()
                            node.getBoundsInScreen(bounds)
                            if (!bounds.isEmpty && label !in found) found[label] = bounds
                        }
                    }
                    if (!node.isPassword && !node.isEditable) {
                        for (i in 0 until minOf(node.childCount, 24)) {
                            if (queue.size >= 160) break
                            node.getChild(i)?.let { queue.add(it) }
                        }
                    }
                } finally { node.recycle() }
            }
        } finally {
            while (queue.isNotEmpty()) queue.removeFirst().recycle()
        }
        return GoogleSnapshot(pkg, found, formUrl)
    }

    // Live browser form session: no predefined questions, options, or total count.
    private val formDone=mutableSetOf<String>()
    private val formHistory=mutableListOf<LiveFormReader.Field>()
    private var formCurrent: LiveFormReader.Field?=null
    private var formReview=false
    private var formEmptyScans=0
    private var formManualReview=false
    private var formNextPage=false
    private var formVerified=false
    private var formReadRequested=false
    private var formReselect=false
    private var formMessage=""
    private var formHasHighlight=false
    private fun formMode()=if(allowTryGuided) "Guided" else "Advisory"
    private fun isFormTask()=title=="Live form guidance"

    @Suppress("DEPRECATION")
    private fun formBrowserRoot(): AccessibilityNodeInfo? {
        val active = rootInActiveWindow
        val pkg = active?.packageName?.toString().orEmpty()
        if (pkg == "com.android.chrome") return active
        active?.recycle()
        // Do not scan Chrome behind unrelated foreground applications.
        if (pkg.isNotEmpty() && pkg != packageName && !pkg.contains("inputmethod") &&
            pkg != "com.android.systemui") return null
        for (window in windows) {
            if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val root = window.root ?: continue
            if (root.packageName?.toString() == "com.android.chrome") return root
            root.recycle()
        }
        return null
    }

    private fun formHeader(): String {
        val mode=if(allowTryGuided && !formHasHighlight) "Guided · locating" else formMode()
        return when {
            formReview -> "${formMode()} · Review"
            formNextPage -> "${formMode()} · Next page"
            formCurrent!=null -> "$mode · Question ${formDone.size+1}"
            else -> "$mode · Scan form"
        }
    }

    @Suppress("DEPRECATION")
    private fun requestFormScan(force:Boolean=false) {
        if(!sessionActive || !isFormTask() || googleScanBusy || inputOpen) return
        val now=android.os.SystemClock.elapsedRealtime()
        if(!force && now-lastGoogleScan<1600L) return
        googleScanBusy=true
        lastGoogleScan=now
        val generation=stepGeneration
        val verifiedBefore=formVerified
        Thread {
            val snapshot=try {
                val root=formBrowserRoot()
                if(root==null) LiveFormReader.Snapshot(emptyList(),null,null,false,false)
                else try {
                    val (w,h)=screenSize()
                    LiveFormReader.read(root,w,h,resources.displayMetrics.density,verifiedBefore)
                } finally { root.recycle() }
            } catch (_:Exception) { LiveFormReader.Snapshot(emptyList(),null,null,false,false) }
            handler.post {
                googleScanBusy=false
                if(!sessionActive || !isFormTask() || generation!=stepGeneration || inputOpen) return@post
                applyFormSnapshot(snapshot)
            }
        }.start()
    }

    private fun updateForm(message:String,narration:String?=null,forceUi:Boolean=false) {
        val changed=formMessage!=message
        formMessage=message
        sessionMode=formMode()
        if(changed || forceUi) createCompanionView()
        if(narration!=null) speak(narration)
        else if(changed) speak(message)
    }

    private fun applyFormSnapshot(snapshot:LiveFormReader.Snapshot) {
        val oldHighlight=formHasHighlight
        if(!snapshot.browserVisible || !snapshot.verifiedForm) {
            clearHighlight()
            formHasHighlight=false
            // Transitional scans can be empty while the keyboard or browser loads.
            // Keep confirmed progress but don't highlight or name anything from a stale screen.
            updateForm("Keep the form open in Chrome. I can't detect its controls on this screen yet.",forceUi=oldHighlight)
            return
        }
        if(snapshot.confirmation && formVerified) {
            showIdleMessage("The form shows a response confirmation. Guidance finished.")
            return
        }
        formVerified=true
        if(formManualReview) {
            val submit=snapshot.submit
            formHasHighlight=allowTryGuided && submit!=null && highlightBoundsFor("Submit",submit)
            if(!formHasHighlight) clearHighlight()
            updateForm("Review your answers. Tap Submit on the form yourself if ready. Tap me, then Done to finish.",forceUi=oldHighlight!=formHasHighlight)
            return
        }
        val visible=snapshot.fields
        val available=visible.filter { it.key !in formDone }
        val oldKey=formCurrent?.key
        var current=oldKey?.let { key -> visible.firstOrNull { it.key==key } }
        if(formReselect || oldKey==null || formNextPage || formReview) {
            current=available.firstOrNull()
            formReselect=false
            if(formNextPage && current!=null) formNextPage=false
            if(formReview && current!=null) formReview=false
        }
        // If current question scrolled away, never invent the next label and
        // never silently mark the previous answer completed.
        if(current==null && formCurrent!=null && !formReview && !formNextPage) {
            clearHighlight()
            formHasHighlight=false
            updateForm("The current question isn't visible. Scroll back, or tap Done if you finished it. Can't find rescans the visible questions.",forceUi=oldHighlight)
            return
        }
        if(current!=null) {
            formEmptyScans=0
            formCurrent=current
            formReview=false
            formNextPage=false
            val b=Rect(current.bounds)
            val (w,h)=screenSize()
            formHasHighlight=allowTryGuided && b.intersect(0,0,w,h) && highlightBoundsFor(current.label ?: "Form control",b)
            if(!formHasHighlight) clearHighlight()
            val message=(if(formHasHighlight) "Highlighted. " else "")+current.instruction()+" Tap me, then Done."
            val reread=formReadRequested
            formReadRequested=false
            val names=visible.mapNotNull { it.label }.distinct().take(8)
            val choices=current.options.take(8)
            val narration=if(reread) {
                val intro=if(names.isEmpty()) "I found ${visible.size} visible answer controls." else "Visible questions: ${names.joinToString(", ")}."
                "$intro $message"+if(choices.isNotEmpty()) " Visible choices: ${choices.joinToString(", ")}." else ""
            } else if(oldKey!=current.key && choices.isNotEmpty()) "$message Visible choices: ${choices.joinToString(", ")}." else null
            if(oldKey!=current.key || oldHighlight!=formHasHighlight || reread)
                android.util.Log.d("FERE_FORM","visible=${visible.size} remaining=${available.size} highlighted=$formHasHighlight")
            updateForm(message,narration,oldHighlight!=formHasHighlight || oldKey!=current.key)
            return
        }
        formCurrent=null
        val submit=snapshot.submit
        val next=snapshot.next
        if(submit!=null || (snapshot.endMarker && next==null)) {
            formEmptyScans=0
            formReview=true
            formNextPage=false
            formHasHighlight=allowTryGuided && submit!=null && highlightBoundsFor("Submit",submit)
            if(!formHasHighlight) clearHighlight()
            updateForm(if(submit!=null) "I can see Submit. Review your answers, then tap Submit yourself if ready. Tap me, then Done to finish."
                else "I found the form footer. Review your answers. Tap Next if there is another page, or Submit yourself if ready. Tap me, then Done to finish.",forceUi=oldHighlight!=formHasHighlight)
        } else if(next!=null) {
            formEmptyScans=0
            formReview=false
            formNextPage=true
            formHasHighlight=allowTryGuided && highlightBoundsFor("Next",next)
            if(!formHasHighlight) clearHighlight()
            updateForm("I see Next. Review this page and tap Next yourself. I'll check the new page.",forceUi=oldHighlight!=formHasHighlight)
        } else {
            formReview=false
            formNextPage=false
            clearHighlight()
            formHasHighlight=false
            formEmptyScans=(formEmptyScans+1).coerceAtMost(4)
            updateForm(if(formEmptyScans>=3) "No new question detected. If you're at the end, tap me, then Review form. Otherwise scroll to the next question."
                else "Scroll down slowly to show the next question. I'll look for it.",forceUi=oldHighlight)
        }
    }

    private fun reviewFormManually() {
        if(!isFormTask() || !sessionActive) return
        formManualReview=true
        formReview=true
        formNextPage=false
        formCurrent=null
        formHasHighlight=false
        clearHighlight()
        expanded=false
        updateForm("Review your answers. Tap Submit on the form yourself if ready. Tap me, then Done to finish.",forceUi=true)
        requestFormScan(force=true)
    }

    private fun nextFormQuestion() {
        if(formReview) {
            showIdleMessage("Form assistance finished. Your answers and submission are yours.")
            return
        }
        if(formNextPage) {
            speak("Tap Next on the form yourself. I'll look for questions on the new page.")
            requestFormScan(force=true)
            return
        }
        val current=formCurrent
        if(current==null) {
            speak("No new question detected. If you are at the end, tap Review form. Otherwise scroll to the next question.")
            requestFormScan(force=true)
            return
        }
        formDone.add(current.key)
        formHistory.add(current)
        formCurrent=null
        formHasHighlight=false
        formReselect=true
        stepGeneration++
        clearHighlight()
        expanded=false
        formMessage="Checking the visible form for the next question."
        createCompanionView()
        requestFormScan(force=true)
    }

    private fun identifyGooglePage(labels: Set<String>): GooglePage? {
        fun has(vararg names: String) = names.any { it in labels }
        return when {
            has("Stay signed out", "Use without an account", "Continue without an account") ->
                GooglePage("chrome_setup", "Browser setup",
                    "To create the account in your browser, choose the option to continue without signing in to Chrome.",
                    listOf("Stay signed out","Use without an account","Continue without an account"))
            has("Basic information", "Enter your birthday and gender") ->
                GooglePage("basic", "Basic information",
                    "Enter your birthday and choose your gender. Then tap Next.",
                    listOf("Month","Gender","Next"))
            has("Create a strong password","Create your password","Show password") ->
                GooglePage("password", "Password", "Choose a password privately. Continue when you are ready.")
            has("Verify your phone number","Verify your email","Verify it's you","Confirm you're not a robot","Prove you're not a robot") ->
                GooglePage("verify", "Verification", "Follow Google's verification prompt yourself. Never share verification codes.")
            has("Add phone number","Add a phone number","Add recovery email","Add a recovery email") ->
                GooglePage("recovery", "Recovery information", "Review Google's recovery information options and decide what to provide.")
            has("Privacy and Terms","Review your account info","Review your account information") ->
                GooglePage("review", "Review", "Review Google's information and terms. Continue only if you agree.")
            has("You're all set","Account created") ->
                GooglePage("confirmation", "Confirmation", "Google appears to be showing a confirmation. Check it before finishing.")
            has("Choose your Gmail address","Choose a Gmail address","Choose how you'll sign in","Create a Gmail address",
                "Create your own Gmail address","Use your existing email","Choose your username","Choose a username") ->
                GooglePage("address", "Account address", "Choose an available address or use your existing email if offered. Then tap Next.", listOf("Next"))
            has("For my personal use","For myself","For personal use","Personal use","For my child","To manage my business","For work or my business") ->
                GooglePage("type", "Account type", "Choose the type of account you need.", listOf("For my personal use","For myself","For personal use","Personal use"))
            has("Enter your name","What's your name?","First name","Last name") ->
                GooglePage("name", "Your name", "Enter your name. Then tap Next.", listOf("Next"))
            has("Create account","Create an account","Sign up") ->
                GooglePage("create", "Create account", "Tap Create account to begin.", listOf("Create account","Create an account","Sign up"))
            else -> null
        }
    }

    private fun requestGoogleScan(force: Boolean = false) {
        if (!sessionActive || !isGoogleTask() || googleScanBusy || inputOpen) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && now-lastGoogleScan < 2200L) return
        googleScanBusy = true
        lastGoogleScan = now
        val generation = stepGeneration
        Thread {
            val snapshot = try { readGoogleSnapshot() } catch (_: Exception) { GoogleSnapshot("",emptyMap()) }
            handler.post {
                googleScanBusy = false
                if (!sessionActive || !isGoogleTask() || generation != stepGeneration || inputOpen) return@post
                applyGoogleSnapshot(snapshot)
            }
        }.start()
    }

    private var googleHeading = "Waiting for browser"
    private fun applyGoogleSnapshot(snapshot: GoogleSnapshot) {
        val page = if (snapshot.packageName == "com.android.chrome") identifyGooglePage(snapshot.labels.keys) else null
        val done = googleDoneRequested
        googleDoneRequested = false
        if (page == null) {
            clearHighlight()
            if (snapshot.packageName.contains("inputmethod")) return
            if (googleStage != "waiting") {
                googleUnknownSince = android.os.SystemClock.elapsedRealtime()
                googleReady = false
            }
            val waited = android.os.SystemClock.elapsedRealtime() - googleUnknownSince
            val message = if (waited < 30000L)
                "Waiting for Google to load. I'll check the actual page."
            else if (snapshot.packageName != "com.android.chrome" && snapshot.packageName.isNotEmpty())
                "Open the Google account page in Chrome. I'll wait."
            else "I can't identify this page yet. If it's blank, wait for it to load. Tap me to recheck or reopen the account page."
            updateGooglePage("waiting", "Waiting for browser", "Waiting", message, done)
            return
        }
        if (done && page.id == "confirmation" && googleStage == "confirmation") {
            showIdleMessage("Guidance finished. Check Google's confirmation yourself.")
            return
        }
        if (page.id != googleStage) googleReady = false
        // Done can request a Next highlight on a recognised form, but does not
        // advance the stage. Only an observed page change does that.
        if (done && page.id == googleStage && page.id in setOf("basic","name","address"))
            googleReady = true
        val preferred = if (googleReady) listOf("Next","Continue") else page.targets
        val target = preferred.firstOrNull { it in snapshot.labels }
        val guided = allowTryGuided && target != null &&
            highlightBoundsFor(target, snapshot.labels.getValue(target))
        if (!guided) clearHighlight()
        val message = when {
            googleReady && target != null -> "If you've completed this form, tap $target. I'll check the next page."
            page.id == "basic" -> "Choose your birth month, enter day and year, then choose gender. Tap Next when ready."
            page.id == "chrome_setup" && target != null -> "Chrome is setting up. Tap $target to continue in the browser without signing into Chrome."
            else -> page.message
        }
        updateGooglePage(page.id, page.heading, if (guided) "Guided" else if (allowTryGuided) "Guided · finding" else "Advisory", message, done)
    }

    private fun updateGooglePage(id: String, heading: String, activeMode: String, message: String, repeat: Boolean) {
        val changed = googleStage != id || googleMessage != message || sessionMode != activeMode || googleHeading != heading
        val speakChanged = googleStage != id || googleMessage != message
        googleStage = id
        googleHeading = heading
        sessionMode = activeMode
        googleMessage = message
        if (changed) createCompanionView()
        if (speakChanged || repeat) speak(message)
    }

    private fun recoverGoogle() {
        googleReady = false
        googleDoneRequested = false
        requestGoogleScan(force = true)
    }

    private fun openAccountPage() {
        if (!sessionActive || !isGoogleTask()) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now-lastGoogleOpen < 15000L) {
            speak("Chrome is still loading. I'll keep checking the page.")
            return
        }
        lastGoogleOpen = now
        googleUnknownSince = now
        googleReady = false
        clearHighlight()
        updateGooglePage("waiting","Waiting for browser","Waiting","Opening Google's account page. I'll wait for it to load.",false)
        try {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://accounts.google.com/")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (_: Exception) {
            updateGooglePage("waiting","Waiting for browser","Waiting","Open Chrome and enter accounts.google.com, then tap me to recheck.",false)
        }
    }

    private fun checkRecovery() {
        val label = recoveryTarget ?: return
        val pkg = activePackage()
        if (pkg != targetPackage && !(isGoogleTask() && pkg == "com.android.chrome")) {
            clearHighlight()
            return
        }
        if (findElement(label) != null) {
            recoveryWasVisible = true
            if (allowTryGuided) highlightElement(label)
        } else {
            clearHighlight()
            // A generic target disappearing could mean scrolling, not completion.
            // Wait until the user confirms with Done.
        }
    }

    private fun finishRecovery() {
        val wasTarget = recoveryKind == "target_alternative"
        resetRecovery()
        if (wasTarget) {
            nextStep()
            return
        }
        if (allowTryGuided && targetPackage != null && steps[stepIndex].targets.isNotEmpty())
            sessionMode = "Guided"
        showStep("Let's continue.")
    }

    private val aliases = mapOf(
        "compose" to listOf("New message", "New email", "Write"),
        "search" to listOf("Search", "Find", "Search settings"),
        "settings" to listOf("Settings", "Preferences"),
        "menu" to listOf("Menu", "More options", "Navigation menu"),
        "display" to listOf("Display", "Display & touch", "Display and touch"),
        "create account" to listOf("Create account", "Create an account", "Sign up"),
        "next" to listOf("Next", "Continue"),
        "send" to listOf("Send", "Send message")
    )

    // Only fixed, common navigation labels may be sent to the optional recovery
    // request. Never scrape text values, screen images, emails, or field contents.
    private val standardLabels = listOf(
        "Menu", "More options", "Navigation menu", "Search", "Settings",
        "Preferences", "Compose", "New message", "New email", "Write",
        "Home", "Back", "Next", "Continue", "Display", "Display & touch",
        "Certificates", "Income certificate", "Create account", "Create an account", "Sign up"
    )

    private fun recoverCurrent() {
        if (!sessionActive) return
        if (phonePlan != null) { recoverPhone(); return }
        if (isFormTask()) {
            formManualReview=false
            formEmptyScans=0
            formReadRequested=true
            formReselect=true
            formCurrent=null
            formReview=false
            formNextPage=false
            clearHighlight()
            speak("I'll recheck the questions actually visible on this page.")
            requestFormScan(force=true)
            return
        }
        if (isGoogleTask()) {
            recoverGoogle()
            return
        }
        val step = steps.getOrNull(stepIndex) ?: return
        if (step.targets.isEmpty()) {
            setRecovery("manual_step", "This step needs your own input. Tap me to Repeat, go back to the previous step, or Done when ready.")
            return
        }
        val pkg = activePackage()
        if (pkg == null || pkg == "com.fere.assistant" && findElement("FERE practice portal") == null ||
            pkg == "com.android.systemui" || pkg.contains("permissioncontroller") || pkg.contains("inputmethod") ||
            fixedPackage != null && pkg != fixedPackage) {
            setRecovery("manual", "Open the app you're working in, then tap me and choose Can't find again.")
            return
        }
        targetPackage = pkg
        val possible = (step.targets + step.targets.flatMap { aliases[it.lowercase(Locale.ROOT)] ?: emptyList() }).distinct()
        val match = possible.firstOrNull { findElement(it) != null }
        if (match != null) {
            setRecovery("target_alternative", "I found $match. Tap it to continue, then I'll recheck the screen.", match)
            return
        }
        val controls = standardLabels.filter { findElement(it) != null }.take(12)
        if (controls.isNotEmpty()) {
            // Local safe options before cloud help.
            val navigation = listOf("More options", "Navigation menu", "Menu", "Search")
                .firstOrNull { it in controls }
            if (navigation != null) {
                setRecovery("alternative", "The expected option isn't visible. Open $navigation to look for it.", navigation)
            } else {
                setRecovery("manual", "That button is missing. Tap me and choose AI route for a suggestion using standard navigation labels.")
            }
        } else {
            setRecovery("manual", "No usable navigation labels are exposed. Scroll the page, or open its menu if available, then choose Can't find again.")
        }
    }

    private fun askAiRecovery() {
        if (!sessionActive || recoveryPending || isGoogleTask()) return
        val pkg = activePackage() ?: return
        if (pkg == "com.android.systemui" || pkg.contains("permissioncontroller") || pkg.contains("inputmethod") ||
            (pkg == "com.fere.assistant" && findElement("FERE practice portal") == null) ||
            (fixedPackage != null && pkg != fixedPackage)) return
        val controls = standardLabels.filter { findElement(it) != null }.take(12)
        if (controls.isEmpty()) {
            speak("There are no standard navigation labels I can share. Try scrolling and recheck.")
            return
        }
        if (System.currentTimeMillis() - lastRecoveryRequest < 8000L) {
            speak("Please wait a few seconds before asking for another route.")
            return
        }
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) {
            speak("Online recovery is not configured in this build.")
            return
        }
        val generation = stepGeneration
        val task = steps.getOrNull(stepIndex)?.instruction.orEmpty().take(200)
        lastRecoveryRequest = System.currentTimeMillis()
        setRecovery("manual", "Checking another route using standard navigation labels only.")
        recoveryPending = true
        val requestGeneration = recoveryGeneration
        Thread {
            val answer = try {
                val c = URL("http://127.0.0.1:8766/interpret").openConnection() as HttpURLConnection
                try {
                    c.requestMethod = "POST"
                    c.connectTimeout = 10000
                    c.readTimeout = 45000
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    val request = ("Give ADVICE for ONE alternative navigation action; choose a target only from these visible standard controls: " +
                        controls.joinToString(", ") + ". Blocked instruction: " + task).take(500)
                    c.outputStream.use { it.write(JSONObject().put("text", request).toString().toByteArray(Charsets.UTF_8)) }
                    JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                } finally { c.disconnect() }
            } catch (_: Exception) { null }
            handler.post {
                if (!sessionActive || generation != stepGeneration || requestGeneration != recoveryGeneration) return@post
                recoveryPending = false
                if (pkg != activePackage()) {
                    setRecovery("manual", "The screen changed. Choose Can't find to recheck this screen.")
                    return@post
                }
                val step = answer?.optJSONArray("steps")?.optJSONObject(0)
                val target = step?.optString("target", "").orEmpty()
                val instruction = step?.optString("instruction", "").orEmpty().take(160)
                if (target in controls && findElement(target) != null && instruction.isNotBlank()) {
                    targetPackage = pkg
                    setRecovery("alternative", "Try opening $target. Then I'll help you recheck the original step.", target)
                } else {
                    setRecovery("manual", "I couldn't verify another control. Try the app's search or menu, then recheck.")
                }
            }
        }.start()
    }

    /**
     * The dialog is opened only by an explicit tap. It lives in its own task
     * and never launches MainActivity merely to collect a request.
     */
    private fun beginFloatingInput(voice: Boolean) {
        if (inputOpen) return
        val lock = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        if (lock.isDeviceLocked) {
            speak("Unlock your device before using FERE.")
            return
        }
        floatingGeneration++
        pendingAction = null
        if (idleMessage.startsWith("Connecting to FERE")) idleMessage = "Ready for your next request."
        inputOpen = true
        expanded = false
        tts?.stop()
        clearHighlight()
        removeCompanionView()
        try {
            startActivity(Intent(this,FloatingInputActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra("voice",voice)
            })
        } catch (_: Exception) {
            inputOpen = false
            createCompanionView()
            speak("I couldn't open the input box. Open FERE to try again.")
        }
    }

    fun finishFloatingInput(request: String?) {
        if (!inputOpen) return
        inputOpen = false
        if (request.isNullOrBlank()) {
            if (companionEnabled) {
                createCompanionView()
                refreshLoop()
                if(!sessionActive && idleMessage.isNotBlank()) handler.postDelayed(fadeIdleThought,4500L)
            }
            return
        }
        // Let Android dismiss the dialog before launching a destination.
        val generation = floatingGeneration
        handler.postDelayed({
            if (generation == floatingGeneration) handleFloatingCommand(request)
        }, 180L)
    }

    fun showIdleMessage(value: String, narrate: Boolean = true) {
        hideCompanion()
        idleMessage = value.take(500)
        companionEnabled = true
        expanded = false
        createCompanionView()
        if (narrate) speak(value)
        if(!value.startsWith("Connecting to FERE")) {
            // Show brief feedback, long enough to read. Never dismiss an active step.
            handler.postDelayed(fadeIdleThought,(3000L+value.length*40L).coerceIn(4500L,11000L))
        }
    }

    private fun fadeThoughtIfIdle() {
        if(!companionEnabled || sessionActive || inputOpen || pendingAction!=null ||
            idleMessage.startsWith("Connecting to FERE")) return
        if(tts?.isSpeaking==true) {
            handler.postDelayed(fadeIdleThought,1200L)
            return
        }
        idleMessage=""
        completed=false
        status=""
        if(expanded) return // keep the user-opened controls, not old task text
        val bubble=thoughtView ?: return
        val generation=floatingGeneration
        bubble.animate().alpha(0f).setDuration(400L).withEndAction {
            if(generation==floatingGeneration && thoughtView===bubble && !sessionActive && !expanded) {
                removeView(bubble)
                thoughtView=null
                thoughtText=null
                thoughtParams=null
            }
        }.start()
    }

    private fun recordFloating(entry: String) {
        try {
            val old = JSONArray(prefs.getString("history","[]") ?: "[]")
            val history = JSONArray().put(entry)
            for (i in 0 until minOf(old.length(),99)) history.put(old.optString(i))
            prefs.edit().putString("history",history.toString()).apply()
        } catch (_: Exception) {}
    }

    private fun selectedMode() = prefs.getString("mode","Guided") ?: "Guided"

    private fun launchFromService(intent: Intent): Boolean = try {
        startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: Exception) { false }

    private fun guideFromFloating(title: String, steps: List<FereStep>, destination: Intent? = null,
                                  pkg: String? = null, mode: String = selectedMode()) {
        startGuidance(title,steps,mode,pkg)
        recordFloating("Guidance started: $title")
        if (destination != null && !launchFromService(destination))
            showIdleMessage("I couldn't open the destination. Please open it manually.")
    }

    private fun practiceFromFloating(mode: String = selectedMode()) {
        val destination = Intent(this,PublicServicesActivity::class.java)
        if (mode != "Autonomous") {
            guideFromFloating("Income certificate practice",listOf(
                FereStep("Select Certificates.",listOf("Certificates"),true),
                FereStep("Select Income certificate.",listOf("Income certificate"),true),
                FereStep("Review the fictional sample. No real information is submitted."),
                FereStep("Finish practice when ready.")
            ),destination,"com.fere.assistant",mode)
            return
        }
        showIdleMessage("Opening the fictional practice portal.")
        if (!launchFromService(destination)) {
            showIdleMessage("I couldn't open the practice portal.")
            return
        }
        val generation = floatingGeneration
        var attempts = 0
        val action = object : Runnable {
            override fun run() {
                if (generation != floatingGeneration || inputOpen) return
                if (activePackage() == "com.fere.assistant" && findElement("FERE practice portal") != null) {
                    if (findElement("Income certificate practice form") != null) {
                        recordFloating("Autonomous: Income certificate practice form reached")
                        showIdleMessage("The practice form is ready. Review the fictional information yourself.")
                        return
                    }
                    if (findElement("Income certificate") != null) clickPracticeElement("Income certificate")
                    else if (findElement("Certificates") != null) clickPracticeElement("Certificates")
                }
                if (attempts++ < 15) handler.postDelayed(this,1200)
                else showIdleMessage("The practice portal did not reach the expected screen.")
            }
        }
        handler.postDelayed(action,1200)
    }

    /** MainActivity and the floating voice/chat dialog use the exact same dispatcher. */
    fun submitRequest(input: String, preferredMode: String = selectedMode()) {
        FereTaskRouter.modeSelection(input)?.let {
            prefs.edit().putString("mode",it).apply()
            showIdleMessage("Mode set to $it.")
            return
        }
        val text = input.trim().lowercase(Locale.ROOT).replace(Regex("[.!?]+$"),"")
        if (sessionActive) {
            when (text) {
                "done", "next", "next step", "finished", "i'm done", "i am done" -> { nextStep(); createCompanionView(); return }
                "previous", "previous step", "go back a step" -> { previousStep(); createCompanionView(); return }
                "repeat", "repeat step", "say that again" -> { createCompanionView(); speak(displayThought()); return }
                "can't find", "cannot find", "can't find it", "i can't find it" -> { recoverCurrent(); createCompanionView(); return }
                "open it", "open here", "open the screen" -> if (phonePlan != null) { openPhoneRoute(false); return }
                "review form", "finish form" -> if(isFormTask()) { reviewFormManually(); return }
                "alternative", "another way" -> if (phonePlan != null) { openPhoneRoute(true); return }
            }
        }
        val request = FereTaskRouter.resolve(input)
        if (request.kind!=Kind.STOP && (getSystemService(KEYGUARD_SERVICE) as? KeyguardManager)?.isDeviceLocked==true) {
            showIdleMessage("Unlock your phone first, then ask again.")
            return
        }
        val mode = request.mode ?: preferredMode
        android.util.Log.d("FERE_ROUTE","kind=${request.kind}, route=${request.plan?.route}, mode=$mode")
        when(request.kind) {
            Kind.STOP -> showIdleMessage("Stopped. You're in control.")
            Kind.GREETING -> showIdleMessage("Hello! I'm here to help. Ask me to change brightness, open an app, or connect to Wi-Fi.")
            Kind.CLARIFY -> showIdleMessage(request.value)
            Kind.INFO -> showIdleMessage(PhoneTaskActions.info(this,request.value))
            Kind.PHONE -> request.plan?.let { beginPhoneTask(it,mode) }
            Kind.APP -> {
                val app = LocalAppCommands.find(this,request.value)
                if (app == null) {
                    showIdleMessage("I don't have a local shortcut for that app. Try its full name, or search the Play Store.")
                } else {
                    stopGuidance()
                    val ok = LocalAppCommands.open(this,app)
                    if (ok) recordFloating("Opened ${app.name}")
                    showIdleMessage(if (ok) "Opening ${app.name}." else "I couldn't open ${app.name}. It may not be installed.")
                }
            }
            Kind.WEB_SEARCH, Kind.YOUTUBE_SEARCH, Kind.MAP_SEARCH, Kind.MAP_DIRECTIONS, Kind.PLAY_SEARCH -> {
                stopGuidance()
                val ok = PhoneTaskActions.search(this,request.kind,request.value)
                if (ok) recordFloating("Opened search")
                showIdleMessage(if (ok) "I've opened the search results. Choose what you need." else "I couldn't open the search.")
            }
            Kind.DIAL, Kind.SMS -> {
                stopGuidance()
                val ok = PhoneTaskActions.dialOrText(this,request.value,request.kind == Kind.SMS)
                showIdleMessage(if (!ok) "I couldn't open the phone or messaging app."
                    else if (request.kind == Kind.SMS) "Write your message and review it before sending."
                    else "The number is in the dialer. Check it, then press Call yourself.")
            }
            Kind.FORM -> guideFromFloating("Live form guidance",
                listOf(FereStep("Reading the visible form.")),
                pkg="com.android.chrome",mode=if(mode=="Autonomous") "Guided" else mode)
            Kind.ACCOUNT -> guideFromFloating("Create a Google Account",listOf(FereStep("Waiting for Google to load.")),
                Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://accounts.google.com/")),
                "com.android.chrome",if(mode=="Autonomous") "Advisory" else mode)
            Kind.PRACTICE -> practiceFromFloating(mode)
            Kind.UNKNOWN -> askFloatingAi(input)
        }
    }

    // Local phone tasks are separate from browser forms and model advice. Scans
    // never click menus or alter settings; only an explicit numeric brightness
    // request in Autonomous may use a verified slider's accessibility action.
    private var phonePlan: FereTaskRouter.Plan? = null
    private var phoneRoute = Route.NONE
    private var phoneRequestedMode = "Guided"
    private var phoneStepIndex = 0
    private var phoneMessage = ""
    private var phoneOpened = false
    private var phoneHighlighted = false
    private var phoneScanBusy = false
    private var phoneLastScan = 0L
    private var phoneScanStart = 0L
    private var phoneAutoAttempted = false
    private var phoneAdjusting = false
    private var phoneAutoFeedback: String? = null
    private val phoneScanEvent = Runnable { requestPhoneScan() }
    private data class PhoneHit(val label: String, val bounds: Rect,
                                val score: Int, val slider: Boolean = false,
                                val node: AccessibilityNodeInfo? = null)

    private fun phoneHeader(): String {
        val p = phonePlan ?: return ""
        val state = when {
            phoneRequestedMode == "Advisory" -> "Advisory"
            phoneAdjusting -> "Autonomous · adjusting"
            phoneHighlighted -> if (phoneRequestedMode == "Autonomous") "Autonomous · manual fallback" else "Guided"
            !phoneOpened -> "${phoneRequestedMode} · open screen"
            android.os.SystemClock.elapsedRealtime()-phoneScanStart>7000L -> "${phoneRequestedMode} · manual step"
            else -> "${phoneRequestedMode} · locating"
        }
        return "$state · ${phoneStepIndex+1}/${p.steps.size}"
    }

    private fun beginPhoneTask(plan: FereTaskRouter.Plan, requestedMode: String) {
        hideCompanion()
        if (plan.direct) {
            // Explicit navigation commands are independent of guidance mode.
            if (plan.route == Route.SCREENSHOT) {
                val ok=PhoneTaskActions.openRoute(this,plan.route)
                // Keep mascot closed during screenshot to avoid covering it.
                val generation=floatingGeneration
                handler.postDelayed({
                    if (generation==floatingGeneration && !companionEnabled) showIdleMessage(if(ok) "Screenshot requested." else "Screenshot isn't available on this device.")
                },700)
            } else {
                val ok=PhoneTaskActions.openRoute(this,plan.route)
                showIdleMessage(if(ok) "Opening ${plan.title}." else "I couldn't open ${plan.title}. You can open it manually.")
            }
            return
        }
        if(requestedMode=="Autonomous" && plan.brightnessPercent!=null) {
            val pct=plan.brightnessPercent ?: 50
            if(PhoneTaskActions.setManualBrightness(this,pct)) {
                showIdleMessage("Brightness setting changed to about $pct percent.")
                return
            }
        }
        if (requestedMode=="Autonomous" && (plan.timerSeconds!=null || plan.alarmHour!=null) &&
            PhoneTaskActions.schedule(this,plan)) {
            showIdleMessage("I sent the ${plan.title.lowercase(Locale.ROOT)} request to Clock. Check that it is set correctly.")
            return
        }
        phonePlan=plan
        title=plan.title
        phoneRequestedMode=if(requestedMode in setOf("Guided","Advisory","Autonomous")) requestedMode else "Guided"
        sessionMode=phoneRequestedMode
        phoneRoute=plan.route
        phoneStepIndex=0
        phoneOpened=false
        phoneHighlighted=false
        phoneAutoAttempted=false
        phoneAutoFeedback=null
        phoneLastScan=0L
        phoneScanStart=android.os.SystemClock.elapsedRealtime()
        companionEnabled=true
        sessionActive=true
        completed=false
        expanded=false
        steps=plan.steps.map { FereStep(it.instruction,it.labels) }
        phoneMessage=if(phoneRequestedMode=="Advisory")
            "${plan.steps.first().instruction} Tap me, then Open screen if you want me to navigate."
            else plan.steps.first().instruction
        createCompanionView()
        speak(phoneMessage)
        recordFloating("Guidance: ${plan.title}")
        if (phoneRequestedMode!="Advisory") {
            val generation=stepGeneration
            handler.postDelayed({ if(generation==stepGeneration && phonePlan===plan) openPhoneRoute(false) },350)
        }
        refreshLoop()
    }

    private fun setBrightnessNow() {
        val plan=phonePlan ?: return
        val pct=plan.brightnessPercent ?: return
        if(phoneAdjusting) return
        phoneRequestedMode="Autonomous"
        sessionMode="Autonomous"
        expanded=false
        if(PhoneTaskActions.setManualBrightness(this,pct)) {
            showIdleMessage("Brightness setting changed to about $pct percent.")
            return
        }
        phoneAutoAttempted=false
        phoneAutoFeedback=null
        stepGeneration++
        phoneMessage="Adjusting brightness to about $pct percent."
        createCompanionView()
        if(!phoneOpened) openPhoneRoute(false) else requestPhoneScan(force=true)
    }

    private fun openPhoneRoute(alternate: Boolean) {
        if(phoneAdjusting) return
        val p = phonePlan ?: return
        if (alternate) {
            if (p.alternate == Route.NONE) {
                recoverPhone()
                return
            }
            phoneRoute = if (phoneRoute == p.alternate) p.route else p.alternate
        }
        // Cancels any in-flight scan results for the previous screen.
        stepGeneration++
        phoneHighlighted=false
        clearHighlight()
        expanded=false
        phoneOpened=PhoneTaskActions.openRoute(this,phoneRoute)
        if (!phoneOpened && phoneRoute==p.route && p.alternate!=Route.NONE) {
            phoneRoute=p.alternate
            phoneOpened=PhoneTaskActions.openRoute(this,phoneRoute)
        }
        phoneScanStart=android.os.SystemClock.elapsedRealtime()
        phoneLastScan=0L
        android.util.Log.d("FERE_GUIDE","route=$phoneRoute opened=$phoneOpened")
        phoneMessage=if (!phoneOpened)
            "I couldn't open the screen. ${p.steps[phoneStepIndex].recovery.ifBlank { "Open it manually, then tap Can't find to recheck." }}"
            else p.steps[phoneStepIndex].instruction + " Tap me, then Done."
        createCompanionView()
        speak(phoneMessage)
        requestPhoneScan(force=true)
    }

    private fun advancePhone(delta: Int) {
        val p=phonePlan ?: return
        val next=phoneStepIndex+delta
        if(next<0) { speak(phoneMessage); return }
        if(next>=p.steps.size) {
            // User confirms completion; FERE does not claim to verify a toggle/form.
            showIdleMessage("Guidance finished. You're in control of the result.")
            return
        }
        phoneStepIndex=next
        stepIndex=next
        stepGeneration++
        phoneHighlighted=false
        clearHighlight()
        phoneScanStart=android.os.SystemClock.elapsedRealtime()
        phoneLastScan=0L
        phoneMessage=p.steps[next].instruction + " Tap me, then Done."
        expanded=false
        createCompanionView()
        speak(phoneMessage)
        requestPhoneScan(force=true)
    }

    private fun recoverPhone() {
        val p=phonePlan ?: return
        val step=p.steps[phoneStepIndex]
        if (!phoneOpened && phoneRequestedMode!="Advisory") phoneOpened=true // user may have opened it
        phoneScanStart=android.os.SystemClock.elapsedRealtime()
        val alternative=if(p.alternate!=Route.NONE) " Tap Alternative for another route." else ""
        phoneMessage=phoneRecoveryText(p,step).ifBlank { "Look for ${step.labels.firstOrNull() ?: p.title}. Scroll slowly to check the screen." } +
            " ${step.instruction}" + alternative
        createCompanionView()
        speak(phoneMessage)
        requestPhoneScan(force=true)
    }

    private fun phoneRecoveryText(plan: FereTaskRouter.Plan, step: FereTaskRouter.Step): String {
        if (phoneRoute != plan.route) return "Look for ${step.labels.firstOrNull() ?: plan.title} on this alternative screen. Scroll if needed."
        return step.recovery
    }

    private fun permittedPhonePackage(route: Route, pkg: String): Boolean = when(route) {
        Route.QUICK -> pkg == "com.android.systemui"
        Route.ALARM,Route.TIMER -> pkg in setOf("com.google.android.deskclock","com.android.deskclock","com.sec.android.app.clockpackage")
        Route.EMAIL -> pkg in setOf("com.google.android.gm","com.microsoft.office.outlook","com.samsung.android.email.provider")
        Route.MESSAGES -> pkg in setOf("com.google.android.apps.messaging","com.android.messaging","com.samsung.android.messaging")
        Route.PLAY_STORE -> pkg=="com.android.vending"
        Route.CAMERA -> pkg in setOf("com.android.camera","com.android.camera2","com.google.android.GoogleCamera","com.sec.android.app.camera")
        Route.WALLPAPER -> pkg in setOf("com.android.settings","com.google.android.apps.wallpaper","com.android.wallpaper.livepicker","com.samsung.android.app.dressroom")
        else -> pkg in setOf("com.android.settings","com.samsung.android.settings","com.android.systemui")
    }

    @Suppress("DEPRECATION")
    private fun phoneRoot(route: Route): AccessibilityNodeInfo? {
        val root=rootInActiveWindow
        val p=root?.packageName?.toString().orEmpty()
        if(root!=null && permittedPhonePackage(route,p)) return root
        root?.recycle()
        if(p.isNotEmpty() && p!=packageName && !p.contains("inputmethod") && p!="com.android.systemui") return null
        for(window in windows) {
            if(window.type==AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
                window.type==AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
            val candidate=window.root ?: continue
            if(permittedPhonePackage(route,candidate.packageName?.toString().orEmpty())) return candidate
            candidate.recycle()
        }
        return null
    }

    private fun normalizePhoneLabel(s: CharSequence?): String = s?.toString()?.lowercase(Locale.ROOT)
        ?.replace('‑','-')?.replace('–','-')?.replace(Regex("\\s+")," ")?.trim().orEmpty()

    @Suppress("DEPRECATION")
    private fun scanPhoneControl(route: Route, step: FereTaskRouter.Step, wantAuto: Boolean,
                                 wantToggle: Boolean): PhoneHit? {
        val root=phoneRoot(route) ?: return null
        val q=java.util.ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        val (w,h)=screenSize()
        val wanted=step.labels.map { normalizePhoneLabel(it) }
        val started=android.os.SystemClock.elapsedRealtime()
        var visited=0
        var best: PhoneHit?=null
        try {
            while(q.isNotEmpty() && visited<300 && android.os.SystemClock.elapsedRealtime()-started<1300L) {
                val node=q.removeFirst()
                visited++
                try {
                    if(!node.isPassword && node.isVisibleToUser) {
                        val rect=Rect()
                        node.getBoundsInScreen(rect)
                        val id=node.viewIdResourceName?.substringAfterLast('/')?.lowercase(Locale.ROOT).orEmpty()
                        val name=normalizePhoneLabel(node.className)
                        val isRange=node.rangeInfo!=null || name.endsWith("seekbar")
                        // Never read text of editable controls; nearby labels are sufficient.
                        val labels=if(node.isEditable) listOf(normalizePhoneLabel(node.hintText),normalizePhoneLabel(node.contentDescription))
                            else listOf(normalizePhoneLabel(node.text),normalizePhoneLabel(node.contentDescription))
                        val exact=labels.any { it in wanted }
                        val stateLabel=labels.any { actual -> wanted.any { label ->
                            actual.startsWith("$label,") || actual.startsWith("$label:") ||
                                actual in setOf("$label on","$label off","$label enabled","$label disabled")
                        } }
                        var brightnessAncestor=false
                        if(step.slider && isRange && !id.contains("brightness")) {
                            var ancestor=node.parent
                            repeat(4) {
                                val a=ancestor
                                if(a!=null) {
                                    val aid=a.viewIdResourceName.orEmpty().lowercase(Locale.ROOT)
                                    if(aid.contains("brightness")) brightnessAncestor=true
                                    ancestor=a.parent
                                    a.recycle()
                                }
                            }
                            ancestor?.recycle()
                        }
                        val brightnessId=(id.contains("brightness") || brightnessAncestor) &&
                            (isRange || id.contains("slider") || id.contains("seekbar"))
                        val resourceMatch=step.resourceIds.any { it==id } && (id!="slider" || route==Route.QUICK && isRange)
                        var score=when {
                            step.slider && isRange && (brightnessId || exact || stateLabel) -> 120
                            step.slider && brightnessId -> 100
                            step.slider && resourceMatch -> 75
                            step.slider && (exact || stateLabel) -> 40
                            !step.slider && exact -> 90
                            !step.slider && stateLabel -> 75
                            !step.slider && resourceMatch -> 65
                            else -> 0
                        }
                        if(node.isClickable) score+=if(score>0) 5 else 0
                        if(score>0 && rect.intersect(0,0,w,h) && rect.height()<=h/2 &&
                            (best==null || score>best!!.score ||
                                score==best!!.score && rect.width().toLong()*rect.height() < best!!.bounds.width().toLong()*best!!.bounds.height())) {
                            best?.node?.recycle()
                            // Only retain a strictly identified brightness range node for an explicit Autonomous numeric request.
                            val verifiedSlider=wantAuto && step.slider && isRange && (brightnessId || exact || stateLabel)
                            val verifiedTile=wantToggle && route==Route.QUICK && (exact || stateLabel) &&
                                node.isCheckable && node.isClickable &&
                                node.actionList.any { it.id==AccessibilityNodeInfo.ACTION_CLICK }
                            val retained=if(verifiedSlider || verifiedTile) AccessibilityNodeInfo.obtain(node) else null
                            best=PhoneHit(step.labels.firstOrNull() ?: "Control",Rect(rect),score,step.slider,retained)
                        }
                    }
                    if(!node.isPassword && !node.isEditable) for(i in (minOf(node.childCount,45)-1) downTo 0) {
                        if(q.size>=300) break
                        node.getChild(i)?.let { q.addFirst(it) }
                    }
                } finally { node.recycle() }
            }
        } catch (_: Exception) {
            best?.node?.recycle()
            best=null
        } finally { while(q.isNotEmpty()) q.removeFirst().recycle() }
        return best
    }

    // Exactly one user-requested adjustment; no blind tap or retry loops.
    @Suppress("DEPRECATION")
    private fun adjustVerifiedBrightness(n:AccessibilityNodeInfo, route:Route, plan:FereTaskRouter.Plan, pct:Int):Boolean {
        val target=n.rangeInfo
        val expected=target?.let { it.min+(it.max-it.min)*(pct/100f) }
        if(target!=null && expected!=null && target.max>target.min &&
            kotlin.math.abs(target.current-expected)<=((target.max-target.min)*0.025f).coerceAtLeast(0.001f)) {
            showIdleMessage("Brightness is already about $pct percent.")
            return true
        }
        val generation=stepGeneration
        val retained=AccessibilityNodeInfo.obtain(n)
        phoneAdjusting=true
        fun finish(accepted:Boolean) {
            handler.postDelayed({
                try {
                    if(generation!=stepGeneration || phonePlan!==plan) return@postDelayed
                    phoneAdjusting=false
                    val range=if(accepted && retained.refresh()) retained.rangeInfo else null
                    val verified=range!=null && range.max>range.min &&
                        kotlin.math.abs((range.current-range.min)/(range.max-range.min)*100f-pct)<=5f
                    if(verified) showIdleMessage("Brightness slider is now about $pct percent.")
                    else {
                        phoneMessage=if(accepted) "Android accepted the adjustment, but I couldn't verify $pct percent. Check the slider, then tap Done."
                            else "Automatic adjustment was blocked. Check the slider or tap Allow brightness."
                        phoneAutoFeedback=phoneMessage
                        createCompanionView()
                        speak(phoneMessage)
                    }
                } finally { retained.recycle() }
            },650L)
        }
        if(target!=null && expected!=null && target.max>target.min &&
            n.actionList.any { it.id==AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id }) {
            val ok=try { n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,expected) }) } catch (_:Exception) { false }
            if(ok) { finish(true); return true }
        }
        // Samsung ranges may not implement SET_PROGRESS. Use only the freshly
        // verified horizontal brightness control in the active Quick Settings window.
        val active=rootInActiveWindow
        val foreground=try { active!=null && active.packageName?.toString()=="com.android.systemui" && active.windowId==n.windowId }
            finally { active?.recycle() }
        val r=Rect(); n.getBoundsInScreen(r)
        val (w,h)=screenSize()
        if(android.os.Build.VERSION.SDK_INT>=24 && route==Route.QUICK && foreground &&
            (serviceInfo.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES) != 0 &&
            n.isVisibleToUser && r.left>=0 && r.top>=0 && r.right<=w && r.bottom<=h &&
            r.width()>=dp(100) && r.width()>=r.height()*2 && r.height()>0) {
            val inset=dp(10).coerceAtMost(r.width()/4)
            val fraction=if(resources.configuration.layoutDirection==View.LAYOUT_DIRECTION_RTL) 1f-pct/100f else pct/100f
            val x=r.left+inset+(r.width()-2*inset)*fraction
            val path=Path().apply { moveTo(x,r.exactCenterY()) }
            val gesture=GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path,0,100)).build()
            clearHighlight()
            removeCompanionView()
            val sent=try { dispatchGesture(gesture,object:GestureResultCallback() {
                override fun onCompleted(gestureDescription:GestureDescription?) { finish(true) }
                override fun onCancelled(gestureDescription:GestureDescription?) { finish(false) }
            },handler) } catch (_:Exception) { false }
            if(sent) return true
            createCompanionView()
        }
        phoneAdjusting=false
        retained.recycle()
        return false
    }

    private fun requestPhoneScan(force: Boolean=false) {
        val plan=phonePlan ?: return
        if(!sessionActive || inputOpen || phoneScanBusy || phoneAdjusting || phoneRequestedMode=="Advisory" || !phoneOpened) return
        val step=plan.steps.getOrNull(phoneStepIndex) ?: return
        if(step.labels.isEmpty() && step.resourceIds.isEmpty()) return
        val now=android.os.SystemClock.elapsedRealtime()
        if(!force && now-phoneLastScan<1600L) return
        phoneLastScan=now
        phoneScanBusy=true
        val generation=stepGeneration
        val route=phoneRoute
        val auto=phoneRequestedMode=="Autonomous" && plan.brightnessPercent!=null && !phoneAutoAttempted
        val toggle=phoneRequestedMode=="Autonomous" && plan.desiredOn!=null && !phoneAutoAttempted &&
            plan.title in setOf("Flashlight","Dark theme","Battery saver")
        Thread {
            val hit=try { scanPhoneControl(route,step,auto,toggle) } catch (_: Exception) { null }
            handler.post {
                phoneScanBusy=false
                if(generation!=stepGeneration || phonePlan!==plan || !sessionActive || inputOpen) {
                    hit?.node?.recycle()
                    return@post
                }
                try {
                    val old=phoneHighlighted
                    phoneHighlighted=hit!=null && highlightBoundsFor(hit.label,hit.bounds)
                    if(!phoneHighlighted) clearHighlight()
                    if(toggle && hit?.node!=null) {
                        phoneAutoAttempted=true
                        val n=hit.node ?: return@post
                        val desired=plan.desiredOn ?: return@post
                        if(n.refresh() && n.isCheckable && n.isClickable &&
                            n.packageName?.toString()=="com.android.systemui") {
                            if(n.isChecked==desired) {
                                showIdleMessage("${plan.title} is already ${if(desired) "on" else "off"}.")
                                return@post
                            }
                            if(n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                                showIdleMessage("Android accepted the ${plan.title.lowercase(Locale.ROOT)} change. Check the tile.")
                                return@post
                            }
                        }
                    }
                    if(auto && hit?.node!=null) {
                        phoneAutoAttempted=true
                        val n=hit.node ?: return@post
                        val pct=plan.brightnessPercent ?: 50
                        if(n.refresh() && permittedPhonePackage(route,n.packageName?.toString().orEmpty())) {
                            if(adjustVerifiedBrightness(n,route,plan,pct)) return@post
                        }
                    }
                    val instruction=step.instruction + " Tap me, then Done."
                    val message=if(phoneAutoFeedback!=null && phoneHighlighted) phoneAutoFeedback!!
                        else if(phoneHighlighted && phoneRequestedMode=="Autonomous" && plan.brightnessPercent!=null)
                        "I couldn't verify an automatic change. $instruction Tap me for Set now or Allow brightness."
                        else if(phoneHighlighted) "Highlighted. $instruction"
                        else if(now-phoneScanStart>7000L)
                            "${phoneRecoveryText(plan,step).ifBlank { "Look for ${step.labels.firstOrNull() ?: plan.title} on this screen." }} " +
                                instruction + if(plan.alternate!=Route.NONE) " Tap Alternative for another route." else ""
                        else instruction
                    val changed=phoneMessage!=message || old!=phoneHighlighted
                    phoneMessage=message
                    if(changed) {
                        android.util.Log.d("FERE_GUIDE","route=$route step=${phoneStepIndex+1} highlighted=$phoneHighlighted")
                        createCompanionView()
                    }
                    if (old && !phoneHighlighted && now-phoneScanStart>7000L) speak(message)
                    // Do not restart narration on every scroll/search. Repeat is available.
                } finally { hit?.node?.recycle() }
            }
        }.start()
    }

    private fun handleFloatingCommand(input: String) = submitRequest(input)

    private fun askFloatingAi(input: String) {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) {
            showIdleMessage("Online AI isn't configured in this build. Try a local command such as Open YouTube.")
            return
        }
        showIdleMessage("Connecting to FERE's online AI…",false)
        val generation = floatingGeneration
        Thread {
            val result = try {
                val c = URL("http://127.0.0.1:8766/interpret").openConnection() as HttpURLConnection
                try {
                    c.requestMethod = "POST"
                    c.connectTimeout = 8000
                    c.readTimeout = 45000
                    c.doOutput = true
                    c.setRequestProperty("Content-Type","application/json")
                    c.outputStream.use { it.write(JSONObject().put("text",input.take(500)).toString().toByteArray(Charsets.UTF_8)) }
                    if (c.responseCode != 200) throw java.io.IOException("Backend HTTP ${c.responseCode}")
                    JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                } finally { c.disconnect() }
            } catch (_: Exception) { null }
            handler.post {
                if (generation != floatingGeneration || !companionEnabled) return@post
                if (result == null) {
                    showIdleMessage("Online AI is unavailable. I can still help with brightness, Wi-Fi, Bluetooth, volume, apps, searches, alarms, timers and the demo form.")
                    return@post
                }
                val intent = result.optString("intent","UNKNOWN")
                if (intent=="OPEN_DISPLAY") {
                    showIdleMessage("Do you want to change brightness, make text bigger, change screen timeout, or open Display settings? Tell me which one.")
                    return@post
                }
                val action = when (intent) {
                    "OPEN_SETTINGS" -> "Open settings"
                    "INCOME_CERTIFICATE" -> "Help me apply for an income certificate"
                    "GOOGLE_ACCOUNT_HELP" -> "Create a Google account"
                    else -> null
                }
                if (action != null) {
                    showIdleMessage("I can help with: $action. Tap FERE, then Continue.")
                    pendingAction = action
                    return@post
                }
                if (intent == "ADVICE") {
                    val items = result.optJSONArray("steps")
                    val suggestions = mutableListOf<FereStep>()
                    if (items != null) for (i in 0 until minOf(items.length(),8)) {
                        val entry = items.optJSONObject(i)
                        val instruction = (entry?.optString("instruction","") ?: items.optString(i,"")).trim()
                        val target = entry?.optString("target","")?.trim().orEmpty()
                        if (instruction.isNotBlank()) suggestions.add(FereStep(instruction.take(220),
                            if (target.isNotBlank()) listOf(target.take(50)) else emptyList()))
                    }
                    if (suggestions.isNotEmpty()) {
                        guideFromFloating("Digital guidance",suggestions)
                        return@post
                    }
                }
                showIdleMessage(result.optString("reply","I couldn't prepare guidance for that request."))
            }
        }.start()
    }

    private fun removeView(view: View?) {
        if (view != null) try { wm.removeView(view) } catch (_: Exception) {}
    }

    private fun removeCompanionView() {
        removeView(companionView)
        removeView(thoughtView)
        companionView = null
        thoughtView = null
        thoughtText = null
        mascotParams = null
        thoughtParams = null
    }

    private fun openFere() {
        expanded = false
        createCompanionView()
        startActivity(Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP)
        })
    }

    @Suppress("DEPRECATION")
    private fun screenSize(): Pair<Int, Int> {
        val m = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(m)
        return Pair(m.widthPixels, m.heightPixels)
    }

    private fun clampMascot() {
        val (w, h) = screenSize()
        val size = dp(58)
        mascotX = mascotX.coerceIn(dp(3), (w-size-dp(3)).coerceAtLeast(dp(3)))
        mascotY = mascotY.coerceIn(dp(26), (h-size-dp(30)).coerceAtLeast(dp(26)))
    }

    private fun overlayParams(width: Int, height: Int) = WindowManager.LayoutParams(
        width, height, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.LEFT }

    private fun displayThought(): String = when {
        sessionActive && phonePlan != null -> phoneMessage
        sessionActive && isFormTask() -> formMessage
        sessionActive && isGoogleTask() -> googleMessage
        recoveryMessage.isNotBlank() -> recoveryMessage
        completed -> status
        sessionActive -> currentInstruction()
        else -> idleMessage
    }

    private fun updateThought() {
        val value = displayThought()
        thoughtText?.let {
            if (it.text.toString() != value) {
                it.text = value
                it.contentDescription = value
                placeThought()
            }
        }
    }

    private fun placeThought() {
        val view = thoughtView ?: return
        val params = thoughtParams ?: return
        val (width, height) = screenSize()
        val maxWidth = minOf(dp(if (expanded) 218 else 202), width - dp(12))
        view.measure(View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(if (expanded) 300 else if (fullThought) 245 else 164), View.MeasureSpec.AT_MOST))
        val bubbleHeight = view.measuredHeight.coerceAtLeast(dp(36))
        val gap = dp(5)
        val aboveY = mascotY - bubbleHeight - gap
        val belowY = mascotY + dp(58) + gap
        var y = if (aboveY >= dp(27)) aboveY else belowY
        var x = mascotX + dp(29) - maxWidth / 2
        x = x.coerceIn(dp(4), (width-maxWidth-dp(4)).coerceAtLeast(dp(4)))
        // Keep thought/menu away from the detected target when possible.
        val bounds = highlightBounds
        if (bounds != null && Rect.intersects(Rect(x,y,x+maxWidth,y+bubbleHeight), bounds)) {
            val alternative = if (y == aboveY) belowY else aboveY
            if (alternative >= dp(27) && alternative + bubbleHeight <= height-dp(28) &&
                !Rect.intersects(Rect(x,alternative,x+maxWidth,alternative+bubbleHeight),bounds)) y = alternative
        }
        params.x = x
        params.y = y.coerceIn(dp(27),(height-bubbleHeight-dp(28)).coerceAtLeast(dp(27)))
        params.width = maxWidth
        params.height = WindowManager.LayoutParams.WRAP_CONTENT
        try { wm.updateViewLayout(view,params) } catch (_: Exception) {}
    }

    private fun moveMascot(x: Int, y: Int) {
        mascotX = x
        mascotY = y
        clampMascot()
        val view = companionView ?: return
        val params = mascotParams ?: return
        params.x = mascotX
        params.y = mascotY
        try { wm.updateViewLayout(view,params) } catch (_: Exception) {}
        placeThought()
    }

    private fun createCompanionView() {
        // Keep the mascot attached while the message or menu changes.
        if (!companionEnabled || inputOpen) return
        if (companionView == null) {
            val (w,h) = screenSize()
            if (mascotX < 0 || mascotY < 0) {
                mascotX = prefs.getInt("floating_x", w-dp(70))
                mascotY = prefs.getInt("floating_y", h-dp(180))
            }
            clampMascot()
            val mascot = object : View(this) {
                private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                override fun onDraw(canvas: Canvas) {
                    val scale = width / 60f
                    paint.color = Color.rgb(135,206,235)
                    canvas.drawCircle(5*scale,35*scale,5*scale,paint)
                    canvas.drawCircle(55*scale,35*scale,5*scale,paint)
                    canvas.drawCircle(21*scale,53*scale,6*scale,paint)
                    canvas.drawCircle(39*scale,53*scale,6*scale,paint)
                    canvas.drawCircle(30*scale,28*scale,24*scale,paint)
                    paint.color = Color.BLACK
                    canvas.drawCircle(23*scale,26*scale,3*scale,paint)
                    canvas.drawCircle(37*scale,26*scale,3*scale,paint)
                }
            }.apply {
                contentDescription = "FERE. Tap for controls. Long press and drag to move."
                isClickable = true
                isFocusable = true
                setOnClickListener { expanded = !expanded; createCompanionView() }
            }
            var startX = 0f
            var startY = 0f
            var originalX = 0
            var originalY = 0
            var movedEarly = false
            val beginDrag = Runnable {
                dragging = true
                mascot.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
            mascot.setOnTouchListener { v,event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        dragging = false
                        movedEarly = false
                        startX = event.rawX
                        startY = event.rawY
                        originalX = mascotX
                        originalY = mascotY
                        handler.postDelayed(beginDrag, ViewConfiguration.getLongPressTimeout().toLong())
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX-startX
                        val dy = event.rawY-startY
                        if (dragging) moveMascot(originalX+dx.toInt(),originalY+dy.toInt())
                        else if (kotlin.math.abs(dx) > dp(10) || kotlin.math.abs(dy) > dp(10)) {
                            movedEarly = true
                            handler.removeCallbacks(beginDrag)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        handler.removeCallbacks(beginDrag)
                        if (dragging) prefs.edit().putInt("floating_x",mascotX).putInt("floating_y",mascotY).apply()
                        else if (event.actionMasked == MotionEvent.ACTION_UP && !movedEarly) v.performClick()
                        dragging = false
                        true
                    }
                    else -> false
                }
            }
            val params = overlayParams(dp(58),dp(58)).apply { x = mascotX; y = mascotY }
            try {
                wm.addView(mascot,params)
                companionView = mascot
                mascotParams = params
            } catch (_: Exception) { return }
        }
        thoughtView?.animate()?.cancel()
        removeView(thoughtView)
        thoughtView = null
        thoughtText = null
        thoughtParams = null
        if (!expanded && displayThought().isBlank()) return

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(dp(1),Color.rgb(135,206,235))
                cornerRadius = dp(20).toFloat()
            }
            setPadding(dp(9),dp(7),dp(9),dp(7))
        }
        fun text(value: String, size: Float): TextView = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(Color.rgb(20,45,64))
            container.addView(this)
        }
        fun row() = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            container.addView(this)
        }
        fun button(label: String, parent: LinearLayout, action: () -> Unit) {
            val b = Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 12f
                minHeight = dp(48)
                minimumHeight = dp(48)
                setPadding(dp(2),0,dp(2),0)
                setOnClickListener { action() }
            }
            parent.addView(b,LinearLayout.LayoutParams(0,dp(48),1f))
        }
        if (!expanded) {
            if (sessionActive) text(if (phonePlan != null) phoneHeader() else if (isFormTask()) formHeader() else if (isGoogleTask()) "$sessionMode · $googleHeading"
                else "$sessionMode · ${stepIndex+1}/${steps.size}",11f)
            thoughtText = text(displayThought(),14f).apply {
                maxLines = if (fullThought) 14 else 6
                ellipsize = android.text.TextUtils.TruncateAt.END
                contentDescription = displayThought()
                setOnClickListener { fullThought = !fullThought; createCompanionView() }
            }
            // Two small thought dots; the mascot itself is always visible.
            text("●  ·",12f).apply { setTextColor(Color.rgb(135,206,235)); gravity = Gravity.CENTER }
        } else if (sessionActive) {
            text(if (phonePlan != null) phoneHeader() else if (isFormTask()) formHeader() else if (isGoogleTask()) "$sessionMode · $googleHeading"
                else "$sessionMode · Step ${stepIndex+1}/${steps.size}",12f)
            val inputRow = row()
            button("Speak",inputRow) { beginFloatingInput(true) }
            button("Chat",inputRow) { beginFloatingInput(false) }
            val r1 = row()
            button("Previous",r1) { expanded=false; previousStep(); createCompanionView() }
            button("Done",r1) { expanded=false; nextStep(); createCompanionView() }
            val r2 = row()
            button("Repeat",r2) { expanded=false; createCompanionView(); speak(displayThought()) }
            button("Can't find",r2) { expanded=false; recoverCurrent(); createCompanionView() }
            if (phonePlan != null) {
                val r = row()
                button("Open screen",r) { expanded=false; openPhoneRoute(false) }
                if(phonePlan?.brightnessPercent!=null) {
                    val pct=phonePlan?.brightnessPercent ?: 50
                    button("Set $pct% now",r) { setBrightnessNow() }
                    if(!Settings.System.canWrite(this)) {
                        val permissionRow=row()
                        button("Allow brightness",permissionRow) {
                            val ok=PhoneTaskActions.requestBrightnessPermission(this)
                            showIdleMessage(if(ok) "Allow Modify system settings for FERE, then repeat the brightness request." else "Open FERE's Modify system settings access manually.")
                        }
                        button("Alternative",permissionRow) { expanded=false; openPhoneRoute(true) }
                    }
                } else if (phonePlan?.alternate != Route.NONE) button("Alternative",r) { expanded=false; openPhoneRoute(true) }
            } else if (isFormTask()) {
                val r = row()
                button("Read visible",r) { expanded=false; formReadRequested=true; requestFormScan(force=true); createCompanionView() }
                button("Review form",r) { reviewFormManually() }
            } else if (isGoogleTask() && googleStage in setOf("waiting","chrome_setup","create","type")) {
                val r = row()
                button("Open account page",r) { expanded=false; openAccountPage(); createCompanionView() }
            } else if (!isGoogleTask()) {
                val r = row()
                button("AI route",r) {
                    if (recoveryKind == "ai_consent") {
                        expanded=false
                        createCompanionView()
                        askAiRecovery()
                    } else {
                        setRecovery("ai_consent",
                            "AI route sends the current instruction and standard navigation labels only. Tap me, then AI route again to confirm.")
                    }
                }
                if (allowTryGuided) button("Highlight",r) { expanded=false; tryHighlightHere(); createCompanionView() }
            }
            val r3 = row()
            button("Close",r3) { expanded=false; createCompanionView() }
            button("Stop",r3) { showIdleMessage("Stopped. Tap me when you need help again.") }
        } else {
            val inputRow = row()
            button("Speak",inputRow) { beginFloatingInput(true) }
            button("Chat",inputRow) { beginFloatingInput(false) }
            if (pendingAction != null) {
                val confirm = row()
                button("Continue",confirm) {
                    val action = pendingAction
                    pendingAction = null
                    if (action != null) handleFloatingCommand(action)
                }
                button("Cancel",confirm) { showIdleMessage("Request cancelled.") }
            }
            val modeRow=row()
            button("Mode: ${selectedMode()}",modeRow) {
                val options=listOf("Guided","Autonomous","Advisory")
                val next=options[(options.indexOf(selectedMode())+1)%options.size]
                prefs.edit().putString("mode",next).apply()
                createCompanionView()
                speak("Mode set to $next.")
            }
            val r = row()
            button("Open FERE",r) { openFere() }
            button("Hide",r) { hideCompanion() }
            if (!completed && activePackage() == "com.android.settings") {
                val r2 = row()
                button("Guide Display",r2) {
                    startGuidance("Display settings", listOf(FereStep("Select Display settings.",
                        listOf("Display & touch","Display"), true)), "Guided","com.android.settings")
                }
                button("Open Display",r2) { clickDisplaySetting() }
            }
        }
        val params = overlayParams(dp(if (expanded) 218 else 202),WindowManager.LayoutParams.WRAP_CONTENT)
        try {
            wm.addView(container,params)
            thoughtView = container
            thoughtParams = params
            placeThought()
        } catch (_: Exception) { thoughtView = null }
    }
}
