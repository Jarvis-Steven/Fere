package com.fere.assistant

import java.util.Locale

/**
 * Shared, deterministic command router for typed and spoken requests.
 * Pure Kotlin: no UI, device operations, AI or Android dependencies.
 */
object FereTaskRouter {
    enum class Kind { PHONE, APP, WEB_SEARCH, YOUTUBE_SEARCH, MAP_SEARCH, MAP_DIRECTIONS, PLAY_SEARCH,
        DIAL, SMS, INFO, FORM, ACCOUNT, PRACTICE, STOP, GREETING, CLARIFY, UNKNOWN }
    enum class Route { QUICK, WIFI, BLUETOOTH, DISPLAY, SOUND, ACCESSIBILITY, NETWORK,
        NOTIFICATIONS_SETTINGS, BATTERY, STORAGE, APPS, LANGUAGE, DATE_TIME, LOCATION,
        WALLPAPER, FONTS, DND, ALARM, TIMER, SETTINGS, HOME, BACK, RECENTS,
        NOTIFICATIONS, SCREENSHOT, EMAIL, MESSAGES, PLAY_STORE, CAMERA, NONE }
    data class Step(
        val instruction: String,
        val labels: List<String> = emptyList(),
        val resourceIds: List<String> = emptyList(),
        val slider: Boolean = false,
        val recovery: String = ""
    )
    data class Plan(
        val title: String, val route: Route, val steps: List<Step>,
        val alternate: Route = Route.NONE, val direct: Boolean = false,
        val brightnessPercent: Int? = null,
        val desiredOn: Boolean? = null,
        val timerSeconds: Int? = null,
        val alarmHour: Int? = null,
        val alarmMinute: Int? = null
    )
    data class Request(val kind: Kind, val value: String = "", val plan: Plan? = null,
                       val mode: String? = null)

    private fun plain(s: String) = s.lowercase(Locale.ROOT).trim()
        .replace('’','\'').replace(Regex("[?!.,]+$"), "")
        .replace(Regex("\\s+"), " ")
    private fun has(s: String, vararg words: String) = words.any {
        Regex("(?<![a-z0-9])" + Regex.escape(it) + "(?![a-z0-9])").containsMatchIn(s)
    }
    private fun step(instruction: String, vararg labels: String, ids: List<String> = emptyList(),
                     slider: Boolean = false, recovery: String = "") =
        Step(instruction, labels.toList(), ids, slider, recovery)
    private fun phone(title: String, route: Route, vararg steps: Step,
                      alternate: Route = Route.NONE, direct: Boolean = false, percent: Int? = null,
                      desiredOn: Boolean? = null, timerSeconds: Int? = null,
                      alarmHour: Int? = null, alarmMinute: Int? = null) =
        Request(Kind.PHONE, plan = Plan(title, route, steps.toList(), alternate, direct, percent,
            desiredOn,timerSeconds,alarmHour,alarmMinute))
    private fun quickPlan(title: String, label: String, labels: List<String>, instruction: String,
                      alt: Route = Route.NONE, desired: Boolean? = null) = phone(title, Route.QUICK,
        Step(instruction + when(desired) {
            true -> " Check that it is on; don't toggle it if it is already on."
            false -> " Check that it is off; don't toggle it if it is already off."
            null -> ""
        }, listOf(label)+labels, recovery = "Swipe down twice from the top. Swipe sideways through the tiles if needed."),
        alternate=alt,desiredOn=desired)

    fun modeSelection(raw: String): String? {
        val s=plain(raw)
        return listOf("Guided","Autonomous","Advisory").firstOrNull {
            val m=it.lowercase(Locale.ROOT)
            s in setOf("$m mode","switch to $m mode","use $m mode","switch to $m","select $m mode")
        }
    }

    fun speechCandidate(results: List<String>): String? {
        val candidates=results.map { it.trim() }.filter { it.isNotBlank() }
        val first=candidates.firstOrNull() ?: return null
        if (isLocalSpeech(first)) return first
        // Only substitute a lower-ranked candidate for safe font navigation.
        return candidates.drop(1).firstOrNull {
            resolve(it).plan?.route == Route.FONTS
        } ?: first
    }

