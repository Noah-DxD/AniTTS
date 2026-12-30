package dev.animetts.ui

import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.OpenableColumns
import android.speech.tts.TextToSpeech
import android.text.Editable
import android.text.TextWatcher
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.*
import dev.animetts.R
import dev.animetts.engine.BackendId
import dev.animetts.storage.VoiceProfile
import dev.animetts.tts.BackendBenchmark
import dev.animetts.tts.ComparisonStore
import dev.animetts.tts.NavigationCatalog
import dev.animetts.tts.NavigationClipStore
import dev.animetts.tts.NavigationDialogue
import dev.animetts.tts.NavigationLibrary
import dev.animetts.tts.NavigationPreparationItem
import dev.animetts.tts.NavigationSegment
import dev.animetts.tts.NavigationText
import dev.animetts.tts.OfflineFallback
import dev.animetts.tts.Runtime
import dev.animetts.tts.PlaybackPolicy
import dev.animetts.tts.RequestHistory
import dev.animetts.tts.RequestRecord
import org.json.JSONArray
import dev.animetts.tts.languages
import dev.animetts.tts.voiceId
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val rt by lazy { Runtime.get(this) }
    private lateinit var preview: Preview
    private val io = Executors.newSingleThreadExecutor()
    internal val handler = Handler(Looper.getMainLooper())
    internal lateinit var page: LinearLayout
    internal var screen = "Home"
    private var shownScreen = ""
    private var scroll: ScrollView? = null
    private val navigation by lazy { NavigationScreens(this, rt) }
    private val maker by lazy { MakerScreen(this, rt) }
    private var testText = "300メートル先、左折してください。"
    private var benchmarkText = BackendBenchmark.DEFAULT_SENTENCE
    private var benchmarkStatus: TextView? = null
    private var engineChoice: Button? = null
    private var displayedRun: BackendBenchmark.State? = null
    private var testSpeed = 100
    private var testLanguage = 0
    private var navigationPhrases = "次の交差点を左折してください。\n次の信号を右折してください。\n目的地に到着しました。"
    private var navigationSpeed = 100
    private var navigationNames = ""
    private var navigationNameImportCount = 0
    private var navigationLanguage = 0
    private var navigationPreview = "300メートル先、試験甲通りを右折してください。"
    private var navigationCoverage = NavigationCatalog.DistanceCoverage.ESSENTIAL
    private var navigationCategories = NavigationCatalog.Category.entries.toMutableSet()
    private var navigationProgress: TextView? = null
    private var exportRequestText = false
    private var exportHereOnly = true
    private var historyFilter = 0
    private var hereOnly: Boolean? = null
    private var historyLimit = 12
    private val pendingInstructions = mutableSetOf<String>()
    private var modelPage: BackendId? = null
    private var pendingImport: BackendId? = null
    private var samplePlayer: MediaPlayer? = null
    private var sampleFocus: AudioFocusRequest? = null
    private var temporaryPlayback: File? = null
    private var temperature = 80
    private var topP = 80
    private var status = ""
    private var statusView: TextView? = null
    private var transferView: TextView? = null
    private var editing = false
    private var draftId: String? = null
    private var draftName = ""
    private var draftTranscript = ""
    private var draftAudio: Uri? = null
    private var draftImage: Uri? = null
    private var draftTemperature = 80
    private var draftTopP = 80
    private var exportId: String? = null
    private var comparisonId: String? = null
    private var sampleToExport: String? = null
    internal var busy = false
        private set
    private var busyText = ""
    internal val accent = Color.rgb(158, 218, 205)
    internal val ink = Color.rgb(233, 243, 240)
    internal val quiet = Color.rgb(176, 193, 189)
    internal val bg = Color.rgb(17, 24, 25)
    private val card = Color.rgb(30, 43, 43)
    internal val warning = Color.rgb(246, 200, 130)
    internal val playing get() = samplePlayer != null
    private val screens = listOf("Home", "Packs", "Voices", "Studio", "Settings")
    private var packTarget: String? = null
    private val updateNavigation = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed || screen != "Navigation") return
            val current = NavigationPreparationService.state
            if (current.running) {
                navigationProgress?.text = navigationProgressText()
                handler.postDelayed(this, 750)
            } else render()
        }
    }
    private val updateTransfer = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed || screen != "Models") return
            transferView?.text = ModelTransfer.message
            if (ModelTransfer.busy) handler.postDelayed(this, 500) else render()
        }
    }
    private val updateBenchmark = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            val state = rt.benchmarkState
            if (screen == "Settings") {
                engineChoice?.isEnabled = !busy && !state.running
                if (state.running) handler.postDelayed(this, 500)
                return
            }
            if (screen != "Benchmark") return
            val shown = displayedRun
            if (!state.running || shown == null || state.voiceName != shown.voiceName || state.sentence != shown.sentence ||
                state.results != shown.results || state.failures != shown.failures) {
                render()
            } else {
                benchmarkStatus?.text = state.message
                handler.postDelayed(this, 500)
            }
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        screen = when {
            intent.getBooleanExtra("navigation", false) -> if (rt.makerNeeds() == null) MakerScreen.NAME else "Packs"
            intent.action == TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA || intent.getBooleanExtra("models", false) -> "Models"
            intent.getStringExtra("voice") != null -> "Voice"
            rt.freshInstall -> "Welcome"
            else -> "Home"
        }
        navigation.target = intent.getStringExtra("voice")
        if (state != null) {
            navigation.target = state.getString("voice")
            navigation.tier = dev.animetts.voices.Tier.of(state.getString("tier"))
            screen = state.getString("screen") ?: screen
            packTarget = state.getString("packTarget")
            testText = state.getString("text") ?: testText
            benchmarkText = state.getString("benchmarkText") ?: benchmarkText
            testSpeed = state.getInt("speed", 100)
            testLanguage = state.getInt("language")
            navigationPhrases = state.getString("navigationPhrases") ?: navigationPhrases
            navigationNames = state.getString("navigationNames", "")
            navigationPreview = state.getString("navigationPreview") ?: navigationPreview
            navigationNameImportCount = state.getInt("navigationNameImportCount")
            navigationLanguage = state.getInt("navigationLanguage").coerceIn(languages.indices)
            navigationSpeed = state.getInt("navigationSpeed", 100)
            navigationCoverage = NavigationCatalog.DistanceCoverage.entries.firstOrNull {
                it.name == state.getString("navigationCoverage")
            } ?: navigationCoverage
            state.getStringArrayList("navigationCategories")?.let { saved ->
                navigationCategories = NavigationCatalog.Category.entries.filter { it.name in saved }.toMutableSet()
            }
            modelPage = BackendId.values().firstOrNull { it.name == state.getString("modelPage") }
            pendingImport = BackendId.values().firstOrNull { it.name == state.getString("pendingImport") }
            temperature = state.getInt("temperature", 80); topP = state.getInt("topP", 80)
            editing = state.getBoolean("editing"); draftId = state.getString("id")
            draftName = state.getString("name") ?: ""; draftTranscript = state.getString("transcript") ?: ""
            draftAudio = state.getString("audio")?.let(Uri::parse); draftImage = state.getString("image")?.let(Uri::parse)
            draftTemperature = state.getInt("draftTemperature", 80); draftTopP = state.getInt("draftTopP", 80)
            exportId = state.getString("exportId")
            comparisonId = state.getString("comparisonId")
            sampleToExport = state.getString("sampleToExport")
        }
        preview = Preview(applicationContext) { message ->
            runOnUiThread { if (!isDestroyed) { status = message; statusView?.text = message + "\n" + rt.lastStats } }
        }
        render()
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val voice = intent.getStringExtra("voice") ?: return
        navigation.target = voice
        navigate("Voice")
    }
    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("voice", navigation.target); out.putString("tier", navigation.tier?.id)
        out.putString("packTarget", packTarget)
        out.putString("screen", screen); out.putString("text", testText); out.putInt("speed", testSpeed)
        out.putString("benchmarkText", benchmarkText)
        out.putString("comparisonId", comparisonId); out.putString("sampleToExport", sampleToExport)
        out.putInt("language", testLanguage); out.putInt("temperature", temperature); out.putInt("topP", topP)
        out.putString("navigationPhrases", navigationPhrases); out.putInt("navigationSpeed", navigationSpeed)
        out.putString("navigationNames", navigationNames); out.putString("navigationPreview", navigationPreview)
        out.putInt("navigationNameImportCount", navigationNameImportCount)
        out.putInt("navigationLanguage", navigationLanguage)
        out.putString("navigationCoverage", navigationCoverage.name)
        out.putStringArrayList("navigationCategories", ArrayList(navigationCategories.map { it.name }))
        out.putString("modelPage", modelPage?.name); out.putString("pendingImport", pendingImport?.name)
        out.putBoolean("editing", editing); out.putString("id", draftId); out.putString("name", draftName)
        out.putString("transcript", draftTranscript); out.putString("audio", draftAudio?.toString())
        out.putString("image", draftImage?.toString()); out.putInt("draftTemperature", draftTemperature)
        out.putInt("draftTopP", draftTopP); out.putString("exportId", exportId)
    }
    override fun onResume() {
        super.onResume()
        if (!::page.isInitialized) return
        if (screen in listOf("Home", "Packs", "Studio", "Models", "Benchmark", "Settings", "Navigation", "Learning", "Voice", MakerScreen.NAME)) render()
        if (screen == MakerScreen.NAME) maker.load()
        if (navigationScreen()) navigation.load()
    }
    override fun onPause() {
        handler.removeCallbacks(updateTransfer); handler.removeCallbacks(updateBenchmark); handler.removeCallbacks(updateNavigation)
        navigation.pause(); maker.pause(); stopSample(); super.onPause()
    }
    override fun onDestroy() {
        handler.removeCallbacks(updateTransfer); handler.removeCallbacks(updateBenchmark); handler.removeCallbacks(updateNavigation)
        navigation.pause(); navigation.close(); maker.pause(); maker.close(); stopSample(); preview.close(); io.shutdown(); super.onDestroy()
    }
    @Deprecated("Activity back navigation")
    override fun onBackPressed() {
        when (screen) {
            "Comparison" -> navigate("Saved comparisons")
            "Saved comparisons" -> navigate("Benchmark")
            "Benchmark" -> navigate("Test")
            "Learning" -> navigate("Navigation")
            "Navigation", "Models", MakerScreen.NAME -> navigate("Studio")
            "Voice" -> navigate("Library")
            "Advanced" -> navigate("Settings")
            "Library" -> navigate("Home")
            "Packs" -> navigate(if (rt.prefs.navigationOnly) "Advanced" else "Home")
            "Voices" -> if (rt.prefs.navigationOnly) navigate("Packs") else super.onBackPressed()
            "Settings" -> if (rt.prefs.navigationOnly) navigate("Home") else super.onBackPressed()
            "Studio" -> navigate("Home")
            else -> super.onBackPressed()
        }
    }

    internal fun dp(n: Int) = (n * resources.displayMetrics.density + 0.5f).toInt()
    internal fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    internal fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    internal fun shape(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(12).toFloat() }
    internal fun label(parent: LinearLayout, value: String, size: Int = 15, color: Int = quiet, bold: Boolean = false) =
        TextView(this).also {
            it.text = value; it.setTextColor(color); it.textSize = size.toFloat()
            if (bold) { it.setTypeface(Typeface.DEFAULT, Typeface.BOLD); it.isAccessibilityHeading = size >= 17 }
            it.setPadding(0, dp(4), 0, dp(6)); parent.addView(it)
        }
    internal fun block(): LinearLayout = column().also {
        it.background = shape(card); it.setPadding(dp(16), dp(12), dp(16), dp(12))
        page.addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
    }
    internal fun button(parent: LinearLayout, name: String, enabled: Boolean = true, run: () -> Unit) =
        Button(this).also {
            it.text = name; it.isAllCaps = false; it.isEnabled = enabled
            it.setOnClickListener { guarded(run) }
            parent.addView(it)
        }
    private fun field(parent: LinearLayout, name: String, value: String, lines: Int, changed: (String) -> Unit) {
        label(parent, name)
        val edit = EditText(this).apply {
            setSingleLine(lines == 1); minLines = lines; maxLines = if (lines > 1) 8 else 1
            gravity = Gravity.TOP or Gravity.START; setText(value)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { changed(s.toString()) }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        parent.addView(edit)
    }
    private fun slider(parent: LinearLayout, name: String, value: Int, min: Int, max: Int, unit: String = "",
                       display: (Int) -> String = { it.toString() }, changed: (Int) -> Unit) {
        val caption = label(parent, "$name · ${display(value)}$unit")
        parent.addView(SeekBar(this).apply {
            this.min = min; this.max = max; progress = value
            contentDescription = name
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
                override fun onProgressChanged(bar: SeekBar, v: Int, user: Boolean) {
                    if (user) { caption.text = "$name · ${display(v)}$unit"; changed(v) }
                }
            })
        })
    }
    private fun decimals(v: Int) = String.format(Locale.ROOT, "%.2f", v / 100.0)
    private fun toggle(parent: LinearLayout, text: String, value: Boolean, action: (Boolean) -> Unit) {
        parent.addView(Switch(this).apply {
            this.text = text; isChecked = value; setPadding(0, dp(8), 0, dp(8))
            setOnCheckedChangeListener { _, on -> action(on) }
        })
    }
    internal fun guarded(run: () -> Unit) {
        try { run() } catch (e: Exception) { alert(e.message ?: e.javaClass.simpleName) }
    }
    internal fun alert(message: String) { AlertDialog.Builder(this).setMessage(message).setPositiveButton("OK", null).show() }
    internal fun confirm(message: String, positive: String = "Delete", action: () -> Unit) {
        AlertDialog.Builder(this).setMessage(message).setNegativeButton("Cancel", null)
            .setPositiveButton(positive) { _, _ -> guarded(action) }.show()
    }
    internal fun background(label: String, run: () -> Unit, done: () -> Unit = {}) {
        if (busy) return
        busy = true; busyText = label; render()
        io.execute {
            val failure = runCatching(run).exceptionOrNull()
            runOnUiThread {
                if (!isDestroyed) {
                    busy = false
                    if (failure == null) done()
                    else if (navigationScreen()) alert(dev.animetts.voices.describe(failure))
                    else alert((failure.cause ?: failure).message ?: "Operation failed")
                    render()
                }
            }
        }
    }
    internal fun navigate(name: String) {
        stopSample()
        screen = name
        render()
        if (navigationScreen()) navigation.load()
        if (screen == MakerScreen.NAME) maker.load()
    }
    /** Studio keeps its own Home and Settings. */
    private fun navigationScreen() = screen == "Welcome" ||
        (rt.prefs.navigationOnly && screen in NavigationScreens.names)
    internal fun stopSample() {
        samplePlayer?.release()
        samplePlayer = null
        sampleFocus?.let { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
        sampleFocus = null
        temporaryPlayback?.delete()
        temporaryPlayback = null
    }
    /**
     * A short sound such as a Maps instruction or a screen reader pauses the sample. It continues afterwards.
     * [onStop] runs when another app takes over for good or playback fails, never after a full listen.
     */
    internal fun playSample(file: File, temporary: Boolean = false, onStop: () -> Unit = {}, onComplete: () -> Unit = {}) {
        require(file.isFile) { "This recording is unavailable" }
        preview.stop()
        stopSample()
        if (temporary) temporaryPlayback = file
        val player = MediaPlayer()
        samplePlayer = player
        var prepared = false
        var paused = false
        try {
            val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener { change ->
                    if (samplePlayer === player) when (change) {
                        AudioManager.AUDIOFOCUS_LOSS -> { stopSample(); onStop() }
                        AudioManager.AUDIOFOCUS_GAIN -> { paused = false; if (prepared) player.start() }
                        else -> if (change < 0) { paused = true; if (prepared) player.pause() }
                    }
                }.build()
            check(getSystemService(AudioManager::class.java).requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                "Audio playback is in use"
            }
            sampleFocus = focus
            player.setAudioAttributes(attributes)
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener {
                if (samplePlayer === it) {
                    stopSample()
                    onComplete()
                }
            }
            player.setOnErrorListener { source, _, _ ->
                if (samplePlayer === source) { stopSample(); onStop() }
                if (!isDestroyed) alert("Android could not play this recording")
                true
            }
            player.setOnPreparedListener { if (samplePlayer === it) { prepared = true; if (!paused) it.start() } }
            player.prepareAsync()
        } catch (e: Exception) { stopSample(); throw e }
    }
    internal fun render() {
        val simple = rt.prefs.navigationOnly
        if (simple && screen !in NavigationScreens.names && screen !in listOf("Voices", "Packs")) screen = "Studio"
        if (!simple && screen in listOf("Library", "Voice", "Advanced")) screen = "Home"
        val position = if (screen == shownScreen) scroll?.scrollY ?: 0 else 0
        shownScreen = screen
        handler.removeCallbacks(updateTransfer)
        handler.removeCallbacks(updateBenchmark)
        handler.removeCallbacks(updateNavigation)
        statusView = null; transferView = null; benchmarkStatus = null; engineChoice = null; navigationProgress = null
        val root = column().apply { setBackgroundColor(bg) }
        root.setOnApplyWindowInsetsListener { view, insets ->
            @Suppress("DEPRECATION")
            view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
        setContentView(root)
        // Takes the focus so a text field does not open the keyboard by itself. The page must not do this:
        // TalkBack then treats the page as one item and skips all of its text.
        root.addView(View(this).apply { isFocusableInTouchMode = true; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            LinearLayout.LayoutParams(1, 1))
        val scroll = ScrollView(this)
        this.scroll = scroll
        if (position > 0) scroll.post { scroll.scrollTo(0, position) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        page = column().apply { setPadding(dp(20), dp(14), dp(20), dp(20)) }
        scroll.addView(page)
        label(page, when {
            screen == "Home" -> getString(R.string.app_name)
            screen == "Welcome" -> "Welcome to " + getString(R.string.app_name)
            screen == "Library" -> "Voices"
            screen == "Voice" -> "Voice details"
            screen == "Voices" && editing -> "Voice profile"
            screen == MakerScreen.NAME -> "Make a navigation voice"
            simple && screen == "Voices" -> "Studio voices"
            simple && screen == "Packs" -> "Studio voice packs"
            else -> screen
        }, 30, ink, true).isAccessibilityHeading = true
        if (busy) label(page, busyText, color = accent)
        if (navigationScreen()) navigation.render(screen) else when (screen) {
            "Home" -> home(); "Voices" -> voices(); "Test" -> test(); "Models" -> models()
            "Packs" -> packs(); "Studio" -> studio()
            "Benchmark" -> benchmark(); "Saved comparisons" -> comparisonHistory()
            "Navigation" -> navigationPage()
            MakerScreen.NAME -> maker.render()
            "Learning" -> learningPage()
            "Comparison" -> comparison(); else -> settings()
        }
        if (screen == "Welcome") {
            root.requestApplyInsets()
            return
        }
        val nav = row()
        nav.setBackgroundColor(card); root.addView(nav)
        for ((name, title) in if (simple) NavigationScreens.tabs else screens.map { it to it }) {
            val item = TextView(this).apply {
                val selected = if (simple) name == NavigationScreens.tab(screen) else name == screen || (name == "Studio" && screen !in screens)
                isSelected = selected
                text = title; gravity = Gravity.CENTER; textSize = 13f; setTextColor(if (selected) accent else quiet)
                // Five tabs at the largest text size: shrink a long name a little instead of cutting it off.
                maxLines = 1; setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, TypedValue.COMPLEX_UNIT_SP)
                if (selected) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                isFocusable = true; setOnClickListener { navigate(name) }
            }
            nav.addView(item, LinearLayout.LayoutParams(0, dp(52), 1f))
        }
        root.requestApplyInsets()
    }
    internal fun picture(parent: LinearLayout, file: File?) {
        if (file == null) return
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, opts)
        var sample = 1
        while (maxOf(opts.outWidth, opts.outHeight) / sample > 512) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return
        val image = ImageView(this).apply { setImageBitmap(bitmap); scaleType = ImageView.ScaleType.CENTER_CROP; contentDescription = "Voice profile picture" }
        parent.addView(image, LinearLayout.LayoutParams(dp(88), dp(88)))
    }
    internal fun betaGuide() {
        val content = TextView(this).apply {
            setPadding(dp(20), dp(12), dp(20), dp(12))
            textSize = 16f
            text = getString(R.string.beta_guide)
        }
        AlertDialog.Builder(this).setTitle("AniTTS 0.10.0 · Public beta")
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton("Done", null)
            .setNeutralButton("Online guide") { _, _ ->
                guarded { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(
                    "https://github.com/Noah-DxD/AniTTS/blob/main/docs/PUBLIC-BETA.md"))) }
            }.show()
    }

    private fun voicePermission(action: () -> Unit) {
        confirm(getString(R.string.voice_consent), "I have permission", action)
    }

    private fun home() {
        val profile = rt.profiles.active()
        val mode = block()
        label(mode, "Studio", 22, ink, true)
        label(mode, "Generate recordings and use Android TTS. Switch to Navigation to unload the model.")
        button(mode, "Switch to Navigation", !busy) { changeMode(true) }
        button(mode, "Beta guide and safety") { betaGuide() }
        val voice = block()
        label(voice, "Active voice", color = accent)
        picture(voice, profile?.image)
        label(voice, profile?.name ?: "Choose a reference voice", 22, ink, true)
        button(voice, "Manage voice profiles") { navigate("Voices") }
        val ready = rt.models.ready
        val info = block()
        label(info, if (ready && profile != null) "Ready offline" else "Setup required", 20, ink, true)
        label(info, rt.backend.label + " · " + if (ready) "installed and verified" else "model required")
        label(info, rt.provider)
        button(info, "Android TTS settings") {
            try { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
            catch (_: android.content.ActivityNotFoundException) { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) }
        }
        button(info, "Open Studio") { navigate("Studio") }
    }

    internal fun changeMode(navigation: Boolean) {
        stopSample()
        preview.stop()
        if (navigation) NavigationPreparationService.pause(this)
        background("Switching mode…", { rt.setNavigationOnly(navigation) }, {
            status = ""
            screen = if (navigation) "Home" else "Studio"
            if (navigation) this.navigation.load()
        })
    }

    private fun studio() {
        val box = block()
        if (rt.prefs.navigationOnly) {
            label(box, "Generation paused", 20, ink, true)
            label(box, "Switch to Studio for general speech, benchmarks and preparing new recordings. A paused preparation can be resumed from Studio.")
            button(box, "Switch to Studio", !busy) { changeMode(false) }
            return
        }
        label(box, rt.backend.label, 20, ink, true)
        label(box, getString(R.string.speech_notice))
        button(box, "Models and downloads") { navigate("Models") }
        button(box, "Test speech") { navigate("Test") }
        button(box, "Make a navigation voice") { navigate(MakerScreen.NAME) }
        button(box, "Prepare navigation audio") { navigate("Navigation") }
        button(box, "Benchmarks") { navigate("Benchmark") }
    }

    private fun sizeLabel(bytes: Long) = String.format(Locale.ROOT, "%.2f MiB", bytes / 1048576.0)

    internal fun choosePackLimit() {
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(rt.prefs.packLimitMiB.toString())
            selectAll()
        }
        val body = column().apply { setPadding(dp(20), 0, dp(20), 0) }
        label(body, "Installed · ${sizeLabel(rt.bankBytes(null))}. Enter 1–32768 MiB or choose a preset.")
        body.addView(input)
        val presets = row()
        body.addView(presets)
        for (limit in listOf(64, 512, 2048)) {
            button(presets, "$limit") { input.setText(limit.toString()) }
                .layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        AlertDialog.Builder(this).setTitle("Voice pack limit (MiB)").setView(body)
            .setNegativeButton("Cancel", null).setPositiveButton("Save") { _, _ ->
                val value = input.text.toString().toIntOrNull()
                if (value == null || value !in 1..32768) alert("Choose between 1 and 32768 MiB.")
                else background("Saving limit…", { rt.setPackLimit(value) }, { if (navigationScreen()) navigation.load() })
            }.show()
    }

    private fun packs() {
        val active = rt.profiles.active()
        val box = block()
        label(box, "Navigation · Japanese", 20, ink, true)
        if (!rt.prefs.navigationOnly) {
            label(box, "Studio is on. Switch to play an offline library without loading a model. This pauses Android TTS and generation.")
            button(box, "Switch to Navigation", !busy) { changeMode(true) }
        } else label(box, "Playback only · Maps handles missing instructions.")
        val used = rt.bankBytes(null)
        val limit = rt.prefs.packLimitMiB
        label(box, "${sizeLabel(used)} of $limit MiB across all voices", color = accent)
        box.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = (used * 1000 / (limit * 1048576L)).coerceAtMost(1000).toInt()
            contentDescription = "Voice pack storage"
        })
        label(box, "Models and caches are separate. A replacement needs room for a temporary copy. Existing packs are never automatically deleted.")
        button(box, "Change storage limit", !busy) { choosePackLimit() }
        statusView = label(box, status, color = accent)

        val voice = block()
        label(voice, active?.name ?: "Set up a voice", 20, ink, true)
        button(voice, "Choose or import a voice profile", !busy) { navigate("Voices") }
        if (active != null) {
            val bytes = rt.bankBytes(active.id)
            label(voice, "Import a trusted .anv file made for this profile. Both PCM and Opus packs are supported.")
            fun choose() {
                packTarget = active.id
                open(IMPORT_BANK, "*/*")
            }
            button(voice, if (bytes == 0L) "Import voice pack" else "Replace voice pack", !busy) {
                if (bytes == 0L) choose() else AlertDialog.Builder(this).setTitle("Replace this voice pack?")
                    .setMessage("After verification the new pack will replace the previous recordings for ${active.name}.")
                    .setPositiveButton("Choose file") { _, _ -> guarded { choose() } }.setNegativeButton("Cancel", null).show()
            }
            if (rt.prefs.navigationOnly) button(voice, "Export settings for PC recordings", !busy) { exportVoiceSettings() }
            if (bytes > 0) button(voice, "Check pack and play a sample", !busy) {
                var sample: File? = null
                background("Checking voice pack…", {
                    val info = rt.bankDetails(active.id)
                    sample = rt.bankPreview(active.id, info.sample)
                    status = "${if (info.compressed) "Opus" else "PCM"} · ${info.instructions} instructions · ${info.recordings} recordings\n${info.sample}"
                }, { if (screen == "Packs") guarded { playSample(requireNotNull(sample), true) } else sample?.delete() })
            }
        }
        val current = if (rt.prefs.navigationOnly) rt.voices.activeId() else active?.id
        for (profile in rt.profiles.list()) {
            val bytes = rt.bankBytes(profile.id)
            if (bytes == 0L) continue
            val pack = block()
            label(pack, profile.name + if (profile.id == current) " · Active" else "", 18, ink, true)
            label(pack, sizeLabel(bytes))
            if (profile.id != current) button(pack, "Activate voice", !busy) {
                stopSample(); rt.profiles.select(profile.id)
                if (rt.prefs.navigationOnly) rt.voices.select(profile.id)
                status = ""; render()
            }
            button(pack, "Remove pack", !busy) {
                confirm("Remove the pack for ${profile.name}? The voice profile, model and other recordings will remain.") {
                    stopSample()
                    background("Removing pack…", { rt.removeBank(profile.id) }, { status = "Pack removed." })
                }
            }
        }
    }

    private fun chooseRecordings(uri: Uri, id: String) = chooseRecordings("Packs", null, {
        requireNotNull(contentResolver.openInputStream(uri)).use { rt.importOptions(id, it) } to rt.packAllowance(id)
    }) { choice, _ ->
        val count = requireNotNull(contentResolver.openInputStream(uri)).use {
            rt.importPreparedNavigation(it, 100, Locale.JAPAN, id, choice)
        }
        status = "Installed $count recordings for ${choice.instructions} instructions · ${sizeLabel(rt.bankBytes(id))}."
    }

    /** Pick a size for a local file. [name] asks for a voice name as well. */
    internal fun chooseRecordings(from: String, name: String?, read: () -> Pair<List<NavigationLibrary.Option>, Long>,
                                  install: (NavigationLibrary.Option, String) -> Unit) {
        var choices = emptyList<NavigationLibrary.Option>()
        var room = 0L
        background("Reading pack index…", { read().let { choices = it.first; room = it.second } }, {
            if (isFinishing || screen != from) return@background
            val items = choices.map { choice ->
                val title = when (choice.edition) {
                    NavigationLibrary.Edition.SINGLE -> "One per instruction"
                    NavigationLibrary.Edition.DOUBLE -> "Up to two per instruction"
                    NavigationLibrary.Edition.TRIPLE -> "Up to three per instruction"
                    NavigationLibrary.Edition.FULL -> "All recordings"
                }
                "$title\n${choice.recordings} recordings · ${Formatter.formatShortFileSize(this, choice.bytes)}" +
                    if (choice.bytes > room) " · Over limit" else ""
            }
            val selected = choices.indexOfLast { it.bytes <= room }
            if (selected < 0) {
                alert("This pack needs at least ${Formatter.formatShortFileSize(this, choices.minOf { it.bytes })}. " +
                    "You have ${Formatter.formatShortFileSize(this, room.coerceAtLeast(0))} available. Increase the storage limit or free space.")
                return@background
            }
            val group = RadioGroup(this)
            items.forEachIndexed { i, text ->
                group.addView(RadioButton(this).apply {
                    this.id = View.generateViewId()
                    this.text = text
                    isEnabled = choices[i].bytes <= room
                    setPadding(dp(8), dp(12), dp(8), dp(12))
                })
            }
            group.check(group.getChildAt(selected).id)
            var chosenName = name.orEmpty()
            val body = column().apply { setPadding(dp(16), dp(8), dp(16), 0) }
            if (name != null) field(body, "Voice name", name, 1) { chosenName = it }
            body.addView(group)
            AlertDialog.Builder(this).setTitle("Keep all ${choices.first().instructions} instructions")
                .setView(ScrollView(this).apply { addView(body) })
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Install") { _, _ ->
                    val checked = group.findViewById<RadioButton>(group.checkedRadioButtonId)
                    val choice = choices.getOrNull(group.indexOfChild(checked)) ?: return@setPositiveButton
                    background("Verifying recordings…", { install(choice, chosenName) })
                }.show()
        })
    }
    internal fun chooseVoiceFile() = confirm(
        "Use only trusted .anv files that you have permission to play. Installing another library for the same voice replaces the previous recordings. Keep the original file for recovery.",
        "Choose a file"
    ) { open(IMPORT_VOICE, "*/*") }

    private fun exportVoiceSettings() {
        AlertDialog.Builder(this).setTitle("Export private voice settings?")
            .setMessage("This file includes the profile ID, reference transcript, audio fingerprint and voice settings. Save it privately for the PC generator.")
            .setPositiveButton("Save") { _, _ -> create(EXPORT_LIBRARY_ID, "application/json", "voice-settings.json") }
            .setNegativeButton("Cancel", null).show()
    }
    private fun beginEdit(profile: VoiceProfile?) {
        editing = true; draftId = profile?.id; draftName = profile?.name ?: ""; draftTranscript = profile?.transcript ?: ""
        draftTemperature = ((profile?.settings?.optDouble("temperature", 0.8) ?: 0.8) * 100).toInt()
        draftTopP = ((profile?.settings?.optDouble("topP", 0.8) ?: 0.8) * 100).toInt()
        draftAudio = null; draftImage = null; render()
    }
    private fun voices() {
        if (editing) {
            val form = block()
            field(form, "Voice name", draftName, 1) { draftName = it }
            button(form, draftAudio?.let { "Audio · " + documentName(it) } ?: if (draftId == null) "Choose reference audio" else "Replace reference audio") { voicePermission { open(AUDIO, "audio/*") } }
            field(form, "Exact reference transcript", draftTranscript, 3) { draftTranscript = it }
            button(form, "Load transcript from TXT") { open(TRANSCRIPT, "text/*") }
            button(form, draftImage?.let { "Picture · " + documentName(it) } ?: "Choose profile picture") { open(IMAGE, "image/*") }
            if (rt.backend == BackendId.FISH) {
                slider(form, "Fish temperature", draftTemperature, 10, 150, display = ::decimals) { draftTemperature = it }
                slider(form, "Fish top p", draftTopP, 10, 100, display = ::decimals) { draftTopP = it }
            }
            button(form, "Save voice", !busy) {
                require(draftName.isNotBlank() && draftTranscript.isNotBlank()) { "Enter a name and the exact transcript" }
                require(draftId != null || draftAudio != null) { "Choose a reference recording" }
                val name = draftName; val transcript = draftTranscript; val audio = draftAudio; val image = draftImage; val id = draftId
                val options = JSONObject().put("temperature", draftTemperature / 100.0).put("topP", draftTopP / 100.0)
                background("Saving voice…", { rt.profiles.save(name, transcript, audio, image, id, options) }, { editing = false })
            }
            button(form, "Cancel", !busy) { editing = false; render() }
            return
        }
        val actions = block()
        button(actions, "Create voice", !busy) { beginEdit(null) }
        button(actions, "Import voice profile", !busy) { voicePermission { open(IMPORT_PROFILE, "application/zip") } }
        val active = rt.profiles.active()?.id
        for (profile in rt.profiles.list()) {
            val item = block()
            label(item, profile.name, 21, ink, true)
            if (profile.id == active) label(item, "Active voice", color = accent)
            val line = row(); item.addView(line)
            if (!rt.prefs.navigationOnly) button(line, "Preview") { preview.play("次の交差点を右折してください。", voiceId(profile.id, Locale.JAPAN), 1f) }
            button(line, "Activate", profile.id != active) { rt.profiles.select(profile.id); render() }
            val more = row(); item.addView(more)
            button(more, "Edit", !busy) { beginEdit(profile) }
            button(more, "Export", !busy) { exportId = profile.id; create(EXPORT_PROFILE, "application/zip", "voice-profile.zip") }
            button(more, "Delete", !busy) { confirm("Delete ${profile.name} and its local audio cache?") {
                background("Deleting voice…", { rt.deleteProfile(profile.id) })
            } }
        }
        statusView = label(page, status)
    }
    private fun test() {
        val box = block()
        label(box, rt.profiles.active()?.name ?: "Select an active voice", 20, ink, true)
        label(box, getString(R.string.speech_notice))
        label(box, rt.backend.label, color = accent)
        field(box, "Text to speak", testText, 3) { testText = it }
        val supported = languages.filter { rt.supports(it) }
        val locale = languages.getOrNull(testLanguage)?.takeIf { it in supported } ?: supported.first()
        button(box, "Language · " + locale.displayLanguage, supported.size > 1) {
            AlertDialog.Builder(this).setTitle("Language").setItems(supported.map { it.displayLanguage }.toTypedArray()) { _, i ->
                testLanguage = languages.indexOf(supported[i]); render()
            }.show()
        }
        slider(box, "Speech speed", testSpeed, 50, 200, "%") { testSpeed = it }
        val fish = rt.backend == BackendId.FISH
        if (fish) {
            slider(box, "Temperature", temperature, 10, 150, display = ::decimals) { temperature = it }
            slider(box, "Top p", topP, 10, 100, display = ::decimals) { topP = it }
        }
        val line = row(); box.addView(line)
        button(line, "Generate and play") {
            require(testText.isNotBlank() && testText.length <= TextToSpeech.getMaxSpeechInputLength()) { "Enter text within Android’s utterance length limit" }
            preview.play(testText, voiceId(null, locale), testSpeed / 100f,
                if (fish) temperature / 100f else null, if (fish) topP / 100f else null)
        }
        button(line, "Stop") { preview.stop(); status = "Stopped"; render() }
        button(box, "Save last WAV") {
            require(preview.last?.isFile == true) { "Generate and finish playing a preview first" }
            create(EXPORT_WAV, "audio/wav", "anime-voice.wav")
        }
        statusView = label(box, listOf(status, rt.lastStats).filter { it.isNotEmpty() }.joinToString("\n"))
        button(box, "Benchmark installed engines") { navigate("Benchmark") }
    }

    private fun benchmark() {
        val state = rt.benchmarkState
        displayedRun = state
        val profile = rt.profiles.active()
        val installed = BackendId.values().filter { rt.model(it).ready }
        val setup = block()
        label(setup, "Compare installed engines", 20, ink, true)
        button(setup, "Saved comparisons") { navigate("Saved comparisons") }
        label(setup, if (installed.isEmpty()) "Install a model to benchmark it" else installed.joinToString("  ·  ") { it.label })
        if (state.running) {
            label(setup, state.voiceName, color = accent)
            label(setup, state.sentence, color = ink)
            benchmarkStatus = label(setup, state.message)
            button(setup, "Cancel benchmark") { rt.cancelBenchmark(); render() }
            handler.postDelayed(updateBenchmark, 500)
        } else {
            label(setup, profile?.let { "Active reference · ${it.name}" } ?: "Create or select a voice profile", color = accent)
            if (profile != null) button(setup, "Play active reference") { playSample(profile.audio) }
            button(setup, "Choose test sentence") {
                val presets = BackendBenchmark.presets
                AlertDialog.Builder(this).setTitle("Test sentence")
                    .setItems(presets.map { it.first }.toTypedArray()) { _, i ->
                        benchmarkText = presets[i].second
                        render()
                    }.show()
            }
            field(setup, "Japanese text", benchmarkText, 2) { benchmarkText = it }
            label(setup, "Each run keeps the prompt, reference recording, generated WAVs and measurements on this device.")
            button(setup, "Run cold and warm passes", profile != null && installed.isNotEmpty() && !ModelTransfer.busy) {
                require(benchmarkText.isNotBlank() && benchmarkText.length <= TextToSpeech.getMaxSpeechInputLength()) {
                    "Enter a Japanese sentence within Android’s utterance length limit"
                }
                stopSample(); preview.stop()
                rt.startBenchmark(benchmarkText, requireNotNull(profile).id); render()
            }
            benchmarkStatus = label(setup, state.message)
        }
        state.comparisonId?.takeIf { !state.running && rt.comparisons.directory(it).isDirectory }?.let { id ->
            button(setup, "Review and rate this comparison") { openComparison(id) }
        }
        if (!state.running && (profile != null || state.results.isNotEmpty())) button(page, "Stop playback") { stopSample() }
    }

    private fun openComparison(id: String) {
        comparisonId = id
        navigate("Comparison")
    }

    private fun comparisonHistory() {
        val entries = rt.comparisons.list()
        if (entries.isEmpty()) label(page, "Run a benchmark to save your first comparison.")
        for (entry in entries) {
            val box = block()
            label(box, entry.voice, 19, ink, true)
            label(box, DateFormat.getDateTimeInstance().format(Date(entry.created)))
            label(box, entry.prompt)
            val running = rt.benchmarkState.let { it.running && it.comparisonId == entry.id }
            button(box, if (running) "Recording passes…" else "Review comparison") {
                if (running) navigate("Benchmark") else openComparison(entry.id)
            }
        }
    }

    private fun comparison() {
        val id = comparisonId
        val m = id?.let { runCatching { rt.comparisons.read(it) }.getOrNull() }
        if (id == null || m == null) {
            label(page, "This comparison is unavailable.")
            button(page, "Saved comparisons") { navigate("Saved comparisons") }
            return
        }
        val reference = m.getString("reference")
        val header = block()
        label(header, m.getString("voice"), 20, ink, true)
        label(header, m.getString("prompt"), color = ink)
        label(header, m.getString("status"))
        label(header, "Reference · " + m.getString("sourceName"))
        label(header, m.getString("transcript"))
        button(header, "Play original reference") { playSample(rt.comparisons.audio(id, reference)) }
        button(header, "Stop playback") { stopSample() }
        val failures = m.getJSONArray("failures")
        for (n in 0 until failures.length()) {
            val err = failures.getJSONObject(n)
            label(header, err.getString("engine") + " · " + err.getString("message"))
        }
        val passes = m.getJSONArray("passes")
        for (index in 0 until passes.length()) {
            val pass = passes.getJSONObject(index)
            val wav = pass.getString("wav")
            val engine = BackendId.valueOf(pass.getString("engine"))
            val box = block()
            label(box, engine.label + " · " + pass.getString("pass"), 19, ink, true)
            label(box, pass.getString("provider"))
            val playback = row().also { box.addView(it) }
            button(playback, "A · Reference") { playSample(rt.comparisons.audio(id, reference)) }
            button(playback, "B · Generated") { playSample(rt.comparisons.audio(id, wav)) }
            button(box, "Stop playback") { stopSample() }
            label(box, "First PCM ${pass.getLong("firstPcmMs")} ms · Total ${pass.getLong("totalMs")} ms\n" +
                "Preparation ${pass.getLong("preparationMs")} ms · Synthesis ${pass.getLong("synthesisMs")} ms")
            if (pass.getString("pass") == "cold" && pass.has("modelLoadMs")) {
                label(box, "Model load ${pass.getLong("modelLoadMs")} ms · Reference conditioning ${pass.getLong("referenceConditioningMs")} ms")
            }
            if (pass.has("maxPlaybackGapMs")) {
                label(box, "PCM blocks ${pass.getInt("pcmCallbacks")} · Estimated playback gap ${pass.getLong("maxPlaybackGapMs")} ms")
            }
            label(box, String.format(Locale.ROOT, "Audio %.2f s · RTF %.2f · Peak process PSS %.1f MiB",
                pass.getDouble("durationSeconds"), pass.getDouble("realTimeFactor"), pass.getLong("peakPssKiB") / 1024.0))
            val ratings = pass.getJSONObject("humanRatings")
            if (ratings.length() > 0) label(box, ComparisonStore.ratingNames.entries.filter { ratings.has(it.key) }
                .joinToString("\n") { "${it.value} · ${ratings.getInt(it.key)}/5" })
            button(box, "Rate this recording") { rateSample(id, wav, ratings) }
            button(box, "Battery and thermal measurements") { alert(deviceSummary(pass)) }
            button(box, "Export this WAV", !busy) {
                sampleToExport = wav
                create(COMPARISON_WAV, "audio/wav", "${id.take(8)}-$wav")
            }
        }
        val files = block()
        button(files, "Export ZIP with reference, WAVs and ratings", !busy) {
            create(COMPARISON_ZIP, "application/zip", "comparison-$id.zip")
        }
        button(files, "Delete saved comparison", !busy) {
            confirm("Delete this comparison, its saved recordings, ratings and measurements?") {
                stopSample()
                background("Deleting comparison…", { rt.comparisons.delete(id) }) { navigate("Saved comparisons") }
            }
        }
    }

    private fun deviceSummary(pass: JSONObject): String {
        val before = pass.optJSONObject("deviceBefore")
        val after = pass.optJSONObject("deviceAfter")
        val thermal = listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown")
        fun value(o: JSONObject?, key: String): String {
            if (o == null || o.isNull(key)) return "unavailable"
            return when (key) {
                "thermalStatus" -> thermal.getOrNull(o.getInt(key)) ?: o.getString(key)
                "plugged" -> when (o.getInt(key)) { 0 -> "battery"; 1 -> "AC"; 2 -> "USB"; 4 -> "wireless"; else -> "external" }
                else -> o.get(key).toString()
            }
        }
        val fields = mapOf("capacityPercent" to "Battery (%)", "chargeMicroAh" to "Charge (µAh)",
            "energyNanoWh" to "Remaining energy (nWh)", "currentMicroA" to "Current (µA)",
            "plugged" to "Power source", "batteryTempC" to "Battery temperature (°C)",
            "thermalStatus" to "Android thermal status")
        return "Whole-device readings before → after the pass, including preparation.\n\n" +
            fields.entries.joinToString("\n") { (key, name) -> "$name · ${value(before, key)} → ${value(after, key)}" }
    }

    private fun rateSample(id: String, wav: String, current: JSONObject) {
        val panel = column().apply { setPadding(dp(20), 0, dp(20), 0) }
        label(panel, "Listen to both recordings. Score each quality from 1 (poor) to 5 (excellent).")
        val levels = listOf("Unrated", "1", "2", "3", "4", "5")
        val choices = ComparisonStore.ratingNames.mapValues { (key, title) ->
            label(panel, title, 15, ink, true)
            Spinner(this).also { choice ->
                choice.contentDescription = title
                choice.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, levels)
                choice.setSelection(current.optInt(key, 0))
                panel.addView(choice)
            }
        }
        AlertDialog.Builder(this).setTitle("Listening scores").setView(ScrollView(this).apply { addView(panel) })
            .setNegativeButton("Cancel", null).setPositiveButton("Save scores") { _, _ ->
                guarded {
                    rt.comparisons.rate(id, wav, choices.mapValues { it.value.selectedItemPosition }.filterValues { it > 0 })
                    render()
                }
            }.show()
    }
    private fun models() {
        val item = block()
        val id = modelPage ?: rt.backend
        val model = rt.model(id)
        button(item, id.label) { chooseBackend("Manage a model", id) { modelPage = it; render() } }
        label(item, when (id) {
            BackendId.FISH -> "INT8 slow transformer · FP32 fast transformer and DAC"
            BackendId.POCKET -> "Experimental · Japanese 6-layer Q8 · GGUF"
            BackendId.POCKET_BF16 -> "Experimental · Japanese six-layer BF16 · Buffered playback"
            BackendId.POCKET_MIXED -> "Experimental · Japanese Q8 backbone · BF16 codec · Buffered playback"
            BackendId.QWEN -> "Japanese · Q4 GGUF backbone and Q8/Q4 codec · CPU"
        })
        val ready = model.ready
        label(item, if (ready) "Verified installation" else "Installation required", color = accent)
        label(item, "${model.installedBytes / 1048576} MiB stored · ${model.totalBytes / 1048576} MiB model")
        val active = ModelTransfer.busy
        transferView = label(item, ModelTransfer.message)
        button(item, "Download or resume", !active && !ready) { transfer(id, "download") }
        button(item, "Import local directory", !active && !ready) {
            pendingImport = id
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), MODEL_DIR)
        }
        button(item, "Import local ZIP", !active && !ready) { pendingImport = id; open(MODEL_ZIP, "application/zip") }
        button(item, "Verify all file hashes", !active && model.installedBytes > 0) { transfer(id, "verify") }
        if (active) {
            button(item, "Cancel transfer") { ModelTransfer.cancel() }
            handler.postDelayed(updateTransfer, 500)
        }
        button(item, "Delete model files", !active && !busy && model.installedBytes > 0) {
            confirm("Delete installed and partial files for ${id.label}? Voice profiles are stored separately.") {
                background("Deleting files…", { rt.deleteModel(id); ModelTransfer.clearResult() })
            }
        }
        label(item, when (id) {
            BackendId.FISH -> "Fish Audio S1-mini and the crobs808 ONNX conversion use CC BY-NC-SA 4.0. Noncommercial use only unless separately authorized."
            BackendId.POCKET, BackendId.POCKET_BF16, BackendId.POCKET_MIXED ->
                "Japanese model by takuma104, adapted from Kyutai Pocket TTS. Model license · CC BY 4.0."
            BackendId.QWEN -> "Qwen3-TTS 0.6B Base by the Qwen team, converted to GGUF by BricksDisplay. Model license · Apache 2.0."
        })
        button(item, "Third-party licenses") {
            val paths = assets.list("licenses").orEmpty()
            AlertDialog.Builder(this).setTitle("Third-party licenses").setItems(paths) { _, index ->
                val text = assets.open("licenses/" + paths[index]).bufferedReader().use { it.readText() }
                val content = TextView(this).apply { setPadding(dp(16), dp(8), dp(16), dp(8)); this.text = text; textSize = 13f }
                AlertDialog.Builder(this).setTitle(paths[index]).setView(ScrollView(this).apply { addView(content) })
                    .setPositiveButton("Close", null).show()
            }.show()
        }
    }
    private fun chooseBackend(title: String, current: BackendId, ids: List<BackendId> = BackendId.entries,
                              select: (BackendId) -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(ids.map { it.label }.toTypedArray(), ids.indexOf(current)) { dialog, i ->
            dialog.dismiss(); guarded { select(ids[i]) }
        }.setNegativeButton("Cancel", null).show()
    }
    private fun transfer(id: BackendId, op: String, uri: Uri? = null) { ModelTransfer.start(this, op, uri, id); render() }
    private fun settings() {
        val options = rt.prefs
        val compute = block()
        label(compute, "AI engine", 20, ink, true)
        val benchmarkRunning = rt.benchmarkState.running
        engineChoice = button(compute, rt.backend.label, !busy && !benchmarkRunning) {
            val installed = BackendId.entries.filter { rt.model(it).ready &&
                (it == BackendId.FISH || android.os.Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a") }
            if (installed.isEmpty()) {
                AlertDialog.Builder(this).setMessage("Install a compatible model before selecting an engine.")
                    .setPositiveButton("Open Models") { _, _ -> navigate("Models") }
                    .setNegativeButton("Cancel", null).show()
                return@button
            }
            chooseBackend("Active synthesis engine", rt.backend, installed) { id ->
                if (id != rt.backend) {
                    stopSample(); preview.stop()
                    status = ""
                    background("Switching engine…", { rt.selectBackend(id) }, { modelPage = id })
                }
            }
        }
        if (benchmarkRunning) handler.postDelayed(updateBenchmark, 500)
        label(compute, rt.provider)
        if (rt.backend == BackendId.FISH) {
            button(compute, if (options.statefulFish) "Fish decoder · Stateful (experimental)" else "Fish decoder · Original",
                !busy && !benchmarkRunning) {
                AlertDialog.Builder(this).setTitle("Fish decoder")
                    .setSingleChoiceItems(arrayOf("Original CPU decoder", "Stateful CPU decoder (experimental)"),
                        if (options.statefulFish) 1 else 0) { dialog, index ->
                        dialog.dismiss()
                        if (options.statefulFish != (index == 1)) {
                            preview.stop()
                            background("Switching Fish decoder…", { rt.selectFishDecoder(index == 1) })
                        }
                    }.setNegativeButton("Cancel", null).show()
            }
            if (options.statefulFish) {
                val vocoderSetting = if (options.arenaFish) "CPU arena (experimental)" else "Standard allocator"
                button(compute, "Fish vocoder · $vocoderSetting", !busy && !benchmarkRunning) {
                    AlertDialog.Builder(this).setTitle("Fish stateful vocoder")
                        .setSingleChoiceItems(arrayOf("Standard CPU allocator", "CPU arena (experimental, uses more RAM)"),
                            if (options.arenaFish) 1 else 0) { dialog, index ->
                            dialog.dismiss()
                            if (options.arenaFish != (index == 1)) {
                                preview.stop()
                                background("Switching Fish allocator…", { rt.selectFishArena(index == 1) })
                            }
                        }.setNegativeButton("Cancel", null).show()
                }
            }
            button(compute, if (options.sharedFish) "Fish transformer · Shared KV (experimental)" else "Fish transformer · Original",
                !busy && !benchmarkRunning) {
                AlertDialog.Builder(this).setTitle("Fish transformer")
                    .setSingleChoiceItems(arrayOf("Original CPU transformer", "Shared KV CPU transformer (experimental)"),
                        if (options.sharedFish) 1 else 0) { dialog, index ->
                        dialog.dismiss()
                        if (options.sharedFish != (index == 1)) {
                            preview.stop()
                            background("Switching Fish transformer…", { rt.selectFishTransformer(index == 1) })
                        }
                    }.setNegativeButton("Cancel", null).show()
            }
        }
        if (rt.backend == BackendId.QWEN) {
            button(compute, if (options.causalQwen) "Qwen streaming · Causal (experimental)" else "Qwen streaming · Original",
                !busy && !benchmarkRunning) {
                AlertDialog.Builder(this).setTitle("Qwen streaming")
                    .setSingleChoiceItems(arrayOf("Original CPU stream", "Causal CPU stream (experimental)"),
                        if (options.causalQwen) 1 else 0) { dialog, index ->
                        dialog.dismiss()
                        if (options.causalQwen != (index == 1)) {
                            preview.stop()
                            background("Switching Qwen stream…", { rt.selectQwenCausal(index == 1) })
                        }
                    }.setNegativeButton("Cancel", null).show()
            }
        }
        slider(compute, "CPU threads", options.threads, 1, 8) { options.data.edit().putInt("threads", it).apply() }
        toggle(compute, "Preload model on service start", options.preload) {
            options.data.edit().putBoolean("preload", it).apply()
            if (it && rt.models.ready) rt.preload() else rt.release()
        }
        val cache = block()
        label(cache, "Playback and speech cache", 20, ink, true)
        playbackOptions(cache)
        button(cache, "Learning and request diagnostics") { navigate("Learning") }
        slider(cache, "Storage limit", options.cacheMb, 0, 1024, " MiB") {
            options.data.edit().putInt("cacheMb", it).apply()
            rt.trimCache()
        }
        button(cache, "Clear generated speech cache", !busy) { background("Clearing cache…", { rt.clearCache() }) }
        button(cache, "Navigation voices and cache") { navigate("Navigation") }
        val fallback = block()
        label(fallback, "Offline fallback", 20, ink, true)
        button(fallback, options.fallback.ifEmpty { "Disabled" }) {
            val packages = listOf("") + OfflineFallback.installed(this)
            AlertDialog.Builder(this).setTitle("Offline engine").setItems(packages.map { it.ifEmpty { "Disabled" } }.toTypedArray()) { _, i ->
                options.data.edit().putString("fallback", packages[i]).apply(); render()
            }.show()
        }
        slider(fallback, "First-audio deadline", options.thresholdMs / 250, 1, 120, " ms", { (it * 250).toString() }) {
            options.data.edit().putInt("thresholdMs", it * 250).apply()
        }
        val diag = block()
        label(diag, "Device measurements", 20, ink, true)
        val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val temp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val capacity = getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val current = getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val mem = ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        label(diag, "Process PSS · ${Debug.getPss() / 1024} MiB\nDevice RAM available · ${mem.availMem / 1048576} MiB")
        label(diag, "Battery · ${capacity}% · " + if (temp < 0) "temperature unavailable" else "${temp / 10.0} °C")
        if (current != Int.MIN_VALUE) label(diag, "Device battery current · ${current / 1000} mA")
        val thermal = getSystemService(PowerManager::class.java).currentThermalStatus
        label(diag, "Thermal status · " + listOf("normal", "light", "moderate", "severe", "critical", "emergency", "shutdown").getOrElse(thermal) { "unknown" })
        label(diag, rt.lastStats)
        button(diag, "Benchmark installed engines") { navigate("Benchmark") }
        button(diag, "Refresh measurements") { render() }
        toggle(diag, "Log timing locally", options.logging) { options.data.edit().putBoolean("logging", it).apply() }
        button(diag, "Delete timing log") { rt.clearLogs(); Toast.makeText(this, "Timing log cleared", Toast.LENGTH_SHORT).show() }
    }
    private fun playbackOptions(box: LinearLayout) {
        val policies = arrayOf("Progressive", "Fully buffered", "Adaptive")
        val current = rt.prefs.playbackPolicy
        button(box, "Playback · ${policies[current.ordinal]}") {
            AlertDialog.Builder(this).setTitle("Playback for uncached speech")
                .setItems(policies) { _, i ->
                    rt.prefs.data.edit().putString("playback", PlaybackPolicy.entries[i].name).apply()
                    render()
                }.show()
        }
        label(box, when (current) {
            PlaybackPolicy.PROGRESSIVE -> "Starts early. Slow models can pause during playback."
            PlaybackPolicy.FULL -> "Waits for the entire request to prevent generation gaps."
            PlaybackPolicy.ADAPTIVE -> "Buffers slow requests. Starts earlier when measured delivery has enough reserve."
        } + " Cached audio starts immediately. Any enabled fallback deadline applies to first playback PCM.")
    }

    private fun prepareHistory(rows: List<RequestRecord>) {
        val eligible = RequestHistory.candidates(rows)
        require(eligible.isNotEmpty()) { "No matching Japanese requests to prepare" }
        AlertDialog.Builder(this).setTitle("Prepare ${eligible.size} complete instructions?")
            .setMessage("Uses each original speech rate. Matching recordings will be reused. This creates a separate local preparation plan that survives history deletion.")
            .setNegativeButton("Cancel", null).setPositiveButton("Prepare") { _, _ ->
                guarded {
                    check(eligible.all(rt::matches)) { "Restore the original engine, voice and settings first" }
                    val items = eligible.map { NavigationPreparationItem(requireNotNull(it.text), rate = it.speed) }
                    NavigationPreparationService.start(this, items, 100, Locale.JAPAN)
                    pendingInstructions.clear()
                    navigate("Navigation")
                }
            }.show()
    }

    private fun learningPage() {
        val box = block()
        button(box, "Back to Navigation") { navigate("Navigation") }
        val prefs = rt.prefs
        label(box, "Private request history", 18, ink, true)
        label(box, "Exact requests can reveal locations and street names. History keeps the last 200 events outside backup. Only uniquely identified navigation apps can supply text. Redacted diagnostics can cover other clients.")
        toggle(box, "Save detailed navigation text locally", prefs.history) { enabled ->
            val editor = prefs.data.edit().putBoolean("navigationHistory", enabled)
            if (!enabled) editor.putBoolean("autoLearn", false)
            editor.apply()
            render()
        }
        if (prefs.history) {
            toggle(box, "Learn completed Japanese instructions", prefs.autoLearn) {
                if (prefs.learnedNavigationMb > 0) prefs.data.edit().putBoolean("autoLearn", it).apply()
                else alert("Increase learned storage in Navigation first")
                render()
            }
            label(box, "Saves successful new full speech in the background under the learned limit. Audio remains until evicted or cleared separately in Navigation.")
        }
        toggle(box, "Request diagnostics · no text in logcat", prefs.diagnostics) {
            prefs.data.edit().putBoolean("diagnostics", it).apply()
        }
        val filterHere = hereOnly ?: (prefs.navigationProfile == NavigationCatalog.Profile.HERE)
        toggle(box, "Show and export only HERE WeGo", filterHere) {
            hereOnly = it
            pendingInstructions.clear()
            render()
        }
        val rows = requestRows(filterHere)
        val navigation = rows.filter { it.text != null }
        val candidates = RequestHistory.candidates(navigation)
        val scopes = candidates.map { it.speed }.distinct().associateWith { rate ->
            runCatching { rt.navigationPreparationScope(rate) }.getOrNull()
        }
        val compatible = candidates.filter { it.language == "ja-JP" && it.scope == scopes[it.speed] }
        val pending = compatible.filter { !rt.preparedFor(requireNotNull(it.text), it.speed) }
        val counts = navigation.filter { it.reusable }.groupingBy { it.key }.eachCount()
        val frequent = pending.filter { counts.getValue(it.key) >= 2 }
        pendingInstructions.retainAll(pending.map { it.id }.toSet())
        val completedHits = rows.count { it.hit && it.success }
        val percentage = if (rows.isEmpty()) "—" else "${100 * completedHits / rows.size}%"
        label(box, "${rows.size} requests · $completedHits completed hits ($percentage) · " +
            "${rows.count { !it.hit }} misses · ${rows.count { it.cancelled }} cancelled")
        label(box, "${pending.size} compatible instructions available to prepare · ${frequent.size} repeated. A PCM deficit estimates supply gaps, not audible pauses.")
        val canStart = !busy && !NavigationPreparationService.state.running && rt.models.ready
        button(box, "Prepare frequent instructions", canStart && frequent.isNotEmpty()) { prepareHistory(frequent) }
        button(box, "Prepare selected", canStart) { prepareHistory(pending.filter { it.id in pendingInstructions }) }
        button(box, "Refresh") { render() }
        button(box, "Export diagnostics", rows.isNotEmpty() && !busy) {
            val options = if (prefs.history) arrayOf("Redacted timings", "Include private navigation text") else arrayOf("Redacted timings")
            AlertDialog.Builder(this).setTitle("Choose a local folder on this device").setItems(options) { _, i ->
                exportRequestText = i == 1
                exportHereOnly = filterHere
                create(EXPORT_HISTORY, "application/json", "AniTTS-diagnostics.json")
            }.show()
        }
        button(box, "Clear all apps’ request history", rt.history.all().isNotEmpty()) {
            confirm("Delete every app’s request records, including hidden rows? Saved audio and preparation plans are separate.") {
                rt.history.clear()
                pendingInstructions.clear()
                render()
            }
        }
        val filters = arrayOf("Recent", "Cache hits and learned", "Unrecognized", "Cache misses", "Repeated", "PCM deficit", "Pending preparation", "Cancelled or failed")
        button(box, "Show · ${filters[historyFilter]}") {
            AlertDialog.Builder(this).setItems(filters) { _, index ->
                historyFilter = index
                historyLimit = 12
                render()
            }.show()
        }
        val display = when (historyFilter) {
            1 -> rows.filter { it.success && (it.hit || it.saved) }
            2 -> rows.filter { it.parser == "unsupported" }
            3 -> rows.filterNot { it.hit }
            4 -> candidates.filter { counts.getValue(it.key) >= 2 }
            5 -> rows.filter { it.deficitMs > 0 }
            6 -> pending
            7 -> rows.filterNot { it.success }
            else -> rows
        }
        val voices = rt.profiles.list().associate { it.id to it.name }
        val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        for (record in display.take(historyLimit)) {
            val item = block()
            label(item, record.text ?: "Text withheld", 17, ink, true)
            label(item, "${date.format(Date(record.time))} · ${record.caller ?: "Unknown client"} · UID ${record.uid}")
            label(item, "${record.engine} · ${voices[record.voice] ?: record.requestedVoice} · ${record.language} · speed ${record.speed}% · pitch ${record.pitch}%")
            label(item, "${record.status} · ${record.source} · ${record.policy}\n${record.parser} · ${record.reason}" +
                (if (record.saved) " · learned" else ""), color = accent)
            fun ms(value: Long) = if (value >= 0) "$value ms" else "—"
            label(item, "First PCM ${ms(record.firstMs)} · total ${ms(record.totalMs)} · supply deficit ${ms(record.deficitMs)}\n" +
                "Model ${ms(record.modelMs)} · reference ${ms(record.referenceMs)} · buffer ${ms(record.bufferedMs)}\n" +
                "${record.config} · language result ${record.availability ?: "—"}")
            if (record.reusable) {
                label(item, "${counts[record.key]} requests with matching settings")
                val candidate = pending.firstOrNull { it.key == record.key }
                if (candidate != null) {
                    toggle(item, "Select for preparation", candidate.id in pendingInstructions) {
                        if (it) pendingInstructions.add(candidate.id) else pendingInstructions.remove(candidate.id)
                    }
                    button(item, "Prepare this instruction", canStart) { prepareHistory(listOf(record)) }
                }
                if (compatible.any { it.key == record.key }) {
                    button(item, "Listen to saved recording", !busy) {
                        var wave: File? = null
                        background("Reading recording…", { wave = rt.reviewInstruction(record) }, {
                            guarded { playSample(requireNotNull(wave), temporary = true) {} }
                        })
                    }
                    button(item, "Stop playback") { stopSample() }
                } else label(item, "Select the original voice, model and settings to prepare this request.")
            }
            button(item, "Delete record") { rt.history.delete(record.id); render() }
        }
        if (display.size > historyLimit) button(block(), "Show more") { historyLimit += 12; render() }
    }

    private fun requestRows(filterHere: Boolean) = rt.history.all().filter {
        !filterHere || it.caller == "com.here.app.maps"
    }

    private fun navigationProgressText(): String {
        val state = NavigationPreparationService.state
        val progress = state.progress
        if (progress.total == 0) return state.message
        val remainingMs = progress.remainingMs
        val estimate = if (state.running && remainingMs != null && progress.checked < progress.total) {
            " · estimated ${(remainingMs + 59_999) / 60_000} min and " +
                "${(requireNotNull(progress.remainingBytes) + 1_048_575) / 1_048_576} MiB remaining"
        } else ""
        return "${state.message} · ${progress.checked} of ${progress.total} checked$estimate"
    }

    private fun navigationPage() {
        val box = block()
        val voice = rt.profiles.active()
        val active = NavigationPreparationService.state.running
        val canPrepare = !busy && !active && voice != null && rt.models.ready
        val locale = navigationLocale()
        val japanese = locale == Locale.JAPAN
        val profile = rt.prefs.navigationProfile
        label(box, rt.backend.label, 18, ink, true)
        button(box, "Navigation profile · ${profile.label}") {
            val choices = NavigationCatalog.Profile.entries
            AlertDialog.Builder(this).setTitle("Navigation voice pack")
                .setItems(choices.map { it.label }.toTypedArray()) { _, index ->
                    val choice = choices[index]
                    navigationLanguage = 0
                    navigationCategories = choice.categories.toMutableSet()
                    rt.prefs.data.edit().putString("navigationProfile", choice.name).apply()
                    if (choice == NavigationCatalog.Profile.HERE) navigationPreview = NavigationCatalog.HERE_OBSERVED
                    render()
                }.show()
        }
        if (profile == NavigationCatalog.Profile.HERE) {
            label(box, "In HERE WeGo, turn off spatial audio if guidance is silent. The starter pack includes observed cues and related variants. Use Learning for your actual instructions.", color = accent)
        }
        button(box, "Language · ${locale.getDisplayLanguage(Locale.ENGLISH)}") {
            val options = languages.withIndex().filter { rt.supports(it.value) }
            AlertDialog.Builder(this).setTitle("Navigation language").setItems(
                options.map { it.value.getDisplayLanguage(Locale.ENGLISH) }.toTypedArray()
            ) { _, index -> navigationLanguage = options[index].index; render() }.show()
        }
        button(box, voice?.name ?: "Select a voice profile") {
            val voices = rt.profiles.list()
            if (voices.isEmpty()) navigate("Voices")
            else AlertDialog.Builder(this).setTitle("Navigation voice")
                .setItems(voices.map { it.name }.toTypedArray()) { _, index ->
                    guarded { rt.profiles.select(voices[index].id); if (rt.prefs.preload) rt.preload(); render() }
                }.show()
        }
        toggle(box, "Hybrid navigation (experimental)", rt.prefs.hybridNavigation) {
            rt.prefs.data.edit().putBoolean("hybridNavigation", it).apply()
            render()
        }
        val dialogueLabels = linkedMapOf("original" to "Original", "kaoruko" to "Navigation library",
            "vladilena" to "Vladilena Milizé", "rem" to "Rem", "custom" to "Custom")
        button(box, "Spoken dialogue · ${dialogueLabels[rt.prefs.dialogueProfile]}") {
            val choices = NavigationDialogue.profiles
            AlertDialog.Builder(this).setTitle("Spoken dialogue")
                .setItems(choices.map { dialogueLabels[it] }.toTypedArray()) { _, index ->
                    rt.prefs.data.edit().putString("dialogueProfile", choices[index]).apply()
                    render()
                }.show()
        }
        label(box, "Rewrites complete Japanese navigation text on this device. A changed sentence is used only when its exact audio is prepared for this voice and these settings; otherwise Maps wording remains.")
        toggle(box, "Generate new names when previewing", rt.prefs.generateNavigationClips) {
            rt.prefs.data.edit().putBoolean("generateNavigationClips", it).apply()
        }
        label(box, "Hybrid settings apply to regular Android TTS. The Maps adapter only requests prepared recordings. Maps handles missing cues.")
        playbackOptions(box)
        val ready = block()
        label(ready, "Navigation readiness", 18, ink, true)
        fun checkItem(ok: Boolean, name: String) = label(ready, (if (ok) "✓  " else "○  ") + name, color = if (ok) accent else quiet)
        checkItem(rt.models.ready, "Offline model installed for generation (optional for indexed playback)")
        checkItem(voice != null, "Reference voice selected")
        checkItem(android.provider.Settings.Secure.getString(contentResolver, "tts_default_synth") == packageName, "AniTTS is the preferred engine")
        checkItem(rt.prefs.hybridNavigation && rt.backend in setOf(BackendId.FISH, BackendId.QWEN) && japanese, "Japanese clause matching enabled")
        if (profile == NavigationCatalog.Profile.HERE && japanese) {
            checkItem(rt.preparedFor(NavigationCatalog.HERE_OBSERVED, navigationSpeed), "Reported HERE instruction prepared at $navigationSpeed%")
        }
        checkItem(rt.prefs.autoLearn, "Automatic learning (optional)")
        val recent = requestRows(profile == NavigationCatalog.Profile.HERE).filter { it.text != null }
        if (recent.isNotEmpty()) label(ready, "${recent.size} requests · ${recent.count { it.hit && it.success }} cache hits · ${recent.count { it.cancelled }} cancelled")
        button(ready, "Learning and request history") { navigate("Learning") }

        val prepare = block()
        val builtIn = japanese && profile != NavigationCatalog.Profile.CUSTOM
        if (builtIn) {
            label(prepare, "Prepare a Japanese voice pack", 18, ink, true)
            for (category in profile.categories) {
                toggle(prepare, title(category.name), category in navigationCategories) {
                    if (it) navigationCategories.add(category) else navigationCategories.remove(category)
                }
            }
            button(prepare, "Distance coverage · ${title(navigationCoverage.name)}") {
                val coverage = NavigationCatalog.DistanceCoverage.entries
                AlertDialog.Builder(this).setTitle("Distance coverage")
                    .setItems(coverage.map { title(it.name) }.toTypedArray()) { _, index ->
                        navigationCoverage = coverage[index]; render()
                    }.show()
            }
        }
        slider(prepare, "Speech speed", navigationSpeed, 50, 200, "%") { navigationSpeed = it }
        if (builtIn) {
            fun pack() = NavigationCatalog.items(navigationCategories, navigationCoverage, profile)
            button(prepare, "Generate selected categories", canPrepare) { startNavigationPreparation(pack()) }
            label(prepare, "A saved cue can still mispronounce a distance or turn. Listen while stationary before using it.")
            button(prepare, "Review prepared pack", !busy && voice != null) {
                reviewPreparedPack(pack(), navigationSpeed)
            }
        }
        navigationProgress = label(prepare, navigationProgressText(), color = accent)
        if (active) {
            button(prepare, "Pause preparation") { NavigationPreparationService.pause(this) }
            handler.postDelayed(updateNavigation, 750)
        } else if (NavigationPreparationService.hasPlan(this)) {
            button(prepare, "Resume preparation", canPrepare) {
                NavigationPreparationService.resume(this)
                render()
            }
        }
        if (NavigationPreparationService.hasPlan(this)) button(prepare, "Cancel pending preparation") {
            NavigationPreparationService.discard(this)
            render()
        }

        val route = block()
        label(route, "Prepare route instructions", 18, ink, true)
        field(route, "Instructions, one per line", navigationPhrases, 4) { navigationPhrases = it }
        button(route, "Import instruction list") { open(NAVIGATION_INSTRUCTIONS, "text/*") }
        button(route, "Prepare exact instructions", canPrepare) {
            startNavigationPreparation(navigationPhrases.lineSequence().filter(String::isNotBlank)
                .map { NavigationPreparationItem(it) }.toList())
        }
        button(route, "Import prepared audio (.zip or .anv)") { open(IMPORT_NAVIGATION_PACK, "*/*") }
        if (japanese && rt.backend == BackendId.FISH) {
            label(route, "For a standalone Windows pack, switch to Navigation and use Voices → Add from a file. Profile-bound packs here require matching voice settings, Navigation library dialogue and 100% speed.")
            button(route, "Export settings for PC recordings", !busy && voice != null &&
                rt.prefs.dialogueProfile == "kaoruko" && navigationSpeed == 100) {
                exportVoiceSettings()
            }
        }
        button(route, "Export prepared audio archive") {
            create(EXPORT_NAVIGATION_PACK, "application/zip", "AniTTS-prepared.zip")
        }
        if (japanese) button(route, "Import street-name list") { open(NAVIGATION_NAMES, "text/*") }
        if (japanese && navigationNameImportCount > 0) {
            label(route, "$navigationNameImportCount imported names")
            button(route, "Prepare names in left and right turn context", canPrepare) {
                val names = navigationNames.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()
                val prepared = names.flatMap { name ->
                    listOf("左折", "右折").mapNotNull { turn ->
                        val instruction = if (profile == NavigationCatalog.Profile.HERE)
                            "百メートル進んだ後、${name}へ${turn}します。" else "100メートル先、${name}を${turn}してください。"
                        val named = NavigationText.parse(instruction)?.segments
                            ?.filterIsInstance<NavigationSegment.Dynamic>()?.singleOrNull() ?: return@mapNotNull null
                        NavigationPreparationItem(named.text, named.context, named.context.substringBefore('/'), named.name)
                            .takeIf { named.name == name }
                    }
                }
                require(prepared.size == 2 * names.size) { "One or more names do not match the supported Japanese street syntax" }
                startNavigationPreparation(prepared)
            }
        }

        val previewBox = block()
        label(previewBox, "Compare speech", 18, ink, true)
        field(previewBox, "Navigation instruction", navigationPreview, 2) { navigationPreview = it }
        statusView = label(previewBox, status)
        button(previewBox, "Play as Android navigation", !busy && voice != null && rt.models.ready) {
            preview.play(navigationPreview, voiceId(voice?.id, locale), navigationSpeed / 100f)
        }
        if (japanese) button(previewBox, "Preview named clauses", !busy && voice != null && rt.models.ready) {
            preview.play(navigationPreview, voiceId(voice?.id, locale), navigationSpeed / 100f, navigationPreview = true)
        }
        button(previewBox, "Play full AI synthesis", !busy && voice != null && rt.models.ready) {
            preview.play(navigationPreview, voiceId(voice?.id, locale), navigationSpeed / 100f, fullSynthesis = true)
        }
        button(previewBox, "Stop") { preview.stop() }
        button(previewBox, "Save last preview WAV") {
            check(preview.last != null) { "Play a complete preview first" }
            create(EXPORT_WAV, "audio/wav", "AniTTS-navigation.wav")
        }

        val cache = block()
        val (exact, clips) = rt.navigationStorage(voice?.id)
        label(cache, "Navigation storage", 18, ink, true)
        val libraryBytes = rt.bankBytes(voice?.id)
        if (libraryBytes > 0) label(cache, String.format(Locale.ROOT,
            "%.2f MiB indexed library · select Navigation library dialogue for playback", libraryBytes / 1_048_576.0))
        label(cache, "${exact.first} exact phrases · ${clips.preparedCount} prepared clips · ${clips.learnedCount} learned clips")
        label(cache, String.format(Locale.ROOT, "%.2f MiB prepared · %.2f MiB learned",
            (exact.second + clips.preparedBytes + libraryBytes) / 1_048_576.0, clips.learnedBytes / 1_048_576.0))
        val hits = rt.navigationHitCounts()
        if (hits.isNotEmpty()) label(cache, hits.entries.joinToString("\n") { "${it.key}: ${it.value}" })
        label(cache, "Indexed packs share a ${rt.prefs.packLimitMiB} MiB limit. Change it in Packs. Imports keep 64 MiB free and need room for a temporary copy.")
        slider(cache, "Learned audio storage limit", rt.prefs.learnedNavigationMb, 0, 256, " MiB") {
            rt.prefs.data.edit().putInt("learnedNavigationMb", it).apply()
            rt.trimLearnedNavigation()
        }
        if (voice != null) button(cache, "Review cached names", !busy) {
            var entries = emptyList<NavigationClipStore.Entry>()
            background("Reading cached names…", { entries = rt.namedNavigation(voice.id) }, {
                if (entries.isEmpty()) alert("No cached names for this voice")
                else AlertDialog.Builder(this).setTitle("Cached names · ${entries.size} clips")
                    .setItems(entries.map { "${it.label} · ${if (it.reviewed) "Reviewed" else "Pending review"}" }.toTypedArray()) { _, i ->
                        reviewNavigationClip(entries[i])
                    }.show()
            })
        }
        if (voice != null) button(cache, "Clear learned clips for this voice", !busy) {
            var categories = emptyList<String>()
            background("Reading clip categories…", {
                categories = rt.learnedCategories(voice.id)
            }, {
                if (categories.isEmpty()) alert("No learned clips to clear")
                else AlertDialog.Builder(this).setTitle("Clear learned audio")
                    .setItems((listOf("All learned clips") + categories.map { title(it.replace('_', ' ')) }).toTypedArray()) { _, index ->
                        val category = categories.getOrNull(index - 1)
                        confirm("Delete the selected learned audio?") {
                            background("Clearing learned audio…", { rt.clearLearnedNavigation(voice.id, category) })
                        }
                    }.show()
            })
        }
        button(cache, "Clear prepared audio", !busy && !active) {
            confirm("Delete all prepared navigation audio?") {
                background("Clearing prepared audio…", { rt.clearPreparedNavigation() })
            }
        }
    }

    private fun reviewPreparedPack(items: List<NavigationPreparationItem>, rate: Int) {
        var saved = emptyList<Runtime.PackRecording>()
        background("Finding prepared recordings…", { saved = rt.packRecordings(items, rate) }, {
            if (screen != "Navigation" || isFinishing) return@background
            if (saved.isEmpty()) {
                alert("No prepared audio for these categories, voice, speed and model settings.")
                return@background
            }
            val labels = saved.map { if (it.item.context == null) it.item.text else "Clip · ${it.item.text}" }
            AlertDialog.Builder(this).setTitle("Listen · ${saved.size} of ${items.size} saved at $rate%")
                .setSingleChoiceItems(labels.toTypedArray(), -1) { _, i ->
                    guarded {
                        stopSample()
                        playSample(saved[i].openWave(), temporary = true)
                    }
                }.setNegativeButton("Stop and close", null).setOnDismissListener { stopSample() }.show()
        })
    }

    private fun reviewNavigationClip(entry: NavigationClipStore.Entry) {
        AlertDialog.Builder(this).setTitle(entry.label).setMessage(entry.key.text)
            .setNegativeButton("Close", null)
            .setNeutralButton("Delete") { _, _ ->
                confirm("Delete this cached name and context?") {
                    background("Deleting the cached clip…", { rt.deleteNavigationClip(entry) })
                }
            }.setPositiveButton("Listen") { _, _ ->
                guarded {
                    playSample(rt.listenToNavigationClip(entry), temporary = true) {
                        if (!entry.reviewed && !isFinishing && !isDestroyed && screen == "Navigation") {
                            AlertDialog.Builder(this).setTitle("Use this pronunciation in live navigation?")
                                .setMessage(entry.key.text).setNegativeButton("Keep pending", null)
                                .setPositiveButton("Approve clip") { _, _ ->
                                    guarded { rt.approveNavigationClip(entry); render() }
                                }.show()
                        }
                    }
                }
            }.show()
    }

    private fun title(value: String) = value.lowercase(Locale.ROOT).replaceFirstChar(Char::uppercase)

    private fun navigationLocale() = languages[navigationLanguage].takeIf { rt.supports(it) } ?: Locale.JAPAN

    private fun startNavigationPreparation(items: List<NavigationPreparationItem>) {
        require(items.isNotEmpty()) { "Choose phrases to prepare" }
        AlertDialog.Builder(this).setTitle("Prepare ${items.distinctBy { it.text to it.context }.size} clips?")
            .setMessage("Preparation runs locally in the background. Live TTS pauses it and keeps completed clips.")
            .setNegativeButton("Cancel", null).setPositiveButton("Prepare") { _, _ ->
                guarded { NavigationPreparationService.start(this, items, navigationSpeed, navigationLocale()); render() }
            }.show()
    }
    private fun open(code: Int, mime: String) {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime), code)
    }
    private fun create(code: Int, mime: String, name: String) {
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime)
            .putExtra(Intent.EXTRA_TITLE, name).apply {
                if (code == EXPORT_HISTORY) putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            }, code)
    }
    private fun documentName(uri: Uri) = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: "selected"
    @Deprecated("Storage Access Framework activity results")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        val uri = data?.data ?: return
        if (result != RESULT_OK) return
        guarded {
            when (code) {
                EXPORT_HISTORY -> {
                    val detailed = exportRequestText && rt.prefs.history
                    exportRequestText = false
                    background("Exporting local diagnostics…", {
                        val json = JSONArray()
                        for (record in requestRows(exportHereOnly)) {
                            val row = record.json()
                            if (detailed && rt.prefs.history) row.put("text", record.text)
                            json.put(row)
                        }
                        requireNotNull(contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(json.toString(2)) }
                    })
                }
                AUDIO -> { draftAudio = uri; render() }
                IMAGE -> { draftImage = uri; render() }
                IMPORT_VOICE -> navigation.fileChosen(uri, documentName(uri))
                IMPORT_BANK -> {
                    val id = requireNotNull(packTarget) { "Select a voice and choose the file again." }
                    packTarget = null
                    chooseRecordings(uri, id)
                }
                IMPORT_NAVIGATION_PACK -> background("Importing prepared audio…", {
                    val imported = requireNotNull(contentResolver.openInputStream(uri)).use {
                        rt.importPreparedNavigation(it, navigationSpeed, navigationLocale())
                    }
                    status = "Imported $imported prepared recordings."
                }, { render() })
                EXPORT_LIBRARY_ID -> background("Saving voice settings…", {
                    requireNotNull(contentResolver.openOutputStream(uri, "wt")).use { rt.exportLibraryIdentity(it) }
                    status = "Saved private voice settings for PC generation."
                }, { render() })
                EXPORT_NAVIGATION_PACK -> background("Exporting prepared audio…", {
                    val items = navigationPhrases.lineSequence().map(String::trim)
                        .filter(String::isNotEmpty).distinct().map { NavigationPreparationItem(it) }.toList()
                    val exported = requireNotNull(contentResolver.openOutputStream(uri, "w")).use {
                        rt.exportPreparedNavigation(items, navigationSpeed, navigationLocale(), it)
                    }
                    status = "Exported $exported prepared phrases."
                }, { render() })
                NAVIGATION_NAMES, NAVIGATION_INSTRUCTIONS -> {
                    var lines = emptyList<String>()
                    background("Reading local navigation list…", {
                        val source = requireNotNull(contentResolver.openInputStream(uri)) { "Cannot read the selected list" }
                        source.bufferedReader(Charsets.UTF_8).use { reader ->
                            val buffer = CharArray(32_769)
                            var used = 0
                            while (used < buffer.size) {
                                val count = reader.read(buffer, used, buffer.size - used)
                                if (count < 0) break
                                used += count
                            }
                            require(used < buffer.size) { "The navigation list exceeds 32,768 characters" }
                            lines = String(buffer, 0, used).removePrefix("\uFEFF").lineSequence()
                                .filter(String::isNotBlank).distinct().toList()
                            require(lines.size in 1..(if (code == NAVIGATION_NAMES) 150 else 300)) {
                                "The navigation list is empty or has too many lines"
                            }
                        }
                    }, {
                        if (code == NAVIGATION_NAMES) {
                            navigationNames = lines.joinToString("\n") { it.trim() }
                            navigationNameImportCount = lines.size
                        } else navigationPhrases = lines.joinToString("\n")
                    })
                }
                TRANSCRIPT -> {
                    var text = ""
                    background("Reading transcript…", {
                        contentResolver.openInputStream(uri)!!.bufferedReader(Charsets.UTF_8).use { reader ->
                            val buffer = CharArray(65537)
                            var n = 0
                            while (n < buffer.size) { val count = reader.read(buffer, n, buffer.size - n); if (count < 0) break; n += count }
                            require(n < buffer.size) { "Reference transcript is too large" }
                            text = String(buffer, 0, n).removePrefix("\uFEFF").trimEnd('\r', '\n')
                        }
                    }, { draftTranscript = text })
                }
                MODEL_ZIP, MODEL_DIR -> {
                    val target = requireNotNull(pendingImport) { "Select the model and start the import again" }
                    pendingImport = null
                    transfer(target, if (code == MODEL_ZIP) "zip" else "directory", uri)
                }
                IMPORT_PROFILE -> background("Importing profile…", { rt.profiles.importProfile(uri) })
                EXPORT_PROFILE -> {
                    val id = requireNotNull(exportId)
                    background("Exporting profile…", { rt.profiles.exportProfile(id, uri) })
                }
                EXPORT_WAV -> {
                    val file = requireNotNull(preview.last)
                    background("Saving WAV…", {
                        file.inputStream().use { input -> contentResolver.openOutputStream(uri, "wt")!!.use { input.copyTo(it) } }
                    })
                }
                COMPARISON_WAV, COMPARISON_ZIP -> {
                    val id = requireNotNull(comparisonId) { "Choose a saved comparison" }
                    val name = sampleToExport
                    background("Exporting comparison…", {
                        requireNotNull(contentResolver.openOutputStream(uri, "wt")) { "Cannot open the selected document" }.use { output ->
                            if (code == COMPARISON_ZIP) rt.comparisons.export(id, output)
                            else rt.comparisons.audio(id, requireNotNull(name)).inputStream().use { it.copyTo(output) }
                        }
                    })
                }
            }
        }
    }
    private companion object {
        const val AUDIO = 10; const val IMAGE = 11; const val TRANSCRIPT = 12; const val MODEL_DIR = 13
        const val MODEL_ZIP = 14; const val IMPORT_PROFILE = 15; const val EXPORT_PROFILE = 16; const val EXPORT_WAV = 17
        const val COMPARISON_WAV = 18; const val COMPARISON_ZIP = 19
        const val NAVIGATION_NAMES = 20; const val NAVIGATION_INSTRUCTIONS = 21; const val EXPORT_HISTORY = 22
        const val IMPORT_NAVIGATION_PACK = 23; const val EXPORT_NAVIGATION_PACK = 24
        const val EXPORT_LIBRARY_ID = 25
        const val IMPORT_BANK = 26; const val IMPORT_VOICE = 27
    }
}
