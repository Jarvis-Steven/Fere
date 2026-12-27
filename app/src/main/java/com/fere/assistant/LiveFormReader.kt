package com.fere.assistant

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.os.SystemClock
import java.util.Locale

/**
 * Local semantic inspection of the visible browser form, not a predefined form.
 * Never reads editable field text, screenshots or passwords; no network calls.
 * The caller owns the supplied root and must recycle it.
 */
object LiveFormReader {
    enum class Type { TEXT, RADIO, CHECK, CHOOSE }
    data class Field(val key: String, val label: String?, val type: Type, val bounds: Rect,
                     val options: List<String> = emptyList()) {
        fun instruction(): String {
            val name = label?.let { " for $it" }.orEmpty()
            return when(type) {
                Type.TEXT -> "Tap the answer box$name and enter your answer."
                Type.RADIO -> "Choose one option$name."
                Type.CHECK -> "Select the options that apply$name."
                Type.CHOOSE -> "Open the choice list$name and select an option."
            }
        }
    }
    data class Snapshot(val fields: List<Field>, val submit: Rect?, val next: Rect?,
                        val browserVisible: Boolean, val verifiedForm: Boolean, val confirmation:Boolean=false, val endMarker:Boolean=false)
    private enum class Role { LABEL, TEXT, RADIO, CHECK, CHOOSE, SUBMIT, NEXT }
    private data class Item(val path: String,val role: Role,val bounds: Rect,val order: Int,
                            val label: String?=null, val namedBy: String?=null,val heading:Boolean=false)

    private fun norm(v: String) = v.lowercase(Locale.ROOT).replace(Regex("\\s+")," ").trim()
    private fun clean(v: CharSequence?): String? {
        val s=v?.toString()?.replace(Regex("\\s+")," ")?.trim()?.take(120) ?: return null
        if(s.isBlank()) return null
        val n=norm(s).trim('*',' ',':')
        if(n in setOf("your answer","answer","enter your answer","type your answer","required","required question",
                "optional","choose","select","select an option","edit box","text field","radio button","checkbox",
                "google forms","submit","next","back","clear form","never submit passwords through google forms",
                "not shared","switch account","sign in","submit another response")) return null
        if(n.startsWith("https:") || n.startsWith("http:") || n.contains("never submit passwords") ||
            n.startsWith("this content is neither created") || n.startsWith("report abuse")) return null
        return s.trimEnd('*',' ')
    }
    private fun role(n: AccessibilityNodeInfo, text: String?, desc: String?): Role? {
        val cls=n.className?.toString()?.lowercase(Locale.ROOT).orEmpty()
        val phrase=norm(text ?: desc.orEmpty())
        return when {
            n.isPassword -> null
            n.isEditable || cls.endsWith("edittext") -> Role.TEXT
            cls.endsWith("radiobutton") -> Role.RADIO
            cls.endsWith("checkbox") -> Role.CHECK
            cls.endsWith("spinner") || cls.contains("combobox") ||
                (n.isClickable && phrase in setOf("choose","select an option","choose an option")) -> Role.CHOOSE
            phrase in setOf("submit","submit form") -> Role.SUBMIT
            phrase in setOf("next","next page") -> Role.NEXT
            else -> Role.LABEL
        }
    }
    private fun prefix(a:String,b:String):Int {
        val aa=a.split('/'); val bb=b.split('/')
        return aa.zip(bb).takeWhile { it.first==it.second }.size
    }
    private fun overlap(a:Rect,b:Rect)=minOf(a.right,b.right)-maxOf(a.left,b.left)>0

