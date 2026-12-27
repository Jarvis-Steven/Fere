package com.fere.assistant

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.provider.AlarmClock
import android.provider.Settings
import java.util.Locale

object LocalAppCommands {
    data class Destination(val name: String, val attempts: List<Intent>)

    private fun launcher(pkg: String) = Intent(Intent.ACTION_MAIN).apply {
        addCategory(Intent.CATEGORY_LAUNCHER)
        setPackage(pkg)
    }

    private fun web(url: String, pkg: String? = null) =
        Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            if (pkg != null) setPackage(pkg)
        }

    fun match(input: String): Destination? {
        val clean = input.lowercase(Locale.ROOT).trim()
            .replace(Regex("[.!?]+$"), "")
            .replace(Regex("\\s+"), " ")
        val match = Regex("^(?:(?:hey fere|fere)[, ]+)?(?:(?:please |can you |could you |would you )?)(?:open|launch|start) (?:the )?(.+)$").matchEntire(clean)
            ?: return null
        var name = match.groupValues[1]
        repeat(3) { name = name.removeSuffix(" please").removeSuffix(" for me").removeSuffix(" app").trim() }
        return when (name) {
            "youtube", "you tube" -> Destination("YouTube", listOf(
                web("https://www.youtube.com/", "com.google.android.youtube"),
                web("https://www.youtube.com/")))
            "google", "google search" -> Destination("Google", listOf(
                launcher("com.google.android.googlequicksearchbox"), web("https://www.google.com/")))
            "chrome", "google chrome", "browser", "web browser" -> Destination("Chrome", listOf(
                launcher("com.android.chrome"), web("https://www.google.com/")))
            "gmail", "google mail" -> Destination("Gmail", listOf(
                launcher("com.google.android.gm"), web("https://mail.google.com/")))
            "maps", "google maps" -> Destination("Maps", listOf(
                launcher("com.google.android.apps.maps"), web("https://maps.google.com/")))
            "whatsapp", "what's app" -> Destination("WhatsApp", listOf(launcher("com.whatsapp")))
            "instagram" -> Destination("Instagram", listOf(
                launcher("com.instagram.android"), web("https://www.instagram.com/")))
            "play store", "google play", "google play store" -> Destination("Play Store", listOf(
                launcher("com.android.vending"), web("https://play.google.com/store")))
            "camera" -> Destination("Camera", listOf(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)))
            "phone", "dialer" -> Destination("Phone", listOf(Intent(Intent.ACTION_DIAL)))
            "contacts", "contact list" -> Destination("Contacts", listOf(
                Intent(Intent.ACTION_VIEW,android.provider.ContactsContract.Contacts.CONTENT_URI),
                launcher("com.google.android.contacts"),launcher("com.android.contacts")))
            "messages", "sms", "text messages", "messaging" -> Destination("Messages", listOf(
                launcher("com.google.android.apps.messaging"),launcher("com.android.messaging"),
                launcher("com.samsung.android.messaging"),Intent(Intent.ACTION_SENDTO,Uri.parse("smsto:"))))
            "photos", "gallery", "google photos" -> Destination("Photos", listOf(
                launcher("com.google.android.apps.photos"),launcher("com.sec.android.gallery3d"),launcher("com.android.gallery3d")))
            "clock" -> Destination("Clock", listOf(Intent(AlarmClock.ACTION_SHOW_ALARMS),
                launcher("com.google.android.deskclock"),launcher("com.android.deskclock")))
            "calculator" -> Destination("Calculator", listOf(launcher("com.google.android.calculator"),
                launcher("com.android.calculator2"),launcher("com.sec.android.app.popupcalculator")))
            "calendar" -> Destination("Calendar", listOf(launcher("com.google.android.calendar"),
                launcher("com.android.calendar"),launcher("com.samsung.android.calendar")))
            "files", "file manager", "downloads" -> Destination("Files", listOf(
                launcher("com.google.android.apps.nbu.files"),launcher("com.sec.android.app.myfiles"),
                Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }))
            "compose email" -> Destination("Email composer", listOf(Intent(Intent.ACTION_SENDTO,Uri.parse("mailto:"))))
            "spotify" -> Destination("Spotify", listOf(launcher("com.spotify.music"),web("https://open.spotify.com/")))
            "telegram" -> Destination("Telegram", listOf(launcher("org.telegram.messenger")))
            "facebook" -> Destination("Facebook", listOf(launcher("com.facebook.katana"),web("https://www.facebook.com/")))
            "netflix" -> Destination("Netflix", listOf(launcher("com.netflix.mediaclient"),web("https://www.netflix.com/")))
            "settings", "android settings" -> Destination("Settings", listOf(Intent(Settings.ACTION_SETTINGS)))
            else -> null
        }
    }

    /** Exact installed launcher-label lookup; no fuzzy launch or arbitrary package from AI. */
    fun find(context: Context, name: String): Destination? {
        match("open " + name)?.let { return it }
        val key=name.trim().lowercase(Locale.ROOT)
        if (key.isBlank()) return null
        return try {
            val launcherQuery=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val matches=context.packageManager.queryIntentActivities(launcherQuery,0)
                .filter { it.loadLabel(context.packageManager).toString().trim().lowercase(Locale.ROOT)==key }
                .distinctBy { it.activityInfo.packageName }
            val target=matches.singleOrNull() ?: return null
            val label=target.loadLabel(context.packageManager).toString()
            Destination(label,listOf(launcher(target.activityInfo.packageName)))
        } catch (_: Exception) { null }
    }

    fun open(context: Context, destination: Destination): Boolean {
        for (attempt in destination.attempts) {
            try {
                val intent = Intent(attempt)
                if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return true
            } catch (_: Exception) {
                // Try the next explicitly allowed destination, if any.
            }
        }
        return false
    }
}
