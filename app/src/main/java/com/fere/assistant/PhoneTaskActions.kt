package com.fere.assistant

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import android.app.KeyguardManager
import android.os.BatteryManager
import java.text.DateFormat
import java.util.Date
import com.fere.assistant.FereTaskRouter.Route

/** All supported device actions are allowlisted; the model never supplies an Intent. */
object PhoneTaskActions {
    fun intent(route: Route): Intent? = when(route) {
        Route.WIFI -> Intent(Settings.ACTION_WIFI_SETTINGS)
        Route.BLUETOOTH -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        Route.DISPLAY -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
        Route.SOUND -> Intent(Settings.ACTION_SOUND_SETTINGS)
        Route.ACCESSIBILITY -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        Route.NETWORK -> Intent(Settings.ACTION_WIRELESS_SETTINGS)
        Route.NOTIFICATIONS_SETTINGS -> Intent("android.settings.NOTIFICATION_SETTINGS")
        Route.BATTERY -> Intent("android.intent.action.POWER_USAGE_SUMMARY")
        Route.STORAGE -> Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
        Route.APPS -> Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS)
        Route.LANGUAGE -> Intent(Settings.ACTION_LOCALE_SETTINGS)
        Route.DATE_TIME -> Intent(Settings.ACTION_DATE_SETTINGS)
        Route.LOCATION -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        Route.WALLPAPER -> Intent(Intent.ACTION_SET_WALLPAPER)
        Route.FONTS -> Intent("android.settings.TEXT_READING_SETTINGS")
        Route.DND -> Intent("android.settings.ZEN_MODE_SETTINGS")
        Route.ALARM -> Intent(AlarmClock.ACTION_SHOW_ALARMS)
        Route.TIMER -> Intent(AlarmClock.ACTION_SHOW_TIMERS)
        Route.SETTINGS -> Intent(Settings.ACTION_SETTINGS)
        Route.EMAIL -> Intent(Intent.ACTION_SENDTO,Uri.parse("mailto:"))
        Route.MESSAGES -> Intent(Intent.ACTION_SENDTO,Uri.parse("smsto:"))
        Route.PLAY_STORE -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage("com.android.vending")
        Route.CAMERA -> Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        else -> null
    }
    fun open(context: Context, intent: Intent): Boolean = try {
        context.startActivity(Intent(intent).apply {
            if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        true
    } catch (_: Exception) { false }

    fun openRoute(service: AccessibilityService, route: Route): Boolean {
        val locked = (service.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isDeviceLocked == true
        if (locked) return false
        val action = when(route) {
            Route.QUICK -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            Route.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
            Route.BACK -> AccessibilityService.GLOBAL_ACTION_BACK
            Route.RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS
            Route.NOTIFICATIONS -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            Route.SCREENSHOT -> if (Build.VERSION.SDK_INT >= 28) AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT else return false
            else -> null
        }
        return if (action != null) try { service.performGlobalAction(action) } catch (_: Exception) { false }
        else {
            val success=intent(route)?.let { open(service,it) } ?: false
            if(success) true else when(route) {
                Route.MESSAGES -> LocalAppCommands.find(service,"Messages")?.let { LocalAppCommands.open(service,it) } ?: false
                Route.PLAY_STORE -> LocalAppCommands.find(service,"Play Store")?.let { LocalAppCommands.open(service,it) } ?: false
                Route.ALARM,Route.TIMER -> LocalAppCommands.find(service,"Clock")?.let { LocalAppCommands.open(service,it) } ?: false
                else -> false
            }
        }
    }

    /**
     * Optional special app access; never change adaptive brightness mode silently.
     * Android's stored brightness scale is not the same as perceptual slider position.
     */
    fun setManualBrightness(context:Context, percent:Int):Boolean {
        if(percent !in 0..100 || !Settings.System.canWrite(context)) return false
        return try {
            val resolver=context.contentResolver
            val mode=Settings.System.getInt(resolver,Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            if(mode!=Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL) return false
            val level=(percent*255/100).coerceIn(1,255)
            val accepted=Settings.System.putInt(resolver,Settings.System.SCREEN_BRIGHTNESS,level)
            accepted && kotlin.math.abs(Settings.System.getInt(resolver,Settings.System.SCREEN_BRIGHTNESS,-100)-level)<=3
        } catch (_:Exception) { false }
    }
    fun requestBrightnessPermission(context:Context):Boolean =
        open(context,Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,Uri.parse("package:"+context.packageName)))

    fun schedule(context: Context, plan: FereTaskRouter.Plan): Boolean {
        if (context.checkSelfPermission("com.android.alarm.permission.SET_ALARM") !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) return false
        val intent=when {
            plan.timerSeconds!=null && plan.timerSeconds in 1..86400 -> Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH,plan.timerSeconds)
                .putExtra(AlarmClock.EXTRA_SKIP_UI,false)
            plan.alarmHour!=null && plan.alarmMinute!=null -> Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR,plan.alarmHour)
                .putExtra(AlarmClock.EXTRA_MINUTES,plan.alarmMinute)
                .putExtra(AlarmClock.EXTRA_SKIP_UI,false)
            else -> return false
        }
        return open(context,intent)
    }

    fun info(context: Context, kind: String): String = when(kind) {
        "time" -> "The time is " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())
        "date" -> "Today is " + DateFormat.getDateInstance(DateFormat.FULL).format(Date())
        "battery" -> {
            val manager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            val n=manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            if (n in 0..100) "Your battery is at $n percent." else "I couldn't read the battery level."
        }
        else -> "I couldn't read that information."
    }

    fun search(context: Context, kind: FereTaskRouter.Kind, query: String): Boolean {
        val q = Uri.encode(query.take(250))
        val uri = when(kind) {
            FereTaskRouter.Kind.WEB_SEARCH -> "https://www.google.com/search?q=$q"
            FereTaskRouter.Kind.YOUTUBE_SEARCH -> "https://www.youtube.com/results?search_query=$q"
            FereTaskRouter.Kind.MAP_SEARCH -> "geo:0,0?q=$q"
            FereTaskRouter.Kind.MAP_DIRECTIONS -> "https://www.google.com/maps/dir/?api=1&destination=$q"
            FereTaskRouter.Kind.PLAY_SEARCH -> "market://search?q=$q&c=apps"
            else -> return false
        }
        if (open(context,Intent(Intent.ACTION_VIEW,Uri.parse(uri)))) return true
        val fallback = when(kind) {
            FereTaskRouter.Kind.MAP_SEARCH -> "https://www.google.com/maps/search/?api=1&query=$q"
            FereTaskRouter.Kind.PLAY_SEARCH -> "https://play.google.com/store/search?q=$q&c=apps"
            else -> return false
        }
        return open(context,Intent(Intent.ACTION_VIEW,Uri.parse(fallback)))
    }

    fun dialOrText(context: Context, number: String, sms: Boolean): Boolean {
        if (!number.matches(Regex("[+0-9 ()-]{3,24}")) || number.count { it.isDigit() } !in 3..15) return false
        val clean=number.filter { it.isDigit() || it == '+' }
        return open(context,Intent(if (sms) Intent.ACTION_SENDTO else Intent.ACTION_DIAL,
            Uri.fromParts(if (sms) "smsto" else "tel",clean,null)))
    }
}
