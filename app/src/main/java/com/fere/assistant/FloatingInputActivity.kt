package com.fere.assistant

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.graphics.Color
import android.text.InputFilter
import android.view.Gravity
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/**
 * Small user-initiated dialog activity, not the FERE home screen.
 * It returns typed or recognised text to the accessibility service.
 */
class FloatingInputActivity : Activity() {
    private var submitted = false
    private lateinit var input: EditText
    private lateinit var status: TextView
    private val requestSpeech = 42

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (FereAccessibilityService.instance == null) {
            finish()
            return
        }
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            val padding = dp(18)
            setPadding(padding,padding,padding,padding)
        }
        layout.addView(TextView(this).apply {
            text = "FERE"
            textSize = 23f
            setTextColor(Color.rgb(20,45,64))
        })
        status = TextView(this).apply {
            text = "What can I help you with?"
            textSize = 15f
            setTextColor(Color.DKGRAY)
        }
        layout.addView(status)
        input = EditText(this).apply {
            hint = "Type your request"
            textSize = 17f
            setTextColor(Color.BLACK)
            setHintTextColor(Color.GRAY)
            setSingleLine(false)
            minLines = 2
            maxLines = 4
            filters = arrayOf(InputFilter.LengthFilter(500))
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    submit(text.toString())
                    true
                } else false
            }
        }
        layout.addView(input,LinearLayout.LayoutParams(-1,-2))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun add(label: String, action: () -> Unit) {
            row.addView(Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(0,dp(52),1f))
        }
        add("Speak") { listen() }
        add("Send") { submit(input.text.toString()) }
        add("Cancel") { finish() }
        layout.addView(row)
        setContentView(layout)
        window.setLayout(minOf(resources.displayMetrics.widthPixels-dp(24),dp(340)), -2)
        window.setGravity(Gravity.CENTER)
        setFinishOnTouchOutside(true)

        if (intent.getBooleanExtra("voice",false) && savedInstanceState == null) {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            layout.post { listen() }
        } else input.requestFocus()
    }

    private fun dp(n: Int) = (n*resources.displayMetrics.density).toInt()

    @Suppress("DEPRECATION")
    private fun listen() {
        try {
            val speech = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE,Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PROMPT,"Talk to FERE")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,5)
            }
            startActivityForResult(speech,requestSpeech)
        } catch (_: Exception) {
            status.text = "Voice recognition isn't available. Type your request."
            input.requestFocus()
        }
    }

    @Deprecated("Uses the platform speech recognition activity.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if (requestCode != requestSpeech) return
        val spoken = if (resultCode == RESULT_OK)
            FereTaskRouter.speechCandidate(data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS).orEmpty()) else null
        if (spoken.isNullOrBlank()) status.text = "No speech received. Try again or type."
        else if(FereTaskRouter.isLocalSpeech(spoken)) submit(spoken)
        else {
            input.setText(spoken)
            status.text="Check what I heard, then tap Send or Speak."
            input.requestFocus()
        }
    }

    private fun submit(value: String) {
        val request = value.trim().take(500)
        if (request.isBlank()) {
            status.text = "Please enter a request."
            return
        }
        if (submitted) return
        submitted = true
        val service = FereAccessibilityService.instance
        finish()
        service?.finishFloatingInput(request)
    }

    override fun onDestroy() {
        if (!submitted && !isChangingConfigurations) FereAccessibilityService.instance?.finishFloatingInput(null)
        super.onDestroy()
    }
}
