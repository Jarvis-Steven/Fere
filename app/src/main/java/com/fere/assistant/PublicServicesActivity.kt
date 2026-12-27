package com.fere.assistant

import android.app.Activity
import android.os.Bundle
import android.graphics.Color
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class PublicServicesActivity : Activity() {

    private lateinit var container: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showHome()
    }

    private fun setup(title: String) {

        val scroll = ScrollView(this)

        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 48, 40, 40)
            setBackgroundColor(Color.rgb(245, 250, 255))
        }

        scroll.addView(container)
        setContentView(scroll)

        addText("FERE practice portal", 16)
        addText("Demonstration only — not a government website", 14)
        addText(title, 28)
    }

    private fun addText(value: String, size: Int = 18) {
        val text = TextView(this).apply {
            this.text = value
            textSize = size.toFloat()
            setTextColor(Color.rgb(25, 50, 74))
            setPadding(0, 16, 0, 16)
        }
        container.addView(text)
    }

    private fun addButton(
        label: String,
        action: () -> Unit
    ) {
        val button = Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 18f
            minHeight = 64
            setOnClickListener { action() }
        }

        container.addView(button)
    }

    private fun showHome() {

        setup("Citizen Services")

        addButton("Certificates") {
            showCertificates()
        }

        addButton("Benefits") {
            addText("Not included in this demonstration.")
        }

        addButton("Application status") {
            addText("No real applications are stored.")
        }

        addButton("Return to FERE") {
            finish()
        }
    }

    private fun showCertificates() {

        setup("Certificate Services")

        addButton("Income certificate") {
            showIncomeForm()
        }

        addButton("Community certificate") {
            addText("Not included in this demonstration.")
        }

        addButton("Residence certificate") {
            addText("Not included in this demonstration.")
        }

        addButton("Back to services") {
            showHome()
        }
    }

    private fun showIncomeForm() {

        setup("Income certificate practice form")

        addText("Review the fictional example details.")

        addText("Applicant: Sample Citizen")
        addText("District: Coimbatore")
        addText("Annual income: ₹90,000")

        addText(
            "No real information will be collected or submitted."
        )

        addButton("Finish practice") {
            setup("Practice completed")

            addText(
                "You have successfully completed the demo workflow."
            )

            addButton("Return to FERE") {
                finish()
            }
        }

        addButton("Back") {
            showCertificates()
        }
    }
}