    fun isLocalSpeech(raw: String): Boolean {
        val s=plain(raw)
        return modeSelection(raw)!=null || s in setOf("done","next","next step","finished","i'm done",
            "i am done","previous","previous step","go back a step","repeat","repeat step","say that again",
            "can't find","cannot find","can't find it","i can't find it","open it","open here","open the screen",
            "alternative","another way","review form","finish form") || resolve(raw).kind!=Kind.UNKNOWN
    }

    private fun spokenPercent(s: String): Int? {
        val units=listOf("zero","one","two","three","four","five","six","seven","eight","nine",
            "ten","eleven","twelve","thirteen","fourteen","fifteen","sixteen","seventeen","eighteen","nineteen")
        val tens=listOf("twenty","thirty","forty","fifty","sixty","seventy","eighty","ninety")
        val numberPattern=(listOf("one hundred","hundred")+tens.map { t -> "$t(?:[- ](?:${units.subList(1,10).joinToString("|")}))?" }+units)
            .joinToString("|")
        val words=Regex("(?<![a-z])($numberPattern) percent").findAll(s).map { it.groupValues[1] }.toList()
        for(word in words.asReversed()) {
            if(word=="one hundred" || word=="hundred") return 100
            val parts=word.split(' ','-')
            if(parts.size==1 && parts[0] in units) return units.indexOf(parts[0])
            if(parts[0] in tens) {
                val base=(tens.indexOf(parts[0])+2)*10
                if(parts.size==1) return base
                val u=units.indexOf(parts[1])
                if(u in 1..9) return base+u
            }
            // The first word may be the command's preposition, e.g. "to twenty".
            if(parts.size==2 && parts[0] in setOf("to","at") && parts[1] in units) return units.indexOf(parts[1])
            if(parts.size==2 && parts[0] in setOf("to","at") && parts[1] in tens) return (tens.indexOf(parts[1])+2)*10
        }
        return null
    }

    fun resolve(raw: String): Request {
        val original = plain(raw)
        var s = original.replace(Regex("^(?:hey fere|okay fere|ok fere|fere)[, ]+"), "")
            .replace(Regex("^(?:please |can you |could you |would you )+"), "")
            .removeSuffix(" please").removeSuffix(" for me").trim()
        // Tight speech correction: only a request to enlarge text, never arbitrary "test".
        s=s.replace(Regex("\\b(make (?:my |the )?)(?:texts|techs|tests|test|tech)( bigger| larger)\\b"), "$1text$2")
        val explicit=listOf("Guided","Autonomous","Advisory").firstOrNull {
            s.startsWith("in ${it.lowercase(Locale.ROOT)} mode ") ||
                s.endsWith(" in ${it.lowercase(Locale.ROOT)} mode")
        }
        val mode = when {
            explicit!=null -> explicit
            s.startsWith("in guided mode ") -> "Guided"
            s.startsWith("in advisory mode ") -> "Advisory"
            s.startsWith("in autonomous mode ") -> "Autonomous"
            s.startsWith("guide me ") || s.startsWith("show me how ") -> "Guided"
            s.startsWith("just tell me ") -> "Advisory"
            else -> null
        }
        if (mode != null) s = s.removePrefix("in ${mode.lowercase(Locale.ROOT)} mode ").removeSuffix(" in ${mode.lowercase(Locale.ROOT)} mode").trim()
        return route(s).copy(mode = mode)
    }

