package app.nightowl.core.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

data class PronunciationRule(val find: String, val replace: String, val wholeWord: Boolean = true)

data class Settings(
    // Voice
    val ttsEngine: String = "",          // package name, "" = system default
    val ttsVoice: String = "",           // Voice.name, "" = engine default
    val favoriteVoices: Set<String> = emptySet(), // "engine|voice"
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    val sentencePauseMs: Int = 0,
    val skipFootnotes: Boolean = true,
    val skipUrls: Boolean = true,
    val rules: List<PronunciationRule> = emptyList(),
    // Audio
    val skipBackSec: Int = 15,
    val skipForwardSec: Int = 30,
    val skipSilence: Boolean = false,
    val volumeBoost: Int = 0,            // 0..3 (millibels * 500)
    val smartRewind: Boolean = true,
    // Sleep
    val sleepDefaultMin: Int = 30,
    val sleepFadeSec: Int = 30,
    val shakeToExtend: Boolean = true,
    val bedtimeAuto: Boolean = false,
    val bedtimeStartHour: Int = 22,
    val bedtimeEndHour: Int = 6,
    val rewindAfterSleepSec: Int = 60,
    // Reader
    val theme: String = "system",        // system | light | dark | black | sepia
    val fontSize: Int = 19,
    val fontFamily: String = "serif",
    val lineHeight: Float = 1.55f,
    val margin: Int = 20,
    val justify: Boolean = false,
    val keepScreenOn: Boolean = true,
    val followTts: Boolean = true,
    val volumeKeysTurnPages: Boolean = false,
    val pageMode: Boolean = true,        // turn pages (swipe / tap the edges) instead of one long scroll
    // Page turning (reader)
    val tapZones: String = "sides",      // sides | topbottom | anywhere | off
    val tapSwap: Boolean = false,        // left-handed: swap back / forward zones
    val middleTap: String = "menu",      // menu | none
    val swipeTurn: Boolean = true,
    val pageAnim: String = "slide",      // slide | none
    val volumeKeysReverse: Boolean = false,
    val doubleTap: String = "read",      // read | none
    // Display
    val fullScreen: Boolean = false,     // hide status + navigation bars while reading
    val autoHideMenus: Boolean = true,   // hide the reader controls once you turn a page
    val orientation: String = "auto",    // auto | portrait | landscape
    val readerBrightness: Float = -1f,   // -1 = follow the system
    val footPage: Boolean = true,
    val footPercent: Boolean = true,
    val footChapter: Boolean = false,
    val footClock: Boolean = false,
    val footBattery: Boolean = false,
    // Text
    val boldText: Boolean = false,
    val letterSpacing: Float = 0f,       // em
    val paraSpacing: Float = 0.9f,       // em between paragraphs
    val indent: Boolean = false,         // first-line indent
    val hyphenate: Boolean = true,
    val marginV: Int = 16,               // dp top & bottom
    // Colours (0 = use the theme's)
    val customText: Long = 0L,
    val customBg: Long = 0L,
    val customHighlight: Long = 0L,
    val librarySort: String = "recent",
    val libraryGrid: Boolean = true,
    val dropboxSync: Boolean = true,
    // Auto-import
    val autoImport: Boolean = false,
    val autoFolders: List<String> = emptyList(),   // folder (tree) uris on the phone
    val autoDropbox: Boolean = false,
    val autoDropboxPath: String = "/Night Reader/Inbox",
    val autoDropboxStream: Boolean = true,
    // Look & behaviour
    val appStyle: String = "midnight",          // classic | midnight | paper | dusk
    val keepPlayingAfterClose: Boolean = false,  // keep reading after the app is closed (not just the screen off)
    val smoothSpeech: Boolean = true,            // send a few sentences at a time = fewer pauses
    // In-app captions for read-aloud books
    val captionsOn: Boolean = false,
    val captionSize: Int = 1,                    // 0 small, 1 medium, 2 large
    val captionLift: Int = 0,                    // dp the caption box was dragged up from its default spot
    // KOReader sync (open "kosync" protocol, works with KOReader, Readest and self-hosted servers)
    val koOn: Boolean = false,
    val koServer: String = "https://sync.koreader.rocks",
    val koUser: String = "",
    val koKey: String = "",                      // MD5 of the password, as the protocol expects
    val deviceId: String = "",
)

object Prefs {
    private lateinit var sp: SharedPreferences
    private val _s = MutableStateFlow(Settings())
    val settings: StateFlow<Settings> = _s
    val current: Settings get() = _s.value

    @Synchronized
    fun init(context: Context) {
        if (::sp.isInitialized) return
        sp = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
        sp.getString("json", null)?.let { runCatching { _s.value = decode(JSONObject(it)) } }
    }