    @Suppress("DEPRECATION")
    fun read(root: AccessibilityNodeInfo,width:Int,height:Int,density:Float,previouslyVerified:Boolean=false): Snapshot {
        data class Work(val node: AccessibilityNodeInfo,val path:String,val web:Boolean)
        val queue=java.util.ArrayDeque<Work>()
        queue.add(Work(root,"0",false))
        val items=mutableListOf<Item>()
        var webSeen=false
        var urlForm=false
        var urlDocs=false
        var urlOther=false
        var formMarker=false
        var confirmation=false
        var endMarker=false
        // Query exact terminal controls independently of the bounded field traversal.
        // Chrome may expose them beyond the DFS budget. Only visible compact nodes count.
        fun visibleMatch(query:String, accepted:(String)->Boolean): Rect? {
            var best:Rect?=null
            val found=try { root.findAccessibilityNodeInfosByText(query) } catch (_:Exception) { emptyList<AccessibilityNodeInfo>() }
            for(n in found) try {
                if(n.isVisibleToUser && !n.isEditable && !n.isPassword &&
                    listOfNotNull(n.text?.toString(),n.contentDescription?.toString()).any { accepted(norm(it)) }) {
                    val r=Rect(); n.getBoundsInScreen(r)
                    if(r.intersect(0,0,width,height) && r.height()<height/2 &&
                        (best==null || r.width().toLong()*r.height()<best!!.width().toLong()*best!!.height())) best=Rect(r)
                }
            } finally { n.recycle() }
            return best
        }
        val terminalSubmit=visibleMatch("Submit") { it=="submit" || it=="submit form" }
        val terminalNext=visibleMatch("Next") { it=="next" || it=="next page" }
        endMarker=visibleMatch("Clear form") { it=="clear form" }!=null ||
            visibleMatch("Never submit passwords") { it.startsWith("never submit passwords through google forms") }!=null
        var visited=0
        val start=SystemClock.elapsedRealtime()
        fun readAddress(value:CharSequence?) {
            val address=value?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                .removePrefix("https://").removePrefix("http://")
            if(address.startsWith("docs.google.com/for") || address.startsWith("forms.gle")) urlForm=true
            else if(address.startsWith("docs.google.com")) urlDocs=true
            else if(address.contains(".") && !address.contains(" ")) urlOther=true
        }
        try {
            // Chrome's web subtree can be large. Query only the known address-bar
            // resource before traversal so the form host is not lost to the budget.
            root.findAccessibilityNodeInfosByViewId("com.android.chrome:id/url_bar").forEach { bar ->
                try { if(bar.isVisibleToUser && !bar.isPassword) readAddress(bar.text) } finally { bar.recycle() }
            }
            while(queue.isNotEmpty() && visited<900 && SystemClock.elapsedRealtime()-start<2300L) {
                val (n,path,inside)=queue.removeFirst()
                visited++
                try {
                    val cls=n.className?.toString().orEmpty()
                    val web=inside || cls.contains("WebView",true)
                    if(web) webSeen=true
                    val rid=n.viewIdResourceName.orEmpty()
                    if(n.isVisibleToUser && !n.isPassword && rid.endsWith("/url_bar")) {
                        readAddress(n.text)
                    }
                    if(web && n.isVisibleToUser && !n.isPassword) {
                        val r=Rect(); n.getBoundsInScreen(r)
                        if(r.intersect(0,0,width,height) && r.height()<height/2) {
                            // Editable text is the user's answer, never inspect it.
                            val clsLower=cls.lowercase(Locale.ROOT)
                            val editor=n.isEditable || clsLower.endsWith("edittext")
                            val isChoice=clsLower.endsWith("spinner") || clsLower.contains("combobox")
                            val rawText=if(editor || isChoice) null else n.text?.toString()
                            val desc=if(editor || isChoice) null else n.contentDescription?.toString()
                            val visibleText=listOfNotNull(rawText,desc).map(::norm)
                            if(visibleText.any { it.contains("google forms") }) formMarker=true
                            if(visibleText.any { it=="clear form" || it.startsWith("never submit passwords through google forms") }) endMarker=true
                            if(visibleText.any { it in setOf("your response has been recorded.","your response has been recorded","response submitted","submit another response") }) confirmation=true
                            val k=role(n,rawText,desc)
                            if(k!=null) {
                                val heading=android.os.Build.VERSION.SDK_INT>=28 && n.isHeading
                                val label=when(k) {
                                    Role.TEXT,Role.CHOOSE -> if(android.os.Build.VERSION.SDK_INT>=26) clean(n.hintText) else null
                                    Role.SUBMIT,Role.NEXT -> null
                                    else -> clean(rawText) ?: clean(desc)
                                }
                                val named=if(k in setOf(Role.TEXT,Role.RADIO,Role.CHECK,Role.CHOOSE)) {
                                    val by=n.labeledBy
                                    try {
                                        if(by!=null && !by.isEditable && !by.isPassword) clean(by.text) ?: clean(by.contentDescription) else null
                                    } finally { by?.recycle() }
                                } else null
                                // Only retain actual controls and compact semantic text nodes.
                                // Skip descriptive container ancestors with children, unless heading.
                                if(k!=Role.LABEL || (label!=null && (n.childCount==0 || heading)))
                                    items.add(Item(path,k,Rect(r),visited,label,named,heading))
                            }
                        }
                    }
                    if(!n.isPassword && !n.isEditable) for(i in (minOf(n.childCount,100)-1) downTo 0) {
                        if(queue.size>=900) break
                        n.getChild(i)?.let { queue.addFirst(Work(it,"$path/$i",web)) }
                    }
                } finally { if(n!==root) n.recycle() }
            }
        } finally {
            while(queue.isNotEmpty()) {
                val n=queue.removeFirst().node
                if(n!==root) n.recycle()
            }
        }
        val controls=items.filter { it.role in setOf(Role.TEXT,Role.RADIO,Role.CHECK,Role.CHOOSE) }
            .distinctBy { listOf(it.role,it.bounds.left,it.bounds.top,it.bounds.right,it.bounds.bottom) }
            .sortedWith(compareBy<Item>{it.bounds.top}.thenBy{it.bounds.left}.thenBy{it.order})
        val submit=terminalSubmit ?: items.firstOrNull { it.role==Role.SUBMIT }?.bounds
        val next=terminalNext ?: items.firstOrNull { it.role==Role.NEXT }?.bounds
        val verified=!urlOther && webSeen && (urlForm || formMarker || previouslyVerified ||
            (controls.isNotEmpty() && (urlDocs || submit!=null || next!=null)))
        if(!verified) return Snapshot(emptyList(),null,null,true,false)
        val optionLabels=controls.filter { it.role==Role.RADIO || it.role==Role.CHECK }
            .flatMap { listOfNotNull(it.label,it.namedBy) }.map(::norm).toSet()
        val labels=items.filter { it.role==Role.LABEL && it.label!=null &&
            norm(it.label) !in optionLabels && it.label.length<=120 }
        val maxGap=(240*density).toInt()
        fun nearLabel(c:Item, previousBottom:Int):String? {
            val possible=labels.filter { l ->
                l.bounds.bottom<=c.bounds.top+(6*density).toInt() &&
                c.bounds.top-l.bounds.bottom<=maxGap && l.bounds.bottom>previousBottom &&
                (overlap(l.bounds,c.bounds) || prefix(l.path,c.path)>=3)
            }
            return possible.maxByOrNull { l ->
                // Closest preceding label in the same structural group wins;
                // heading role is a tie-breaker, not a question by itself.
                prefix(l.path,c.path)*20 - (c.bounds.top-l.bounds.bottom).coerceAtLeast(0)/8 + if(l.heading) 12 else 0
            }?.label
        }
        val built=mutableListOf<Field>()
        var lastBottom=-1
        var lastChoice:Item?=null
        for(c in controls) {
            val type=when(c.role) {
                Role.TEXT->Type.TEXT; Role.RADIO->Type.RADIO; Role.CHECK->Type.CHECK; else->Type.CHOOSE
            }
            val isChoice=type==Type.RADIO || type==Type.CHECK
            val actualLabel=if(isChoice) nearLabel(c,lastBottom) else c.namedBy ?: nearLabel(c,lastBottom) ?: c.label
            // Radio/checkbox groups: if no new question precedes the next option,
            // and the controls share a structural group, extend the actual group.
            val last=built.lastOrNull()
            val previousChoice=lastChoice
            val sameGroup=isChoice && previousChoice!=null && last!=null && last.type==type &&
                (actualLabel==null || actualLabel==last.label) &&
                prefix(c.path,previousChoice.path)>=2 &&
                c.bounds.top-previousChoice.bounds.bottom<maxGap
            if(sameGroup && last!=null) {
                val bounds=Rect(last.bounds); bounds.union(c.bounds)
                val newOptions=(last.options+listOfNotNull(c.label ?: c.namedBy)).distinct()
                built[built.lastIndex]=last.copy(bounds=bounds,options=newOptions)
            } else {
                val key=type.name+":"+(actualLabel?.let(::norm) ?: "control@"+c.path)
                built.add(Field(key,actualLabel,type,Rect(c.bounds),if(isChoice) listOfNotNull(c.label ?: c.namedBy) else emptyList()))
            }
            lastChoice=if(isChoice)c else null
            lastBottom=maxOf(lastBottom,c.bounds.bottom)
        }
        // Duplicate labels must remain separately addressable on this screen.
        val duplicateKeys=built.groupingBy { it.key }.eachCount()
        val occurrences=mutableMapOf<String,Int>()
        val unique=built.map { f ->
            if((duplicateKeys[f.key]?:0)<=1) f else {
                val count=(occurrences[f.key]?:0)+1; occurrences[f.key]=count
                f.copy(key=f.key+"#"+count)
            }
        }
        return Snapshot(unique,submit,next,true,verified,confirmation && unique.isEmpty(),endMarker)
    }
}