    private fun route(s: String): Request {
        if (s.isBlank()) return Request(Kind.CLARIFY,"Tell me what you need help with.")
        if (has(s,"don't","never mind","nevermind") || (has(s,"do not") && !has(s,"do not disturb")) || s in setOf("stop","cancel","stop assistance"))
            return Request(Kind.STOP)
        if (s in setOf("hi","hello","hey")) return Request(Kind.GREETING)
        // "How do I..." is instruction-only. Only explicit on/off commands expose an Autonomous target state.
        val desired = when {
            s.startsWith("turn on ") || s.startsWith("enable ") || s.startsWith("switch on ") ||
                s.startsWith("activate ") -> true
            s.startsWith("turn off ") || s.startsWith("disable ") || s.startsWith("switch off ") ||
                s.startsWith("deactivate ") -> false
            else -> null
        }
        fun quick(title: String,label: String,labels: List<String>,instruction: String,alt: Route=Route.NONE) =
            quickPlan(title,label,labels,instruction,alt,desired)

        // Preserve explicit search payloads before any keyword matching.
        fun query(pattern: String): String? = Regex(pattern).matchEntire(s)?.groupValues?.get(1)?.trim()
            ?.takeIf { it.isNotBlank() }
        query("^(?:search (?:on )?youtube for|search youtube|find on youtube|play on youtube) (.+)$")?.let {
            return Request(Kind.YOUTUBE_SEARCH,it)
        }
        query("^(?:play|find|watch|search for) (.+) on youtube$")?.let {
            return Request(Kind.YOUTUBE_SEARCH,it)
        }
        query("^(?:search (?:google|the web|online)(?: for)?|google|look up|search for|search) (.+)$")?.let {
            return Request(Kind.WEB_SEARCH,it)
        }
        query("^(?:show (?:me )?directions to|find directions to|directions to|navigate to) (.+)$")?.let {
            return Request(Kind.MAP_DIRECTIONS,it)
        }
        query("^(?:find on maps|search maps for|show on maps) (.+)$")?.let {
            return Request(Kind.MAP_SEARCH,it)
        }
        if (has(s,"download an app","download an application","install an app","install an application","download apps","install apps"))
            return phone("Install an app",Route.PLAY_STORE,
                step("Tap Search and type the app's name.","Search","Search apps & games","Search Google Play"),
                step("Open the correct app and check the developer. Tap Install yourself.","Install"))
        query("^(?:download|install|find on play store|search play store for) (.+)$")?.let {
            return Request(Kind.PLAY_SEARCH,it)
        }
        if (has(s,"google account") && has(s,"create","sign up","make","new","register"))
            return Request(Kind.ACCOUNT)
        if (has(s,"income certificate") || has(s,"proof of income","government proof of how much i earn"))
            return Request(Kind.PRACTICE)
        if (has(s,"form","google form") && has(s,"read","fill","help","guide","complete"))
            return Request(Kind.FORM)
        if (s in setOf("what time is it","what is the time","tell me the time","time now","current time"))
            return Request(Kind.INFO,"time")
        if (s in setOf("what is today's date","what is the date","today's date","tell me the date","what day is it"))
            return Request(Kind.INFO,"date")
        if (has(s,"battery percentage","battery level","how much battery","how much charge","battery left"))
            return Request(Kind.INFO,"battery")
        if (s in setOf("go back","back","previous screen","go to previous screen"))
            return phone("Back",Route.BACK,direct=true)
        if (s in setOf("go home","home screen","go to home screen","open home screen"))
            return phone("Home",Route.HOME,direct=true)
        if (s in setOf("recent apps","open recent apps","show recent apps","switch apps"))
            return phone("Recent apps",Route.RECENTS,direct=true)
        if (s in setOf("open notifications","show notifications","notification panel","open notification panel"))
            return phone("Notifications",Route.NOTIFICATIONS,direct=true)
        if (s in setOf("open quick settings","show quick settings","pull down the notification bar","pull down notification bar",
                "open control panel","open control center","open status bar"))
            return phone("Quick Settings",Route.QUICK,direct=true)
        if (s in setOf("take a screenshot","take screenshot","capture screen","screenshot"))
            return phone("Screenshot",Route.SCREENSHOT,direct=true)

        // Specific controls precede general display/network settings.
        if (has(s,"adaptive brightness","auto brightness","automatic brightness"))
            return phone("Adaptive brightness",Route.DISPLAY,step("Find Adaptive brightness and choose whether to enable it.",
                "Adaptive brightness","Auto brightness"),alternate=Route.SETTINGS)
        if (has(s,"brightness","brighter","dimmer","too bright","too dark","dim screen","dim the screen")) {
            val pct = Regex("(?<![0-9])(\\d+)\\s*(?:%|percent)").find(s)?.groupValues?.get(1)?.toIntOrNull() ?: spokenPercent(s)
            if (pct != null && pct !in 0..100) return Request(Kind.CLARIFY,"Choose a brightness from zero to one hundred percent.")
            val action = when {
                pct != null -> "Move the brightness slider to about $pct percent."
                has(s,"lower","reduce","decrease","dim","dimmer","too bright","turn down") -> "Drag the brightness slider left to make the screen less bright."
                has(s,"increase","raise","brighter","too dark","turn up") -> "Drag the brightness slider right to make the screen brighter."
                else -> "Drag the brightness slider left to dim or right to brighten the screen."
            }
            return phone("Brightness",Route.QUICK,step(action,"Brightness","Brightness slider","Brightness level",
                ids=listOf("brightness_slider","brightness_slider_view","brightness_seekbar","brightness_bar","slider"),
                slider=true,recovery="Swipe down twice from the top. Look for the sun icon and horizontal brightness slider."),
                alternate=Route.DISPLAY,percent=if (s.startsWith("set ") || s.startsWith("change ") || s.startsWith("make ")) pct else null)
        }
        if (has(s,"font size","text size","bigger text","larger text","small text","read my phone screen","read the screen",
                "easier to read","display size","make text bigger","make the text bigger","make my text bigger","make text larger","increase text size","can't read","struggling to read") ||
            (has(s,"text","font","letters") && has(s,"bigger","larger","increase","enlarge","small")))
            return phone("Text and display size",Route.FONTS,
                step("Open Display size and text if needed. Find Font size, then use the plus button or drag its slider right until the text is comfortable.",
                    "Font size","Increase font size","Font size and style","Display size and text","Display size",
                    recovery="In Accessibility, choose Display size and text, then increase Font size. On some phones this is in Display settings."),
                alternate=Route.ACCESSIBILITY)
        if (has(s,"screen timeout","screen goes off","screen turns off","screen sleep","keep screen on"))
            return phone("Screen timeout",Route.DISPLAY,
                step("Tap Screen timeout and choose how long the display stays on.","Screen timeout","Sleep"),
                alternate=Route.SETTINGS)
        if (has(s,"dark mode","dark theme","night mode","light mode","light theme"))
            return quick("Dark theme","Dark theme",listOf("Dark mode","Night mode"),
                "Tap the highlighted theme tile to choose light or dark appearance.",Route.DISPLAY)
        if (has(s,"auto rotate","auto-rotate","screen rotation","portrait mode","rotate screen"))
            return quick("Screen rotation","Auto-rotate",listOf("Auto rotate","Portrait","Landscape","Rotation lock"),
                "Tap the rotation tile to enable or lock screen rotation.",Route.DISPLAY)
        if (has(s,"flashlight","torch","flash light"))
            return quick("Flashlight","Flashlight",listOf("Torch"),"Tap the flashlight tile to switch the light on or off.")
        if (has(s,"airplane mode","flight mode","aeroplane mode"))
            return quick("Airplane mode","Airplane mode",listOf("Flight mode","Aeroplane mode"),
                "Review the airplane mode tile, then tap it if you want to change it. This may disconnect your network.",Route.NETWORK)
        if (has(s,"do not disturb","dnd"))
            return quick("Do Not Disturb","Do Not Disturb",listOf("Modes","DND","Do not disturb"),
                "Tap the tile and select the mode you want.",Route.DND)
        if (has(s,"battery saver","power saving","power saver","low power mode"))
            return quick("Battery saver","Battery Saver",listOf("Power saving","Power saver"),
                "Tap the battery saver tile to choose whether to enable it.",Route.BATTERY)
        if (s in setOf("open internet browser","open the internet","open browser","open web browser")) return Request(Kind.APP,"browser")
        if (has(s,"wi-fi","wifi","wi fi","wireless network","hotspot","mobile data","cellular data","internet"))
        {
            if (has(s,"hotspot"))
                return quick("Mobile hotspot","Hotspot",listOf("Mobile Hotspot"),"Tap Hotspot only if you want to share mobile data.",Route.NETWORK)
            if (has(s,"mobile data","cellular data"))
                return quick("Mobile data","Internet",listOf("Mobile data","Cellular data"),
                    "Tap Internet or Mobile data, then choose whether mobile data should be on.",Route.NETWORK)
            if (has(s,"connect","join","password","network","wifi settings","wi-fi settings","wi fi settings","internet settings"))
                return phone("Wi-Fi connection",Route.WIFI,
                    step("Turn on Wi-Fi if it is off. Select the network you want to join.",
                        "Use Wi-Fi","Wi-Fi","Wi-Fi networks","Available networks"),
                    step("If asked, type the network password privately. Tap Connect yourself.","Connect"),
                    alternate=Route.NETWORK)
            return quick("Wi-Fi","Internet",listOf("Wi-Fi","WiFi","Wi Fi"),
                "Tap Internet or Wi-Fi. Choose whether Wi-Fi should be on, or select a network.",Route.WIFI)
        }
        if (has(s,"bluetooth","pair headphones","pair earbuds","pair a device"))
            return if (has(s,"pair","connect","headphones","earbuds","settings"))
                phone("Bluetooth pairing",Route.BLUETOOTH,
                    step("Turn on Bluetooth if needed, then tap Pair new device.",
                        "Pair new device","Pair a new device","Available devices","Bluetooth"),
                    step("Put your accessory in pairing mode. Choose your device and approve pairing yourself.","Pair"),
                    alternate=Route.SETTINGS)
            else quick("Bluetooth","Bluetooth",emptyList(),"Tap the Bluetooth tile to choose whether Bluetooth is on.",Route.BLUETOOTH)
        if (has(s,"volume","sound","ringtone","vibrate","vibration","mute","louder","quieter","silent mode"))
            return phone("Sound and volume",Route.SOUND,
                step(when {
                    has(s,"silent mode") -> "Choose silent or vibrate using the ring volume controls."
                    has(s,"ringtone","ring volume","ringer") -> "Adjust Ring volume or choose Phone ringtone."
                    has(s,"alarm volume") -> "Adjust the Alarm volume slider."
                    has(s,"mute","quieter","lower","decrease","turn down") -> "Drag the relevant volume slider left."
                    else -> "Adjust the Media volume or other volume slider to your preference."
                },"Media volume","Ring volume","Alarm volume","Phone ringtone","Vibration & haptics",
                    recovery="Use the physical volume buttons, or look for the sliders on the Sound screen."),
                alternate=Route.SETTINGS)
        if (has(s,"wallpaper","background image"))
            return phone("Wallpaper",Route.WALLPAPER,step("Choose a wallpaper and preview it before applying.","Wallpaper","Change wallpaper"))
        if (has(s,"notification settings","app notifications","disable notifications","turn off notifications"))
            return phone("Notification settings",Route.NOTIFICATIONS_SETTINGS,
                step("Choose App notifications, then choose the app to manage.","App notifications","Notifications"),alternate=Route.SETTINGS)
        if (has(s,"storage","free up space","phone memory"))
            return phone("Storage",Route.STORAGE,step("Review Storage categories and decide what to remove yourself.","Storage","Free up space"),alternate=Route.SETTINGS)
        if (has(s,"app permissions","app settings","permissions","manage apps","uninstall app","uninstall an app"))
            return phone("App settings",Route.APPS,step("Choose the app, then review its permissions or app details.","See all apps","Apps","App list"),alternate=Route.SETTINGS)
        if (has(s,"battery settings","battery usage","battery health"))
            return phone("Battery",Route.BATTERY,step("Review Battery usage or the battery settings.","Battery usage","Battery"),alternate=Route.SETTINGS)
        if (has(s,"language settings","change language","phone language","system language"))
            return phone("Language settings",Route.LANGUAGE,step("Choose Languages and select your preferred language.","Languages","System languages"),alternate=Route.SETTINGS)
        if (has(s,"date and time","date settings","time settings","change time","change date"))
            return phone("Date and time",Route.DATE_TIME,step("Review the automatic date and time settings. Change only what you intend.","Set time automatically","Automatic date & time"),alternate=Route.SETTINGS)
        if (has(s,"location settings","turn on location","turn off location","enable location","disable location","gps"))
            return phone("Location",Route.LOCATION,step("Review Use location and choose whether to enable it.","Use location","Location"),alternate=Route.SETTINGS)
        if (has(s,"accessibility","talkback","magnification","screen reader"))
            return phone("Accessibility",Route.ACCESSIBILITY,step("Review the accessibility options. Enable only the tool you want.","TalkBack","Magnification","Display size and text"),alternate=Route.SETTINGS)
        if (has(s,"display settings","screen settings","display and touch"))
            return phone("Display settings",Route.DISPLAY,direct=true)

        // Opening the clock editor is safe; the user confirms exact alarm/timer.
        if (has(s,"timer","countdown")) {
            val match = Regex("(\\d+)\\s*(seconds?|minutes?|hours?)").find(s)
            val duration=match?.value
            val count=match?.groupValues?.get(1)?.toLongOrNull()
            val multiplier=when(match?.groupValues?.get(2)?.firstOrNull()) {'h'->3600L;'m'->60L;else->1L}
            val seconds=if(count!=null && count in 1L..86400L && count*multiplier in 1L..86400L)
                (count*multiplier).toInt() else null
            val explicit=s.startsWith("set ") || s.startsWith("start ") || s.startsWith("create ")
            val instruction=if(duration!=null) "Set the timer to $duration and tap Start." else "Choose the countdown duration, then tap Start."
            return phone("Timer",Route.TIMER,step(instruction,"Start","Timer"),alternate=Route.ALARM,
                timerSeconds=if(explicit) seconds else null)
        }
        if (has(s,"alarm","wake me up","wake me")) {
            val ampm=Regex("\\b(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)\\b").find(s)
            val military=if(ampm==null) Regex("\\b(\\d{1,2}):(\\d{2})\\b").find(s) else null
            val hour=ampm?.groupValues?.get(1)?.toIntOrNull() ?: military?.groupValues?.get(1)?.toIntOrNull()
            val min=(ampm?.groupValues?.get(2) ?: military?.groupValues?.get(2))?.toIntOrNull() ?: 0
            val h=when {
                hour==null -> null
                ampm!=null && hour in 1..12 -> hour%12+if(ampm.groupValues[3]=="pm")12 else 0
                military!=null && hour in 0..23 -> hour
                else -> null
            }
            val time=(ampm?:military)?.value
            val instruction=if(time!=null) "Create an alarm for $time and save it after reviewing." else "Create an alarm, choose its time, and save it after reviewing."
            val explicit=s.startsWith("set ") || s.startsWith("create ") || s.startsWith("wake me")
            return phone("Alarm",Route.ALARM,step(instruction,"Add alarm","Add","Alarm","Create alarm"),
                alarmHour=if(explicit && min in 0..59) h else null, alarmMinute=if(explicit && h!=null && min in 0..59) min else null)
        }
        // Explicit number only. Never place a call or send a message automatically.
        val dial = Regex("^(?:call|dial|phone) (.+)$").matchEntire(s)?.groupValues?.get(1)
        if (dial != null) return if (dial.matches(Regex("[+0-9 ()-]{3,24}")) && dial.count { it.isDigit() } in 3..15)
            Request(Kind.DIAL,dial) else Request(Kind.CLARIFY,"Say a phone number, or say Open contacts to find the person yourself.")
        val sms = Regex("^(?:text|sms|message|send (?:a )?(?:text|message) to) (.+)$").matchEntire(s)?.groupValues?.get(1)
        if (sms != null) return if (sms.matches(Regex("[+0-9 ()-]{3,24}")) && sms.count { it.isDigit() } in 3..15)
            Request(Kind.SMS,sms) else Request(Kind.CLARIFY,"Say a phone number, or say Open messages. You will review and send the message yourself.")
        if (has(s,"send an email","send email","compose email","write an email","write email","send a mail"))
            return phone("Compose an email",Route.EMAIL,
                step("Tap To and enter the recipient's address yourself.","To","Recipients"),
                step("Enter a short subject, then write your message.","Subject","Compose email","Message"),
                step("Review your recipient and message. Only you tap Send.","Send"))
        if (has(s,"send a message","send a text","send a text message","write a message","write a text"))
            return phone("Write a message",Route.MESSAGES,
                step("Start a new conversation and choose the recipient.","Start chat","New message","New conversation","Compose"),
                step("Type your message privately. Check the recipient and tap Send yourself.","Send"))
        if (has(s,"take a photo","take a picture","take photo","take picture","click a photo"))
            return phone("Take a photo",Route.CAMERA,step("Point the camera where you want and tap the shutter when ready.","Shutter","Take photo","Capture","Take picture"))
        if (has(s,"open settings","android settings") || s == "settings")
            return phone("Settings",Route.SETTINGS,direct=true)
        // Only launch apps with a locally defined alias, never arbitrary activity names.
        val app = Regex("^(?:how (?:do|can) i (?:open|launch)|show me how to open|open|launch|start) (?:the )?(.+)$")
            .matchEntire(s)?.groupValues?.get(1)?.removeSuffix(" app")?.trim()
        if (app != null) return Request(Kind.APP,app)
        return Request(Kind.UNKNOWN,s)
    }
}