    fun update(change: (Settings) -> Settings) {
        val n = change(_s.value)
        _s.value = n
        sp.edit().putString("json", encode(n).toString()).apply()
    }

    private fun encode(s: Settings) = JSONObject().apply {
        put("ttsEngine", s.ttsEngine); put("ttsVoice", s.ttsVoice)
        put("fav", JSONArray(s.favoriteVoices.toList()))
        put("speed", s.speed.toDouble()); put("pitch", s.pitch.toDouble())
        put("sentencePause", s.sentencePauseMs)
        put("skipFootnotes", s.skipFootnotes); put("skipUrls", s.skipUrls)
        put("rules", JSONArray().apply { s.rules.forEach { put(JSONObject().put("f", it.find).put("r", it.replace).put("w", it.wholeWord)) } })
        put("skipBack", s.skipBackSec); put("skipFwd", s.skipForwardSec)
        put("skipSilence", s.skipSilence); put("boost", s.volumeBoost); put("smartRewind", s.smartRewind)
        put("sleepMin", s.sleepDefaultMin); put("sleepFade", s.sleepFadeSec); put("shake", s.shakeToExtend)
        put("bedtime", s.bedtimeAuto); put("bedStart", s.bedtimeStartHour); put("bedEnd", s.bedtimeEndHour)
        put("rewindSleep", s.rewindAfterSleepSec)
        put("theme", s.theme); put("fontSize", s.fontSize); put("font", s.fontFamily)
        put("lineHeight", s.lineHeight.toDouble()); put("margin", s.margin); put("justify", s.justify)
        put("screenOn", s.keepScreenOn); put("follow", s.followTts); put("volKeys", s.volumeKeysTurnPages); put("pages", s.pageMode)
        put("tz", s.tapZones); put("tzSwap", s.tapSwap); put("midTap", s.middleTap); put("swipe", s.swipeTurn); put("anim", s.pageAnim)
        put("volRev", s.volumeKeysReverse); put("dbl", s.doubleTap); put("full", s.fullScreen); put("autoHide", s.autoHideMenus)
        put("orient", s.orientation); put("bright", s.readerBrightness.toDouble()); put("fPage", s.footPage); put("fPct", s.footPercent)
        put("fCh", s.footChapter); put("fClock", s.footClock); put("fBat", s.footBattery); put("bold", s.boldText)
        put("letter", s.letterSpacing.toDouble()); put("paraSp", s.paraSpacing.toDouble()); put("indent", s.indent); put("hyph", s.hyphenate)
        put("marginV", s.marginV); put("cText", s.customText); put("cBg", s.customBg); put("cHl", s.customHighlight)
        put("sort", s.librarySort); put("grid", s.libraryGrid); put("dbxSync", s.dropboxSync)
        put("auto", s.autoImport); put("autoFolders", JSONArray(s.autoFolders)); put("autoDbx", s.autoDropbox)
        put("autoDbxPath", s.autoDropboxPath); put("autoDbxStream", s.autoDropboxStream)
        put("style", s.appStyle); put("keepPlaying", s.keepPlayingAfterClose); put("smooth", s.smoothSpeech)
        put("cc", s.captionsOn); put("ccSize", s.captionSize); put("ccLift", s.captionLift)
        put("koOn", s.koOn); put("koServer", s.koServer); put("koUser", s.koUser); put("koKey", s.koKey); put("devId", s.deviceId)
    }

