package com.voxyn.intent

import com.voxyn.core.ActionStep
import com.voxyn.core.IntentResult
import com.voxyn.utils.VoxynLogger
import org.json.JSONArray

data class IntentDef(
    val action: String,
    val baseConfidence: Float,
    val patterns: List<Regex>,
    val paramExtractors: Map<String, Int> = emptyMap()
)

class IntentRouter {

    private val intents = listOf(

        // ─── Accessibility & System Interaction ──────────────────────────
        IntentDef("SEND_CURRENT_MESSAGE", 0.95f, listOf(
            Regex("send\\s+(that|it|this\\s*message)", RegexOption.IGNORE_CASE),
            Regex("^send$", RegexOption.IGNORE_CASE),
            Regex("^send\\s+it$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("LIKE_CURRENT", 0.95f, listOf(
            Regex("like\\s+(this|it)", RegexOption.IGNORE_CASE),
            Regex("^thumbs\\s*up$", RegexOption.IGNORE_CASE),
            Regex("^like$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("SCROLL_DOWN", 0.94f, listOf(
            Regex("scroll\\s*down", RegexOption.IGNORE_CASE),
            Regex("go\\s*down", RegexOption.IGNORE_CASE),
            Regex("swipe\\s*up", RegexOption.IGNORE_CASE)
        )),

        IntentDef("SCROLL_UP", 0.94f, listOf(
            Regex("scroll\\s*up", RegexOption.IGNORE_CASE),
            Regex("go\\s*up", RegexOption.IGNORE_CASE),
            Regex("swipe\\s*down", RegexOption.IGNORE_CASE)
        )),

        IntentDef("GO_BACK", 0.95f, listOf(
            Regex("go\\s*back", RegexOption.IGNORE_CASE),
            Regex("^back$", RegexOption.IGNORE_CASE),
            Regex("^previous$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("GO_HOME", 0.95f, listOf(
            Regex("go\\s*home", RegexOption.IGNORE_CASE),
            Regex("home\\s*screen", RegexOption.IGNORE_CASE),
            Regex("^home$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("READ_NOTIFICATIONS", 0.93f, listOf(
            Regex("read\\s*notifications?", RegexOption.IGNORE_CASE),
            Regex("read\\s*(my\\s*)?messages?", RegexOption.IGNORE_CASE),
            Regex("what\\s*did\\s*i\\s*miss", RegexOption.IGNORE_CASE),
            Regex("read\\s*alerts?", RegexOption.IGNORE_CASE)
        )),

        IntentDef("REMEMBER_THIS", 0.95f, listOf(
            Regex("remember\\s*this", RegexOption.IGNORE_CASE),
            Regex("save\\s*this", RegexOption.IGNORE_CASE),
            Regex("clip\\s*this", RegexOption.IGNORE_CASE)
        )),

        // ─── Voice Access & UI Operating Layer ────────────────────────
        IntentDef("CLICK_ELEMENT", 0.94f, listOf(
            Regex("^(?:click|tap|press)\\s+(?:on\\s+)?(?:the\\s+)?(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:click|tap|press)\\s+(.+)$", RegexOption.IGNORE_CASE)
        ), paramExtractors = mapOf("target" to 1)),

        IntentDef("STOP_PILOT", 0.98f, listOf(
            Regex("^(?:stop|cancel|abort|exit)\\s+pilot(?:\\s+mode)?$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("PILOT_GOAL", 0.96f, listOf(
            Regex("^(?:pilot(?:\\s+mode)?|use\\s+pilot\\s+to|auto(?:mate)?|do\\s+this\\s+for\\s+me)\\s*[:,-]?\\s*(.+)$", RegexOption.IGNORE_CASE)
        ), paramExtractors = mapOf("goal" to 1)),

        IntentDef("TYPE_AND_SEND", 0.96f, listOf(
            Regex("^(?:type|enter|write|input|reply|comment)\\s+(.+?)\\s+(?:and|then)\\s+(?:send|post|submit)(?:\\s+it)?$", RegexOption.IGNORE_CASE)
        ), paramExtractors = mapOf("text" to 1)),

        IntentDef("INPUT_TEXT", 0.94f, listOf(
            Regex("^(?:type|enter|write|input)\\s+(.+)$", RegexOption.IGNORE_CASE)
        ), paramExtractors = mapOf("text" to 1)),

        IntentDef("RECENTS", 0.95f, listOf(
            Regex("^(?:open\\s+)?recents?$", RegexOption.IGNORE_CASE),
            Regex("^(?:open\\s+|show\\s+)?recent\\s+apps?$", RegexOption.IGNORE_CASE),
            Regex("^(?:open\\s+)?app\\s+switcher$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("QUICK_SETTINGS", 0.95f, listOf(
            Regex("^(?:open\\s+|show\\s+)?quick\\s+settings?$", RegexOption.IGNORE_CASE),
            Regex("^(?:open\\s+|show\\s+)?control\\s+center$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("SPLIT_SCREEN", 0.95f, listOf(
            Regex("^(?:open\\s+|start\\s+|toggle\\s+)?split\\s+screen$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("HOTSPOT_ON", 0.95f, listOf(
            Regex("^(?:turn\\s+on|enable|start)\\s+(?:the\\s+)?(?:personal\\s+)?hotspot$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("HOTSPOT_OFF", 0.95f, listOf(
            Regex("^(?:turn\\s+off|disable|stop)\\s+(?:the\\s+)?(?:personal\\s+)?hotspot$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("LOCATION_ON", 0.95f, listOf(
            Regex("^(?:turn\\s+on|enable|start|open)\\s+(?:the\\s+)?(?:location|gps)(?:\\s+services?)?$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("LOCATION_OFF", 0.95f, listOf(
            Regex("^(?:turn\\s+off|disable|stop)\\s+(?:the\\s+)?(?:location|gps)(?:\\s+services?)?$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("MOBILE_DATA_ON", 0.95f, listOf(
            Regex("^(?:turn\\s+on|enable|start)\\s+(?:the\\s+)?(?:mobile|cellular)\\s+data$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("MOBILE_DATA_OFF", 0.95f, listOf(
            Regex("^(?:turn\\s+off|disable|stop)\\s+(?:the\\s+)?(?:mobile|cellular)\\s+data$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("AIRPLANE_ON", 0.95f, listOf(
            Regex("^(?:turn\\s+on|enable|start)\\s+(?:the\\s+)?(?:airplane|aeroplane|flight)\\s+mode$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("AIRPLANE_OFF", 0.95f, listOf(
            Regex("^(?:turn\\s+off|disable|stop)\\s+(?:the\\s+)?(?:airplane|aeroplane|flight)\\s+mode$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("BATTERY_SAVER_ON", 0.95f, listOf(
            Regex("^(?:turn\\s+on|enable|start)\\s+(?:the\\s+)?(?:battery|power)\\s+(?:saver|saving)(?:\\s+mode)?$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("READ_SCREEN", 0.94f, listOf(
            Regex("^(?:what(?:'s|\\s+is)\\s+on\\s+(?:my\\s+)?screen|read\\s+(?:the\\s+|my\\s+)?screen|summarize\\s+(?:the\\s+|my\\s+)?screen)$", RegexOption.IGNORE_CASE)
        )),

        // ─── Communication & Messaging ────────────────────────────────
        // MESSAGE_GROUP out-ranks SEND_MESSAGE so "message the family group
        // saying …" is never parsed as a recipient. SEND_WHATSAPP_MESSAGE and
        // SEND_UNSUPPORTED_CHANNEL out-rank SEND_MESSAGE so the channel is
        // resolved first. SEND_CURRENT_MESSAGE above stays untouched.
        IntentDef("MESSAGE_GROUP", 0.95f, listOf(
            Regex("^(?:send\\s+)?(?:message|text)\\s+(?:the\\s+)?(.+?\\s+group)\\s+(?:on\\s+whatsapp\\s+)?(?:saying|that|:)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:send\\s+)?(?:message|text)\\s+(?:the\\s+)?(.+?\\s+group)\\s+(?:on\\s+whatsapp\\s+)?(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:send\\s+)?(?:the\\s+)?(.+?\\s+group)\\s+(?:a\\s+)?(?:whatsapp(?:\\s+message)?\\s+)?(?:saying|that|:)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:send\\s+)?(?:the\\s+)?(.+?\\s+group)\\s+(?:a\\s+)?(?:whatsapp(?:\\s+message)?\\s+)(.+)$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("SEND_WHATSAPP_MESSAGE", 0.94f, listOf(
            Regex("^(?:send\\s+)?(?:a\\s+|an\\s+)?(?:message|text)\\s+to\\s+(.+?)\\s+(?:on|via|through)\\s+whatsapp\\s+(?:saying|that|:)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:send\\s+)?(?:a\\s+|an\\s+)?(?:message|text)\\s+to\\s+(.+?)\\s+(?:on|via|through)\\s+whatsapp$", RegexOption.IGNORE_CASE),
            Regex("^(?:send\\s+)?(?:message|text)\\s+(?!(?:a|an|the)\\b)(.+?)\\s+(?:on|via|through)\\s+whatsapp\\s+(?:saying|that|:)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:send\\s+)?(?:message|text)\\s+(?!(?:a|an|the)\\b)(.+?)\\s+(?:on|via|through)\\s+whatsapp\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:send\\s+)?(?:a\\s+|an\\s+)?whatsapp(?:\\s+message)?\\s+to\\s+(.+?)\\s+(?:saying|that|:)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:send\\s+)?(?:a\\s+|an\\s+)?whatsapp(?:\\s+message)?\\s+(?:saying|that|:)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:send\\s+)?(?:a\\s+|an\\s+)?whatsapp(?:\\s+message)?\\s+to\\s+(.+?)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:send\\s+)?(?:a\\s+|an\\s+)?whatsapp(?:\\s+message)?\\s+to\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:send\\s+)?whatsapp(?:\\s+message)?\\s+(.+?)\\s+(?:saying|that|:)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:send\\s+)?(?!(?:a|an|the|message|messages|text|sms|to)\\b)(.+?)\\s+(?:a\\s+)?whatsapp(?:\\s+message)?\\s+(?:saying|that|:)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:send\\s+)?(?!(?:a|an|the|message|messages|text|sms|to)\\b)(.+?)\\s+(?:a\\s+)?whatsapp(?:\\s+message)?\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^whatsapp\\s+(?!(?:message|to|a|an|the)\\b)(.+?)\\s+(?:saying|that|:)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^whatsapp\\s+(?!(?:message|to|a|an|the)\\b)(.+?)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:send\\s+)?(?:a\\s+|an\\s+)?whatsapp(?:\\s+message)?\\s+(?!to\\b)(.+)$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("SEND_UNSUPPORTED_CHANNEL", 0.93f, listOf(
            Regex("^send\\s+(?:a\\s+|an\\s+)?(?!(?:a|an|the|whatsapp|text|message|messages|sms)\\b)([a-zA-Z0-9]+)\\s+message\\s+to\\s+(.+?)\\s+(?:saying|that|:)?\\s*(.+)$", RegexOption.IGNORE_CASE),
            Regex("^send\\s+(?:a\\s+|an\\s+)?(?!(?:a|an|the|whatsapp|text|message|messages|sms)\\b)([a-zA-Z0-9]+)\\s+message\\s+(.+?)\\s+(?:saying|that|:)?\\s*(.+)$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("SEND_MESSAGE", 0.92f, listOf(
            Regex("^(?:send\\s+)?(?:a\\s+|an\\s+)?(?:text|message|sms)\\s+to\\s+(.+?)\\s+(?:saying|that|:)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:text|message)\\s+(?:saying|that)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:send\\s+)?(?:a\\s+|an\\s+)?(?:text|message|sms)\\s+to\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:text|message)\\s+(.+?)\\s+(?:saying|that|:)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:text|message)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^tell\\s+(?!me\\b)(.+?)\\s+(?:that|to)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^tell\\s+(?!me\\b)(.+?)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^send\\s+this\\s+to\\s+(.+)$", RegexOption.IGNORE_CASE)
        )),

        IntentDef("CONTACT_LOOKUP", 0.91f, listOf(
            Regex("^(?:get|show|look\\s*up|find|do\\s+i\\s+have)\\s+(.+?)(?:'s)?\\s+(?:number|phone|contact)$", RegexOption.IGNORE_CASE),
            Regex("^(?:find|look\\s*up)\\s+(?:the\\s+)?(?:contact|number|phone)\\s+(?:for\\s+)?(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:find|look\\s*up)\\s+(.+)$", RegexOption.IGNORE_CASE)
        )),


        // ─── WiFi ──────────────────────────────────────────────────────
        IntentDef("WIFI_ON", 0.93f, listOf(
            Regex("turn\\s*(on|enable)\\s*wi.?fi", RegexOption.IGNORE_CASE),
            Regex("wi.?fi\\s*(on|enable|connect)", RegexOption.IGNORE_CASE),
            Regex("enable\\s*wi.?fi", RegexOption.IGNORE_CASE)
        )),
        IntentDef("WIFI_OFF", 0.93f, listOf(
            Regex("turn\\s*(off|disable)\\s*wi.?fi", RegexOption.IGNORE_CASE),
            Regex("wi.?fi\\s*(off|disable|disconnect)", RegexOption.IGNORE_CASE)
        )),

        // ─── Bluetooth ─────────────────────────────────────────────────
        IntentDef("BLUETOOTH_ON", 0.92f, listOf(
            Regex("turn\\s*(on|enable)\\s*bluetooth", RegexOption.IGNORE_CASE),
            Regex("bluetooth\\s*(on|enable)", RegexOption.IGNORE_CASE),
            Regex("enable\\s*bluetooth", RegexOption.IGNORE_CASE)
        )),
        IntentDef("BLUETOOTH_OFF", 0.92f, listOf(
            Regex("turn\\s*(off|disable)\\s*bluetooth", RegexOption.IGNORE_CASE),
            Regex("bluetooth\\s*(off|disable)", RegexOption.IGNORE_CASE)
        )),

        IntentDef("SET_VOLUME", 0.95f, listOf(
            Regex("(?:set|change|adjust)\\s+(?:the\\s+)?volume\\s+(?:to\\s+)?(\\d+)(?:\\s*(?:percent|%))?", RegexOption.IGNORE_CASE),
            Regex("(?:set|change|adjust)\\s+(?:the\\s+)?volume\\s+(?:to\\s+)?(zero|ten|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred)(?:\\s*(?:percent|%))?", RegexOption.IGNORE_CASE)
        ), mapOf("level" to 1)),
        IntentDef("VOLUME_UP", 0.92f, listOf(
            Regex("volume\\s*(up|increase|louder|raise)", RegexOption.IGNORE_CASE),
            Regex("(increase|raise|turn\\s*up)\\s*(the\\s*)?volume", RegexOption.IGNORE_CASE),
            Regex("^louder$", RegexOption.IGNORE_CASE)
        )),
        IntentDef("VOLUME_DOWN", 0.92f, listOf(
            Regex("volume\\s*(down|decrease|lower|quiet)", RegexOption.IGNORE_CASE),
            Regex("(decrease|lower|turn\\s*down)\\s*(the\\s*)?volume", RegexOption.IGNORE_CASE),
            Regex("^quieter$", RegexOption.IGNORE_CASE)
        )),

        // ─── Volume & Device Settings ─────────────────────────────────
        IntentDef("VOLUME_MAX", 0.95f, listOf(
            Regex("(?:volume\\s*(?:to\\s*)?max|max\\s*volume|full\\s*volume|turn\\s*volume\\s*(?:all\\s*the\\s*way\\s*)?up)", RegexOption.IGNORE_CASE)
        )),
        IntentDef("VOLUME_MIN", 0.95f, listOf(
            Regex("(?:volume\\s*(?:to\\s*)?min|min\\s*volume|lowest\\s*volume|minimum\\s*volume)", RegexOption.IGNORE_CASE)
        )),
        IntentDef("MUTE", 0.95f, listOf(
            Regex("^(?:mute|mute\\s+volume|mute\\s+audio)$", RegexOption.IGNORE_CASE)
        )),
        IntentDef("OPEN_SETTINGS", 0.95f, listOf(
            Regex("^(?:open|go\\s+to)\\s+(?:phone\\s+)?settings?$", RegexOption.IGNORE_CASE),
            Regex("^settings?$", RegexOption.IGNORE_CASE)
        )),
        IntentDef("OPEN_WIFI_SETTINGS", 0.95f, listOf(
            Regex("^(?:open|go\\s+to)\\s+wifi\\s+settings?$", RegexOption.IGNORE_CASE)
        )),
        IntentDef("OPEN_BLUETOOTH_SETTINGS", 0.95f, listOf(
            Regex("^(?:open|go\\s+to)\\s+bluetooth\\s+settings?$", RegexOption.IGNORE_CASE)
        )),

        // ─── Silent ────────────────────────────────────────────────────
        IntentDef("SILENT_MODE", 0.93f, listOf(
            Regex("(silent|silence|mute)\\s*(mode|phone|device)?", RegexOption.IGNORE_CASE),
            Regex("(put|set)\\s*(on\\s*)?silent", RegexOption.IGNORE_CASE),
            Regex("do not disturb", RegexOption.IGNORE_CASE)
        )),
        IntentDef("VIBRATE_MODE", 0.90f, listOf(
            Regex("vibrate\\s*(mode)?", RegexOption.IGNORE_CASE)
        )),
        IntentDef("NORMAL_MODE", 0.90f, listOf(
            Regex("(normal|ring|ringer)\\s*mode", RegexOption.IGNORE_CASE),
            Regex("unmute", RegexOption.IGNORE_CASE)
        )),

        // ─── Flashlight ────────────────────────────────────────────────
        IntentDef("FLASHLIGHT_ON", 0.95f, listOf(
            Regex("turn\\s*(on|enable)\\s*(the\\s*)?flashlight", RegexOption.IGNORE_CASE),
            Regex("flashlight\\s*(on|enable)", RegexOption.IGNORE_CASE),
            Regex("torch\\s*(on|enable|please)?", RegexOption.IGNORE_CASE),
            Regex("(switch|put)\\s*(on\\s*)?torch", RegexOption.IGNORE_CASE)
        )),
        IntentDef("FLASHLIGHT_OFF", 0.95f, listOf(
            Regex("turn\\s*(off|disable)\\s*(the\\s*)?flashlight", RegexOption.IGNORE_CASE),
            Regex("flashlight\\s*(off|disable)", RegexOption.IGNORE_CASE),
            Regex("torch\\s*(off|disable)", RegexOption.IGNORE_CASE)
        )),

        // ─── Brightness ────────────────────────────────────────────────
        IntentDef("BRIGHTNESS_UP", 0.90f, listOf(
            Regex("brightness\\s*(up|increase|higher|max)", RegexOption.IGNORE_CASE),
            Regex("(increase|raise)\\s*(the\\s*)?brightness", RegexOption.IGNORE_CASE),
            Regex("^brighter$", RegexOption.IGNORE_CASE)
        )),
        IntentDef("BRIGHTNESS_DOWN", 0.90f, listOf(
            Regex("brightness\\s*(down|decrease|lower|dim|min)", RegexOption.IGNORE_CASE),
            Regex("(decrease|lower|dim)\\s*(the\\s*)?brightness", RegexOption.IGNORE_CASE),
            Regex("^dimmer$", RegexOption.IGNORE_CASE)
        )),

        // ─── Screenshot ────────────────────────────────────────────────
        IntentDef("SCREENSHOT", 0.95f, listOf(
            Regex("take\\s*(a\\s*)?screenshot", RegexOption.IGNORE_CASE),
            Regex("^screenshot$", RegexOption.IGNORE_CASE),
            Regex("capture\\s*(the\\s*)?screen", RegexOption.IGNORE_CASE)
        )),

        // ─── Media ─────────────────────────────────────────────────────
        IntentDef("PLAY_MUSIC", 0.90f, listOf(
            Regex("play\\s*(music|song|audio|media|podcast|something)", RegexOption.IGNORE_CASE),
            Regex("(start|resume)\\s*(playing|music|song)", RegexOption.IGNORE_CASE)
        )),
        IntentDef("PAUSE_MUSIC", 0.90f, listOf(
            Regex("pause\\s*(music|song|audio|media)?", RegexOption.IGNORE_CASE),
            Regex("stop\\s*(playing|music|song)", RegexOption.IGNORE_CASE)
        )),
        IntentDef("NEXT_TRACK", 0.91f, listOf(
            Regex("(next|skip)\\s*(song|track|music)?", RegexOption.IGNORE_CASE)
        )),
        IntentDef("PREV_TRACK", 0.91f, listOf(
            Regex("(previous|prev|back)\\s*(song|track|music)?", RegexOption.IGNORE_CASE)
        )),

        // ─── Alarm & Timer ─────────────────────────────────────────────
        IntentDef("SHOW_TIMERS", 0.92f, listOf(
            Regex("(show|open|view)\\s*(my\\s*)?timers?", RegexOption.IGNORE_CASE),
            Regex("timers?\\s*(list|status)", RegexOption.IGNORE_CASE)
        )),
        IntentDef("SHOW_ALARMS", 0.92f, listOf(
            Regex("(show|open|view)\\s*(my\\s*)?alarms?", RegexOption.IGNORE_CASE),
            Regex("alarms?\\s*(list|status)", RegexOption.IGNORE_CASE)
        )),
        IntentDef("SET_ALARM", 0.92f, listOf(
            Regex("set\\s*(an?\\s*)?alarm", RegexOption.IGNORE_CASE),
            Regex("wake\\s*me\\s*(up)?", RegexOption.IGNORE_CASE),
            Regex("alarm\\s*(at|for)", RegexOption.IGNORE_CASE)
        )),
        IntentDef("SET_TIMER", 0.92f, listOf(
            Regex("set\\s*(a\\s*)?timer", RegexOption.IGNORE_CASE),
            Regex("start\\s*(a\\s*)?timer", RegexOption.IGNORE_CASE),
            Regex("\\d+\\s*(minute|min|second|sec|hour)s?\\s*timer", RegexOption.IGNORE_CASE)
        )),

        // ─── Battery ───────────────────────────────────────────────────
        IntentDef("BATTERY_SAVER_ON", 0.91f, listOf(
            Regex("(turn\\s*on|enable)\\s*battery\\s*sav", RegexOption.IGNORE_CASE),
            Regex("battery\\s*saver", RegexOption.IGNORE_CASE)
        )),
        IntentDef("BATTERY_STATUS", 0.90f, listOf(
            Regex("(battery|charge)\\s*(level|status|percent)?", RegexOption.IGNORE_CASE),
            Regex("how\\s*much\\s*(battery|charge)", RegexOption.IGNORE_CASE)
        )),

        // ─── Navigation & Maps ─────────────────────────────────────────
        IntentDef("MAPS_DISTANCE", 0.93f, listOf(
            Regex("^(?:check\\s+|find\\s+|what(?:'s|\\s+is)\\s+(?:the\\s+)?)?distance\\s+(?:between\\s+)?(?:my\\s+location|here|current\\s+location)\\s+(?:and|to)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^how\\s+far\\s+is\\s+(.+?)(?:\\s+from\\s+(?:my\\s+location|here))?$", RegexOption.IGNORE_CASE)
        ), paramExtractors = mapOf("destination" to 1)),

        IntentDef("PLAN_MULTI_STOP", 0.92f, listOf(
            Regex("^(?:best\\s+order\\s+(?:to\\s+(?:visit|go))?|plan\\s+(?:a\\s+)?route\\s+(?:for|to)|visit\\s+places)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:check\\s+)?(?:\\d+\\s+places|places)\\s*[:\\-]?\\s*(.+)$", RegexOption.IGNORE_CASE)
        ), paramExtractors = mapOf("places" to 1)),

        IntentDef("NAVIGATE", 0.91f, listOf(
            Regex("navigate\\s*to\\s*(.+)", RegexOption.IGNORE_CASE),
            Regex("directions?\\s*to\\s*(.+)", RegexOption.IGNORE_CASE),
            Regex("take\\s*me\\s*to\\s*(.+)", RegexOption.IGNORE_CASE),
            Regex("how\\s*do\\s*i\\s*get\\s*to\\s*(.+)", RegexOption.IGNORE_CASE)
        ), paramExtractors = mapOf("destination" to 1)),

        IntentDef("BOOK_MOVIE", 0.91f, listOf(
            Regex("^book\\s+(?:a\\s+)?(?:movie|ticket|tickets)(?:\\s+(?:(?:for|to)\\s+)?(.+))?$", RegexOption.IGNORE_CASE),
            Regex("^book\\s+(.+?)\\s+(?:movie|tickets?)$", RegexOption.IGNORE_CASE)
        ), paramExtractors = mapOf("movie" to 1)),

        // ─── Mode System ───────────────────────────────────────────────
        IntentDef("MODE_ACTIVATE", 0.95f, listOf(
            Regex("(driving|drive)\\s*mode", RegexOption.IGNORE_CASE),
            Regex("(study|focus)\\s*mode", RegexOption.IGNORE_CASE),
            Regex("(sleep|bedtime|night)\\s*mode", RegexOption.IGNORE_CASE),
            Regex("(meeting|office)\\s*mode", RegexOption.IGNORE_CASE),
            Regex("(morning|good\\s*morning)\\s*mode", RegexOption.IGNORE_CASE)
        )),

        // ─── Lock ──────────────────────────────────────────────────────
        IntentDef("LOCK_PHONE", 0.93f, listOf(
            Regex("lock\\s*(the\\s*)?(phone|screen|device)", RegexOption.IGNORE_CASE),
            Regex("turn\\s*off\\s*(the\\s*)?screen", RegexOption.IGNORE_CASE)
        )),

        // ─── Camera ────────────────────────────────────────────────────
        IntentDef("TAKE_PHOTO", 0.94f, listOf(
            Regex("^(?:take|click|capture|snap)\\s+(?:a\\s+)?(?:photo|picture|pic|selfie)(?:\\s+in\\s+(\\d+)\\s*(?:seconds|secs|s))?$", RegexOption.IGNORE_CASE),
            Regex("^(?:take|click|capture|snap)\\s+(?:a\\s+)?(?:photo|picture|pic|selfie)(?:\\s+at\\s+(.+))?$", RegexOption.IGNORE_CASE),
            Regex("^(?:take|click|capture|snap)\\s+(?:a\\s+)?(?:photo|picture|pic|selfie)$", RegexOption.IGNORE_CASE)
        ), paramExtractors = mapOf("delay_seconds" to 1, "scheduled_time" to 1)),

        IntentDef("RECORD_VIDEO", 0.94f, listOf(
            Regex("^(?:record|shoot|take)\\s+(?:a\\s+)?video(?:\\s+for\\s+(\\d+)\\s*(?:seconds|secs|s))?$", RegexOption.IGNORE_CASE),
            Regex("^(?:record|shoot|take)\\s+(?:a\\s+)?video$", RegexOption.IGNORE_CASE),
            Regex("^start\\s+recording\\s+video$", RegexOption.IGNORE_CASE)
        ), paramExtractors = mapOf("duration_seconds" to 1)),

        // ─── App Management ───────────────────────────────────────────
        IntentDef("CLOSE_APP", 0.94f, listOf(
            Regex("^(?:close|kill|exit|quit|stop)\\s+(?:the\\s+)?(.+?)(?:\\s+app)?$", RegexOption.IGNORE_CASE),
            Regex("^(?:close|exit|quit)\\s+(?:this|current|active)(?:\\s+app)?$", RegexOption.IGNORE_CASE),
            Regex("^(?:close|exit|quit)\\s+app$", RegexOption.IGNORE_CASE),
            Regex("^(?:close|exit|quit)\\s+this$", RegexOption.IGNORE_CASE),
            Regex("^close$", RegexOption.IGNORE_CASE),
            Regex("^exit$", RegexOption.IGNORE_CASE)
        ), paramExtractors = mapOf("app_name" to 1)),

        IntentDef("OPEN_APP", 0.88f, listOf(
            Regex("open\\s+the\\s+(.+?)\\s*app", RegexOption.IGNORE_CASE),
            Regex("^open\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^launch\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^start\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^go\\s+to\\s+(.+)$", RegexOption.IGNORE_CASE)
        ), paramExtractors = mapOf("app_name" to 1)),

        // ─── Call ──────────────────────────────────────────────────────
        IntentDef("CALL_CONTACT", 0.90f, listOf(
            Regex("^call\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(?:phone|ring|dial)\\s+(.+)$", RegexOption.IGNORE_CASE)
        ), paramExtractors = mapOf("contact" to 1)),

        // ─── Google Web Search ("check <anything>") ────────────────────
        IntentDef("GOOGLE_SEARCH", 0.89f, listOf(
            Regex("^(?:check|google|search(?:\\s+on\\s+google)?|look\\s+up(?:\\s+on\\s+google)?)\\s+(.+)$", RegexOption.IGNORE_CASE)
        ), paramExtractors = mapOf("query" to 1)),

        // ─── Conversational ─────────────────────────────────────────────
        IntentDef("GREETING", 0.95f, listOf(
            Regex("^(hello|hi|hey|yo|good\\s*morning|good\\s*afternoon|good\\s*evening)\\b", RegexOption.IGNORE_CASE)
        )),
        IntentDef("THANKS", 0.97f, listOf(
            Regex("^(thank\\s*you|thanks|thx|thank)\\b", RegexOption.IGNORE_CASE)
        )),
        IntentDef("TIME", 0.98f, listOf(
            Regex("what('s| is)\\s+the\\s+time", RegexOption.IGNORE_CASE),
            Regex("what\\s+time\\s+is\\s+it", RegexOption.IGNORE_CASE),
            Regex("^time$", RegexOption.IGNORE_CASE),
            Regex("^current\\s+time$", RegexOption.IGNORE_CASE)
        )),
        IntentDef("DATE", 0.98f, listOf(
            Regex("what('s| is)\\s+the\\s+date", RegexOption.IGNORE_CASE),
            Regex("what('s| is)\\s+today", RegexOption.IGNORE_CASE),
            Regex("what\\s+day\\s+is\\s+it", RegexOption.IGNORE_CASE),
            Regex("^date$", RegexOption.IGNORE_CASE)
        )),
        IntentDef("CAPABILITIES", 0.95f, listOf(
            Regex("what\\s+can\\s+you\\s+do", RegexOption.IGNORE_CASE),
            Regex("^help$", RegexOption.IGNORE_CASE),
            Regex("help\\s+me", RegexOption.IGNORE_CASE)
        )),
        IntentDef("SMALLTALK", 0.90f, listOf(
            Regex("how\\s+are\\s+you", RegexOption.IGNORE_CASE),
            Regex("who\\s+are\\s+you", RegexOption.IGNORE_CASE),
            Regex("what('s| is)\\s+your\\s+name", RegexOption.IGNORE_CASE),
            Regex("(what('s| is)|tell\\s*me).*your\\s+name", RegexOption.IGNORE_CASE),
            Regex("^your\\s+name", RegexOption.IGNORE_CASE),
            Regex("are\\s+you\\s+there", RegexOption.IGNORE_CASE),
            Regex("^are\\s+you$", RegexOption.IGNORE_CASE),
            Regex("are\\s+you\\s+(awake|online|listening|alive|real|still)", RegexOption.IGNORE_CASE),
            Regex("^you\\s+there$", RegexOption.IGNORE_CASE),
            Regex("what('s| is)\\s+that", RegexOption.IGNORE_CASE),
            Regex("what('s| is)\\s+up", RegexOption.IGNORE_CASE),
            Regex("good\\s+job", RegexOption.IGNORE_CASE),
            Regex("you('re| are)\\s+(great|awesome|the\\s+best|amazing)", RegexOption.IGNORE_CASE)
        ))
    )

    fun route(perceived: String): IntentResult {
        val trimmed = perceived.trim()

        // Check for smart chain commands joined by "and" or "then"
        if (trimmed.contains(" and ", ignoreCase = true) || trimmed.contains(" then ", ignoreCase = true)) {
            val parts = trimmed.split(Regex("\\s+(and|then)\\s+", RegexOption.IGNORE_CASE))
            if (parts.size > 1) {
                val stepActions = mutableListOf<String>()
                for (part in parts) {
                    val subIntent = routeSingle(part)
                    if (subIntent.action != "UNKNOWN") {
                        if (subIntent.action == "OPEN_APP" && subIntent.params.containsKey("app_name")) {
                            stepActions.add("OPEN_APP:${subIntent.params["app_name"]}")
                        } else {
                            stepActions.add(subIntent.action)
                        }
                    }
                }
                if (stepActions.size > 1) {
                    val jsonArray = JSONArray()
                    stepActions.forEach { jsonArray.put(it) }
                    VoxynLogger.i("Chain command routed: $stepActions", "INTENT")
                    return IntentResult(
                        action = "CHAIN",
                        params = mapOf("steps" to jsonArray.toString()),
                        confidence = 0.95f,
                        rawInput = perceived
                    )
                }
            }
        }

        return routeSingle(trimmed)
    }

    private fun routeSingle(trimmed: String): IntentResult {
        var bestMatch: IntentResult? = null
        var bestConfidence = 0f

        for (intent in intents) {
            for ((patternIndex, pattern) in intent.patterns.withIndex()) {
                val match = pattern.find(trimmed) ?: continue
                val params = mutableMapOf<String, String>()

                if (intent.action in COMMUNICATION_ACTIONS) {
                    params.putAll(communicationParams(intent.action, match, patternIndex))
                } else if (intent.action == "SET_ALARM") {
                    params.putAll(alarmTimeParams(trimmed) ?: mapOf("needs_clarification" to "time"))
                } else if (intent.action == "SET_TIMER") {
                    params.putAll(timerDurationParams(trimmed) ?: mapOf("needs_clarification" to "duration"))
                } else {
                    for ((paramName, groupIndex) in intent.paramExtractors) {
                        runCatching {
                            val value = match.groupValues.getOrNull(groupIndex)?.trim() ?: ""
                            if (value.isNotEmpty()) params[paramName] = value
                        }
                    }
                }

                if (intent.action == "MODE_ACTIVATE") {
                    params["mode_name"] = when {
                        trimmed.contains("driv", ignoreCase = true)    -> "driving"
                        trimmed.contains("study", ignoreCase = true)   -> "study"
                        trimmed.contains("focus", ignoreCase = true)   -> "study"
                        trimmed.contains("sleep", ignoreCase = true)   -> "sleep"
                        trimmed.contains("night", ignoreCase = true)   -> "sleep"
                        trimmed.contains("meeting", ignoreCase = true) -> "meeting"
                        trimmed.contains("morning", ignoreCase = true) -> "morning"
                        else -> "unknown"
                    }
                }

                if (intent.baseConfidence > bestConfidence) {
                    bestConfidence = intent.baseConfidence
                    bestMatch = IntentResult(
                        action = intent.action,
                        params = params,
                        confidence = bestConfidence,
                        rawInput = trimmed
                    )
                }
            }
        }

        if (bestMatch != null) {
            VoxynLogger.i("Intent: ${bestMatch.action} (${bestMatch.confidence}) params=${bestMatch.params}", "INTENT")
            return bestMatch
        }

        VoxynLogger.w("No intent matched: '$trimmed'", "INTENT")
        return IntentResult(action = "UNKNOWN", rawInput = trimmed, confidence = 0.1f)
    }

    /** Parses a clock time from an alarm request or a short clarification reply. */
    fun alarmTimeParams(input: String): Map<String, String>? {
        val match = Regex(
            "^(?:.*?\\b(?:at|for)\\s+)?(\\d{1,2})(?::(\\d{2}))?\\s*(a\\.?m\\.?|p\\.?m\\.?)?(?=\\s|$)",
            RegexOption.IGNORE_CASE
        ).find(input.trim()) ?: return null
        val rawHour = match.groupValues[1].toIntOrNull() ?: return null
        val minutes = match.groupValues[2].ifBlank { "0" }.toIntOrNull() ?: return null
        val meridiem = match.groupValues[3].replace(".", "").lowercase()
        if (minutes !in 0..59 || rawHour !in 0..23) return null
        if (meridiem.isNotBlank() && rawHour !in 1..12) return null
        if (meridiem.isBlank() && rawHour in 1..12) {
            return mapOf(
                "hour" to rawHour.toString(),
                "minutes" to minutes.toString(),
                "needs_clarification" to "AM or PM"
            )
        }
        val hour = when (meridiem) {
            "am" -> rawHour % 12
            "pm" -> (rawHour % 12) + 12
            else -> rawHour
        }
        return mapOf("hour" to hour.toString(), "minutes" to minutes.toString())
    }

    /** Parses explicit timer durations and marks bare numbers for clarification. */
    fun timerDurationParams(input: String): Map<String, String>? {
        val match = Regex("(\\d+)\\s*(seconds?|secs?|s|minutes?|mins?|m|hours?|hrs?|h)?\\b", RegexOption.IGNORE_CASE)
            .find(input.trim()) ?: return null
        val amount = match.groupValues[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
        val unit = match.groupValues[2].lowercase()
        if (unit.isBlank()) return mapOf("duration_amount" to amount.toString(), "needs_clarification" to "unit")
        val multiplier = when {
            unit.startsWith("h") -> 3600
            unit.startsWith("m") -> 60
            else -> 1
        }
        return mapOf("length_seconds" to (amount * multiplier).toString())
    }

    @Suppress("UNUSED_PARAMETER")
    fun fallback(intent: IntentResult): IntentResult? = null

    fun buildSteps(intent: IntentResult): List<ActionStep> = listOf(
        ActionStep(
            id = "step_0",
            description = intent.action,
            actionType = intent.action,
            params = intent.params
        )
    )

    companion object {
        val COMMUNICATION_ACTIONS = setOf(
            "SEND_MESSAGE", "SEND_WHATSAPP_MESSAGE", "MESSAGE_GROUP",
            "CONTACT_LOOKUP", "SEND_UNSUPPORTED_CHANNEL"
        )

        /**
         * Extracts communication params per matched pattern. Communication
         * patterns do not share a uniform group layout, so extraction is done
         * explicitly instead of via IntentDef.paramExtractors.
         */
        fun communicationParams(
            action: String,
            match: MatchResult,
            patternIndex: Int
        ): Map<String, String> = when (action) {
            "MESSAGE_GROUP" -> mapOf(
                "group" to (match.groupValues.getOrNull(1)?.trim()?.removePrefix("the ") ?: ""),
                "message" to (match.groupValues.getOrNull(2)?.trim() ?: "")
            )
            "SEND_WHATSAPP_MESSAGE" -> when (patternIndex) {
                5 -> mapOf(
                    "channel" to "whatsapp",
                    "message" to (match.groupValues.getOrNull(1)?.trim() ?: "")
                )
                else -> buildMap {
                    put("channel", "whatsapp")
                    (match.groupValues.getOrNull(1)?.trim() ?: "").takeIf { it.isNotEmpty() }?.let { put("recipient", it) }
                    (match.groupValues.getOrNull(2)?.trim() ?: "").takeIf { it.isNotEmpty() }?.let { put("message", it) }
                }
            }
            "SEND_MESSAGE" -> when {
                // "(text|message) saying/that <body>" → body only, recipient unknown
                match.groupValues.size == 2 && match.value.lowercase().let {
                    it.startsWith("text saying") || it.startsWith("text that") ||
                        it.startsWith("message saying") || it.startsWith("message that")
                } -> mapOf("message" to (match.groupValues.getOrNull(1)?.trim() ?: ""))
                // "send this to <recipient>" → recipient + screen-content marker
                match.value.lowercase().startsWith("send this to ") -> mapOf(
                    "channel" to "sms",
                    "recipient" to (match.groupValues.getOrNull(1)?.trim() ?: ""),
                    "message" to "<screen>"
                )
                else -> buildMap {
                    put("channel", "sms")
                    (match.groupValues.getOrNull(1)?.trim() ?: "").takeIf { it.isNotEmpty() }?.let { put("recipient", it) }
                    (match.groupValues.getOrNull(2)?.trim() ?: "").takeIf { it.isNotEmpty() }?.let { put("message", it) }
                }
            }
            "SEND_UNSUPPORTED_CHANNEL" -> mapOf(
                "channel" to (match.groupValues.getOrNull(1)?.trim() ?: ""),
                "recipient" to (match.groupValues.getOrNull(2)?.trim() ?: ""),
                "message" to (match.groupValues.getOrNull(3)?.trim() ?: "")
            )
            "CONTACT_LOOKUP" -> mapOf(
                "contact" to (match.groupValues.getOrNull(1)?.trim() ?: "")
            )
            else -> emptyMap()
        }
    }
}