    private fun decode(o: JSONObject): Settings {
        val d = Settings()
        val fav = o.optJSONArray("fav") ?: JSONArray()
        val rules = o.optJSONArray("rules") ?: JSONArray()
        return Settings(
            ttsEngine = o.optString("ttsEngine", d.ttsEngine),
            ttsVoice = o.optString("ttsVoice", d.ttsVoice),
            favoriteVoices = List(fav.length()) { fav.getString(it) }.toSet(),
            speed = o.optDouble("speed", d.speed.toDouble()).toFloat(),
            pitch = o.optDouble("pitch", d.pitch.toDouble()).toFloat(),
            sentencePauseMs = o.optInt("sentencePause", d.sentencePauseMs),
            skipFootnotes = o.optBoolean("skipFootnotes", d.skipFootnotes),
            skipUrls = o.optBoolean("skipUrls", d.skipUrls),
            rules = List(rules.length()) { val r = rules.getJSONObject(it); PronunciationRule(r.optString("f"), r.optString("r"), r.optBoolean("w", true)) },
            skipBackSec = o.optInt("skipBack", d.skipBackSec),
            skipForwardSec = o.optInt("skipFwd", d.skipForwardSec),
            skipSilence = o.optBoolean("skipSilence", d.skipSilence),
            volumeBoost = o.optInt("boost", d.volumeBoost),
            smartRewind = o.optBoolean("smartRewind", d.smartRewind),
            sleepDefaultMin = o.optInt("sleepMin", d.sleepDefaultMin),
            sleepFadeSec = o.optInt("sleepFade", d.sleepFadeSec),
            shakeToExtend = o.optBoolean("shake", d.shakeToExtend),
            bedtimeAuto = o.optBoolean("bedtime", d.bedtimeAuto),
            bedtimeStartHour = o.optInt("bedStart", d.bedtimeStartHour),
            bedtimeEndHour = o.optInt("bedEnd", d.bedtimeEndHour),
            rewindAfterSleepSec = o.optInt("rewindSleep", d.rewindAfterSleepSec),
            theme = o.optString("theme", d.theme),
            fontSize = o.optInt("fontSize", d.fontSize),
            fontFamily = o.optString("font", d.fontFamily),
            lineHeight = o.optDouble("lineHeight", d.lineHeight.toDouble()).toFloat(),
            margin = o.optInt("margin", d.margin),
            justify = o.optBoolean("justify", d.justify),
            keepScreenOn = o.optBoolean("screenOn", d.keepScreenOn),
            followTts = o.optBoolean("follow", d.followTts),
            volumeKeysTurnPages = o.optBoolean("volKeys", d.volumeKeysTurnPages),
            pageMode = o.optBoolean("pages", d.pageMode),
            tapZones = o.optString("tz", d.tapZones),
            tapSwap = o.optBoolean("tzSwap", d.tapSwap),
            middleTap = o.optString("midTap", d.middleTap),
            swipeTurn = o.optBoolean("swipe", d.swipeTurn),
            pageAnim = o.optString("anim", d.pageAnim),
            volumeKeysReverse = o.optBoolean("volRev", d.volumeKeysReverse),
            doubleTap = o.optString("dbl", d.doubleTap),
            fullScreen = o.optBoolean("full", d.fullScreen),
            autoHideMenus = o.optBoolean("autoHide", d.autoHideMenus),
            orientation = o.optString("orient", d.orientation),
            readerBrightness = o.optDouble("bright", d.readerBrightness.toDouble()).toFloat(),
            footPage = o.optBoolean("fPage", d.footPage),
            footPercent = o.optBoolean("fPct", d.footPercent),
            footChapter = o.optBoolean("fCh", d.footChapter),
            footClock = o.optBoolean("fClock", d.footClock),
            footBattery = o.optBoolean("fBat", d.footBattery),
            boldText = o.optBoolean("bold", d.boldText),
            letterSpacing = o.optDouble("letter", d.letterSpacing.toDouble()).toFloat(),
            paraSpacing = o.optDouble("paraSp", d.paraSpacing.toDouble()).toFloat(),
            indent = o.optBoolean("indent", d.indent),
            hyphenate = o.optBoolean("hyph", d.hyphenate),
            marginV = o.optInt("marginV", d.marginV),
            customText = o.optLong("cText", d.customText),
            customBg = o.optLong("cBg", d.customBg),
            customHighlight = o.optLong("cHl", d.customHighlight),
            librarySort = o.optString("sort", d.librarySort),
            libraryGrid = o.optBoolean("grid", d.libraryGrid),
            dropboxSync = o.optBoolean("dbxSync", d.dropboxSync),
            autoImport = o.optBoolean("auto", d.autoImport),
            autoFolders = (o.optJSONArray("autoFolders") ?: JSONArray()).let { a -> List(a.length()) { a.getString(it) } },
            autoDropbox = o.optBoolean("autoDbx", d.autoDropbox),
            autoDropboxPath = o.optString("autoDbxPath", d.autoDropboxPath),
            autoDropboxStream = o.optBoolean("autoDbxStream", d.autoDropboxStream),
            appStyle = o.optString("style", d.appStyle),
            keepPlayingAfterClose = o.optBoolean("keepPlaying", d.keepPlayingAfterClose),
            smoothSpeech = o.optBoolean("smooth", d.smoothSpeech),
            captionsOn = o.optBoolean("cc", d.captionsOn),
            captionSize = o.optInt("ccSize", d.captionSize),
            captionLift = o.optInt("ccLift", d.captionLift),
            koOn = o.optBoolean("koOn", d.koOn),
            koServer = o.optString("koServer", d.koServer),
            koUser = o.optString("koUser", d.koUser),
            koKey = o.optString("koKey", d.koKey),
            deviceId = o.optString("devId", d.deviceId),
        )
    }
}
