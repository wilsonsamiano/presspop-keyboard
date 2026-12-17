package com.wilson.presspopkeyboard

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.Settings
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * PressPop setup screen + personal keyboard controls.
 * - Enable / switch the keyboard (Android requires this by hand).
 * - Dark / light theme for the keyboard and for this
 *   settings screen itself (code 30: the screen used
 *   to stay Light even when Dark was chosen).
 * - My Words: personal words, active at once. They are never
 *   autocorrected and are suggested first. Learned words (typed
 *   at least 77 times, code 36; raised to 77 in code 44) appear
 *   here too, via the
 *   personal dictionary. Contacts names can be imported here
 *   (code 36) so people's names are never autocorrected away.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var personal: PersonalDictionary

    // Labels that more than one button changes (the setup steps share
    // their settings with the sections below), refreshed together.
    private val labelRefreshers = mutableListOf<() -> Unit>()
    private fun refreshAllLabels() = labelRefreshers.forEach { it() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        personal = PersonalDictionary(this)
        // Code 45: same one-time purge as the keyboard
        // itself — the app can open straight to My Words
        // before the keyboard ever runs, and the list
        // reads learnedWords() directly, so the purge
        // has to run here too. Flag-guarded, so the
        // second call (whichever runs second) is a no-op.
        personal.purgeDictionaryWordsOnce()
        ErrorReporter.install(this)
        UpdateChecker.checkAuto(this)

        val version = packageManager.getPackageInfo(packageName, 0)
        findViewById<TextView>(R.id.versionText).text =
            "SafePop Keyboard - ${version.versionName} (code ${version.longVersionCode})"

        findViewById<Button>(R.id.enableButton).setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        findViewById<Button>(R.id.switchButton).setOnClickListener {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                .showInputMethodPicker()
        }
        findViewById<Button>(R.id.coffeeButton).setOnClickListener {
            startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://buymeacoffee.com/wilsonsamiano")
                )
            )
        }
        findViewById<Button>(R.id.updateButton).setOnClickListener {
            UpdateChecker.check(this)
        }
        // Code 45 (Wilson, Nov 9, 2026): the Install button
        // for a finished download. It appears here on the
        // main screen and stays until the update is
        // installed, so a missed system prompt never
        // strands a downloaded update. Refreshed on open
        // and every time we come back (see onResume).
        findViewById<Button>(R.id.installUpdateButton).setOnClickListener {
            if (!UpdateChecker.installDownloadedApk(this)) {
                refreshInstallButton()
            }
        }
        refreshInstallButton()

        val settings = getSharedPreferences("presspop_settings", MODE_PRIVATE)
        val themeButton = findViewById<Button>(R.id.themeButton)
        fun refreshThemeLabel() {
            val mode = ThemeMode.current(settings)
            themeButton.text =
                "Theme: ${ThemeMode.label(mode)} (tap for ${ThemeMode.label(ThemeMode.next(mode))})"
        }
        refreshThemeLabel()
        themeButton.setOnClickListener {
            // Code 30 2nd commit: three modes now, in
            // order Light -> Dark -> System -> Light.
            // System means follow the device's own dark
            // mode, for both this screen and the
            // keyboard. The old dark_mode boolean is
            // kept in step as a fallback for older
            // versions, but theme_mode is what the
            // app and keyboard actually read.
            val mode = ThemeMode.next(ThemeMode.current(settings))
            settings.edit()
                .putString("theme_mode", mode)
                .putBoolean("dark_mode", mode == "dark")
                .apply()
            // Code 30: the same setting already drove
            // the keyboard, but this screen stayed Light
            // because the manifest theme was hardcoded
            // Light. Now the app theme is DayNight and
            // this button also switches the app itself,
            // immediately, by recreating this screen —
            // no need to close and reopen the app.
            // The keyboard itself still picks the new
            // theme up next time it opens.
            AppCompatDelegate.setDefaultNightMode(ThemeMode.nightMode(mode))
            refreshThemeLabel()
            Toast.makeText(
                this,
                "Theme: ${ThemeMode.label(mode)}. The keyboard picks it up next time it opens.",
                Toast.LENGTH_SHORT
            ).show()
            recreate()
        }

        // Voice typing permission, number row, one-handed width.
        // These are read by the keyboard service when it next starts;
        // switch keyboards away and back to apply them.
        findViewById<Button>(R.id.micButton).setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                Toast.makeText(this, "Microphone already allowed.", Toast.LENGTH_SHORT).show()
            } else {
                ActivityCompat.requestPermissions(
                    this, arrayOf(Manifest.permission.RECORD_AUDIO), 1
                )
            }
        }

        // Code 37 offline voice: System = the device's
        // speech service (existing behaviour, may send
        // audio to that service); Offline = sherpa-onnx
        // Whisper tiny on this device only, after the
        // model is downloaded below. The keyboard reads
        // voice_mode each time the mic is tapped, and
        // in Offline mode it never falls back silently
        // to the system recognizer if the model is
        // missing — see PressPopIME.handleVoice().
        val voiceModeButton = findViewById<Button>(R.id.voiceModeButton)
        fun refreshVoiceModeLabel() {
            val offline = settings.getString("voice_mode", "system") == "offline"
            voiceModeButton.text = if (offline) {
                "Voice mode: Offline (tap for System)"
            } else {
                "Voice mode: System (tap for Offline)"
            }
        }
        refreshVoiceModeLabel()
        voiceModeButton.setOnClickListener {
            val offline = settings.getString("voice_mode", "system") != "offline"
            settings.edit().putString("voice_mode", if (offline) "offline" else "system").apply()
            refreshVoiceModeLabel()
            Toast.makeText(
                this,
                if (offline) "Offline voice on — download the model below if you have not yet."
                else "System voice on.",
                Toast.LENGTH_SHORT
            ).show()
        }
        findViewById<Button>(R.id.downloadVoiceModelButton).setOnClickListener {
            if (OfflineVoiceModel.isDownloaded(this)) {
                Toast.makeText(this, "Offline voice model is already downloaded.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Toast.makeText(
                this,
                "Downloading offline voice model… one time only, about 120–150 MB. Keep this screen open.",
                Toast.LENGTH_LONG
            ).show()
            Thread {
                val error = OfflineVoiceModel.download(this) { }
                runOnUiThread {
                    Toast.makeText(
                        this,
                        error ?: "Offline voice model downloaded. Switch Voice mode to Offline to use it.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }.start()
        }
        val numberRowButton = findViewById<Button>(R.id.numberRowButton)
        fun refreshNumberRowLabel() {
            val on = settings.getBoolean("number_row", false)
            numberRowButton.text = if (on) "Number row: On (tap to turn off)"
                else "Number row: Off (tap to turn on)"
        }
        refreshNumberRowLabel()
        numberRowButton.setOnClickListener {
            val on = !settings.getBoolean("number_row", false)
            settings.edit().putBoolean("number_row", on).apply()
            refreshNumberRowLabel()
            Toast.makeText(this, "It applies the next time the keyboard opens.", Toast.LENGTH_SHORT).show()
        }
        val oneHandedButton = findViewById<Button>(R.id.oneHandedButton)
        fun refreshOneHandedLabel() {
            val mode = settings.getString("one_handed", "full") ?: "full"
            oneHandedButton.text = when (mode) {
                "left" -> "Keyboard width: Left-handed (tap for Right)"
                "right" -> "Keyboard width: Right-handed (tap for Floating)"
                "floating" -> "Keyboard width: Floating (tap for Micro)"
                "micro" -> "Keyboard width: Micro floating, for swipe (tap for Full)"
                else -> "Keyboard width: Full (tap for Left-handed)"
            }
        }
        refreshOneHandedLabel()
        labelRefreshers.add { refreshOneHandedLabel() }
        oneHandedButton.setOnClickListener {
            val next = when (settings.getString("one_handed", "full")) {
                "full" -> "left"
                "left" -> "right"
                // Floating (Dec 2026, from the Nov 25 branch): a card
                // you drag by its handle, over the app instead of
                // pushing it up.
                "right" -> "floating"
                // Micro (Dec 2026, experimental): a small floating card
                // meant mostly for swipe; tapping on it is harder.
                "floating" -> "micro"
                else -> "full"
            }
            settings.edit().putString("one_handed", next).apply()
            refreshAllLabels()
            Toast.makeText(this, "It applies the next time the keyboard opens.", Toast.LENGTH_SHORT).show()
        }

        // Tenor API key for GIF / sticker search. Free key from the
        // Tenor developer site; without it the GIF panel explains
        // what to enter instead of failing silently.
        val tenorInput = findViewById<EditText>(R.id.tenorInput)
        tenorInput.setText(settings.getString("tenor_api_key", "") ?: "")
        findViewById<Button>(R.id.saveTenorButton).setOnClickListener {
            settings.edit().putString("tenor_api_key", tenorInput.text.toString().trim()).apply()
            Toast.makeText(this, "Tenor API key saved.", Toast.LENGTH_SHORT).show()
        }

        // Auto-update toggle + language packs + error reports.
        val autoUpdateButton = findViewById<Button>(R.id.autoUpdateButton)
        fun refreshAutoUpdateLabel() {
            autoUpdateButton.text = if (UpdateChecker.isAutoCheckEnabled(this)) {
                "Auto-check for updates: On (tap to turn off)"
            } else {
                "Auto-check for updates: Off (tap to turn on)"
            }
        }
        refreshAutoUpdateLabel()
        autoUpdateButton.setOnClickListener {
            UpdateChecker.setAutoCheckEnabled(this, !UpdateChecker.isAutoCheckEnabled(this))
            refreshAutoUpdateLabel()
        }

        fun setLanguage(code: String, name: String) {
            Dictionary.languageCode = code
            settings.edit().putString("language_code", code).apply()
            Toast.makeText(this, "Language: $name. It applies the next time the keyboard opens.", Toast.LENGTH_LONG).show()
        }
        findViewById<Button>(R.id.langEnButton).setOnClickListener { setLanguage("en", "English") }
        findViewById<Button>(R.id.langTlButton).setOnClickListener { setLanguage("tl", "Tagalog") }
        findViewById<Button>(R.id.langEsButton).setOnClickListener { setLanguage("es", "Spanish") }

        val langNameInput = findViewById<EditText>(R.id.langNameInput)
        fun installCustomPack(name: String, rawText: String) {
            val words = rawText.lines()
                .map { it.trim().lowercase() }
                .filter { it.length >= 2 && it.all { c -> c.isLetter() || c == '-' || c == '\'' } }
                .distinct()
                .take(5000)
            if (words.isEmpty()) {
                Toast.makeText(this, "That file had no usable words (one word per line).", Toast.LENGTH_LONG).show()
                return
            }
            val packName = name.ifBlank { "Custom" }
            getSharedPreferences("presspop_languages", MODE_PRIVATE).edit()
                .putString("custom_words", words.joinToString("\n"))
                .putString("custom_name", packName)
                .apply()
            Dictionary.customWords = words
            Dictionary.customLanguageName = packName
            setLanguage("custom", packName)
            findViewById<TextView>(R.id.customLangText).text =
                "Custom pack installed: $packName (${words.size} words). Tap the language button in the keyboard to cycle to it."
            Toast.makeText(this, "Installed $packName: ${words.size} words.", Toast.LENGTH_LONG).show()
        }
        val importLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri == null) return@registerForActivityResult
            try {
                val text = contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: ""
                installCustomPack(langNameInput.text.toString().trim(), text)
            } catch (e: Exception) {
                Toast.makeText(this, "Could not read that file.", Toast.LENGTH_LONG).show()
            }
        }
        findViewById<Button>(R.id.importLangButton).setOnClickListener {
            importLauncher.launch("text/plain")
        }
        findViewById<Button>(R.id.downloadLangButton).setOnClickListener {
            val urlText = findViewById<EditText>(R.id.langUrlInput).text.toString().trim()
            if (urlText.isBlank()) {
                Toast.makeText(this, "Paste a URL to a plain-text word list first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Thread {
                try {
                    val conn = java.net.URL(urlText).openConnection() as java.net.HttpURLConnection
                    conn.connectTimeout = 10000
                    conn.readTimeout = 15000
                    val text = conn.inputStream.bufferedReader().readText()
                    runOnUiThread { installCustomPack(langNameInput.text.toString().trim(), text) }
                } catch (e: Exception) {
                    runOnUiThread {
                        Toast.makeText(this, "Download failed. Check the URL.", Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }

        val errorToggleButton = findViewById<Button>(R.id.errorToggleButton)
        fun refreshErrorLabel() {
            errorToggleButton.text = if (ErrorReporter.isEnabled(this)) {
                "Anonymous error reports: On (tap to turn off)"
            } else {
                "Anonymous error reports: Off (tap to turn on)"
            }
        }
        refreshErrorLabel()
        errorToggleButton.setOnClickListener {
            ErrorReporter.setEnabled(this, !ErrorReporter.isEnabled(this))
            refreshErrorLabel()
        }
        findViewById<TextView>(R.id.errorInfoText).text =
            ErrorReporter.deviceInfo(this) +
            "\nCollected, if reporting is on: device info above + crash stack traces only.\n" +
            "Never: typed text, clipboard, personal words, accounts, or any identifier."
        findViewById<Button>(R.id.sendErrorsButton).setOnClickListener {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "SafePop error reports (anonymous)")
                putExtra(Intent.EXTRA_TEXT, ErrorReporter.reportText(this@MainActivity))
            }
            startActivity(Intent.createChooser(intent, "Send error reports"))
        }
        findViewById<Button>(R.id.clearErrorsButton).setOnClickListener {
            ErrorReporter.clear(this)
            Toast.makeText(this, "Stored error reports cleared.", Toast.LENGTH_SHORT).show()
        }

        // General debug mode (off by default): when on, swipe,
        // autocorrect, and suggestion taps each show one short
        // readout with what the feature saw and decided, so a
        // customer can reproduce a problem and email that line
        // instead of describing it. When off, the keyboard shows
        // no debug popups at all.
        val debugButton = findViewById<Button>(R.id.debugButton)
        fun refreshDebugLabel() {
            debugButton.text = if (DebugMode.isOn(this)) {
                "Debug mode: On (tap to turn off)"
            } else {
                "Debug mode: Off (tap to turn on)"
            }
        }
        refreshDebugLabel()
        debugButton.setOnClickListener {
            DebugMode.setOn(this, !DebugMode.isOn(this))
            refreshDebugLabel()
            Toast.makeText(
                this,
                if (DebugMode.isOn(this)) {
                    "Debug mode on. Swipe, autocorrect, and suggestion taps will show a short readout."
                } else {
                    "Debug mode off. No debug popups."
                },
                Toast.LENGTH_LONG
            ).show()
        }

        // Copy last debug line, Oct 29, 2026 (Wilson): the
        // in-keyboard banner only shows for 5 seconds, too fast
        // to copy by hand. Reproduce the problem once with debug
        // on, open this app, tap this button, then paste the line
        // into a message or email. If nothing has been shown yet,
        // it says so instead of copying a blank line.
        findViewById<Button>(R.id.copyDebugButton).setOnClickListener {
            val line = DebugMode.lastLine
            if (line.isNullOrEmpty()) {
                Toast.makeText(
                    this,
                    "No debug line yet. Turn debug on, reproduce it once, then tap this.",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                val clipboard =
                    getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(
                    android.content.ClipData.newPlainText("SafePop debug", line)
                )
                Toast.makeText(this, "Debug line copied. Paste it to send it.", Toast.LENGTH_SHORT).show()
            }
        }

        // Key tap pop sounds (on by default): a short pop on every
        // key tap, with a toggle here. Takes effect the next time
        // the keyboard opens.
        val keySoundsButton = findViewById<Button>(R.id.keySoundsButton)
        fun refreshKeySoundsLabel() {
            val on = getSharedPreferences("presspop_settings", MODE_PRIVATE)
                .getBoolean("key_sounds", true)
            keySoundsButton.text = if (on) {
                "Key sounds: On (tap to turn off)"
            } else {
                "Key sounds: Off (tap to turn on)"
            }
        }
        refreshKeySoundsLabel()
        keySoundsButton.setOnClickListener {
            val prefs = getSharedPreferences("presspop_settings", MODE_PRIVATE)
            val on = !prefs.getBoolean("key_sounds", true)
            prefs.edit().putBoolean("key_sounds", on).apply()
            refreshKeySoundsLabel()
            Toast.makeText(
                this,
                if (on) "Key sounds on." else "Key sounds off.",
                Toast.LENGTH_SHORT
            ).show()
        }

        // Code 49 (Wilson, Nov 18, 2026): autocorrect mode.
        // Dec 14, 2026: On is the default, and On fixes only clear
        // typos (PressPopIME.shouldAutoReplace).
        // Off = suggest only: the word stays as typed and
        // the fix waits in the strip; tapping it applies it, and
        // the typed word stays one tap (or Backspace) away.
        // On = auto-replace on Space / Enter, with the typed word
        // in the left slot and on Backspace to undo. Applies from
        // the next word typed, no restart needed.
        val autocorrectButton = findViewById<Button>(R.id.autocorrectButton)
        fun refreshAutocorrectLabel() {
            val on = getSharedPreferences("presspop_settings", MODE_PRIVATE)
                .getBoolean("autocorrect_auto", true)
            autocorrectButton.text = if (on) {
                "Autocorrect: Fix clear typos (tap for suggest only)"
            } else {
                "Autocorrect: Suggest only (tap to fix clear typos)"
            }
        }
        refreshAutocorrectLabel()
        labelRefreshers.add { refreshAutocorrectLabel() }
        autocorrectButton.setOnClickListener {
            val prefs = getSharedPreferences("presspop_settings", MODE_PRIVATE)
            val on = !prefs.getBoolean("autocorrect_auto", true)
            prefs.edit().putBoolean("autocorrect_auto", on).apply()
            refreshAllLabels()
            Toast.makeText(
                this,
                if (on) "Space will fix clear typos. Tap the typed word or Backspace to undo."
                else "Autocorrect will only suggest. Tap a suggestion to apply it.",
                Toast.LENGTH_SHORT
            ).show()
        }

        // Code 51 (Wilson, Nov 20, 2026): keyboard color themes.
        // A list of every theme, each with a row of swatches
        // (background, key, action key, accent) so the colors can
        // be compared before picking. The keyboard picks the new
        // theme up the next time it opens.
        val colorsButton = findViewById<Button>(R.id.keyboardColorsButton)
        fun refreshColorsLabel() {
            val id = KeyboardTheme.currentId(settings)
            colorsButton.text = "Keyboard colors: ${KeyboardTheme.label(id)} (tap to change)"
        }
        refreshColorsLabel()
        colorsButton.setOnClickListener {
            val choices = KeyboardTheme.CHOICES
            val currentId = KeyboardTheme.currentId(settings)
            val items = choices.map { (id, label) ->
                val pal = KeyboardTheme.previewPalette(id, this)
                val sb = SpannableStringBuilder()
                for (swatch in listOf(pal.background, pal.keyTop, pal.actionTop, pal.accentTop)) {
                    val start = sb.length
                    sb.append("\u25A0")
                    sb.setSpan(ForegroundColorSpan(swatch), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                sb.append("  ")
                val start = sb.length
                sb.append(label)
                if (id == currentId) {
                    sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                sb as CharSequence
            }.toTypedArray()
            val checked = choices.indexOfFirst { it.first == currentId }.coerceAtLeast(0)
            AlertDialog.Builder(this)
                .setTitle("Keyboard colors")
                .setSingleChoiceItems(items, checked) { dialog, which ->
                    val id = choices[which].first
                    settings.edit().putString(KeyboardTheme.PREF, id).apply()
                    refreshColorsLabel()
                    dialog.dismiss()
                    Toast.makeText(
                        this,
                        "${KeyboardTheme.label(id)} colors. The keyboard picks them up next time it opens.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        // Code 50 (Wilson, Nov 18, 2026): predictive touch. On by
        // default. A tap in the centre of a key always types that
        // key; only edge and gap taps use the word being typed to
        // pick the likelier key. Applies the next time a text field
        // opens.
        val predictiveTouchButton = findViewById<Button>(R.id.predictiveTouchButton)
        fun refreshPredictiveTouchLabel() {
            val on = getSharedPreferences("presspop_settings", MODE_PRIVATE)
                .getBoolean("predictive_touch", true)
            predictiveTouchButton.text = if (on) {
                "Predictive touch: On (tap to turn off)"
            } else {
                "Predictive touch: Off (tap to turn on)"
            }
        }
        refreshPredictiveTouchLabel()
        predictiveTouchButton.setOnClickListener {
            val prefs = getSharedPreferences("presspop_settings", MODE_PRIVATE)
            val on = !prefs.getBoolean("predictive_touch", true)
            prefs.edit().putBoolean("predictive_touch", on).apply()
            refreshPredictiveTouchLabel()
            Toast.makeText(
                this,
                if (on) "Predictive touch on: edge taps follow the word you are typing."
                else "Predictive touch off: every tap types the nearest key.",
                Toast.LENGTH_SHORT
            ).show()
        }

        // Code 37 (Wilson, Oct 30, 2026): Incognito /
        // "don't learn this" toggle. While on,
        // PersonalDictionary.noteTyped/notePair
        // return early and clipboard history is
        // not saved (see PressPopIME). Takes
        // effect the next time the keyboard
        // opens; nothing already learned is
        // deleted by turning it on.
        val incognitoButton = findViewById<Button>(R.id.incognitoButton)
        fun refreshIncognitoLabel() {
            val on = getSharedPreferences("presspop_settings", MODE_PRIVATE)
                .getBoolean("incognito", false)
            incognitoButton.text = if (on) {
                "Incognito (don't learn): On (tap to turn off)"
            } else {
                "Incognito (don't learn): Off (tap to turn on)"
            }
        }
        refreshIncognitoLabel()
        incognitoButton.setOnClickListener {
            val prefs = getSharedPreferences("presspop_settings", MODE_PRIVATE)
            val on = !prefs.getBoolean("incognito", false)
            prefs.edit().putBoolean("incognito", on).apply()
            refreshIncognitoLabel()
            Toast.makeText(
                this,
                if (on) "Incognito on: typing will not be learned."
                else "Incognito off: typing will be learned again.",
                Toast.LENGTH_SHORT
            ).show()
        }

        val wordsText = findViewById<TextView>(R.id.wordsText)
        val wordInput = findViewById<EditText>(R.id.wordInput)
        // Code 36 (Wilson, Oct 30, 2026):
        // "Is there a way to see the learned
        // words that I can remove them?"
        // Previously, no: this screen only
        // listed MANUAL words, while learned
        // words (typed at least 77 times,
        // or restored by undo) were stored
        // on-device but
        // never shown, so a learned typo like
        // "thr" could not be found to remove
        // it. Now both lists are shown, and
        // the Remove button (code 35, which
        // removes manual AND learned words)
        // works for either list: type the word
        // in the box above and tap Remove, and
        // it disappears from its list on refresh.
        fun refreshWords() {
            val manual = personal.manualWords().sorted()
            val learned = personal.learnedWords().sorted()
            val manualText = if (manual.isEmpty()) {
                "My words: none yet. Type a word above and tap Add."
            } else {
                "My words: " + manual.joinToString(", ")
            }
            val learnedText = if (learned.isEmpty()) {
                "Learned words: none yet."
            } else {
                "Learned words: " + learned.joinToString(", ")
            }
            wordsText.text = manualText + "\n" + learnedText +
                "\nTo remove a word from either list, type it above and tap Remove, " +
                "or tick words below and tap Remove selected."
            // Code 39 (Wilson, Nov 3, 2026): selectable
            // word list, so deleting no longer means
            // typing each word one at a time. Manual
            // words first, then learned words (marked
            // as such); each tick box carries the word
            // itself as its tag, so Remove selected can
            // delete it with removeWord(), which works
            // for manual and learned words alike.
            // Rebuilt on every refresh, so the list is
            // always the current one and no stale tick
            // survives an add, remove, or clear.
            val container =
                findViewById<LinearLayout>(R.id.selectWordsContainer)
            container.removeAllViews()
            val entries = manual.map { it to false } +
                learned.map { it to true }
            if (entries.isEmpty()) {
                val empty = TextView(this)
                empty.text = "No personal words to select."
                container.addView(empty)
            } else {
                for ((word, isLearned) in entries) {
                    val box = CheckBox(this)
                    box.text = if (isLearned) "$word (learned)" else word
                    box.tag = word
                    container.addView(box)
                }
            }
        }
        refreshWords()
        findViewById<Button>(R.id.addWordButton).setOnClickListener {
            val word = wordInput.text.toString()
            if (word.isBlank()) return@setOnClickListener
            personal.addManual(word)
            wordInput.text.clear()
            refreshWords()
            Toast.makeText(this, "Added to My Words.", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.removeWordButton).setOnClickListener {
            val word = wordInput.text.toString()
            if (word.isBlank()) return@setOnClickListener
            // Code 34: removeWord, not removeManual —
            // otherwise a LEARNED word (like "thr",
            // learned from typing it twice) could
            // never be removed from the app.
            personal.removeWord(word)
            wordInput.text.clear()
            refreshWords()
            Toast.makeText(this, "Removed from My Words.", Toast.LENGTH_SHORT).show()
        }
        // Code 39 (Wilson, Nov 3, 2026): bulk delete.
        // One tap, with a confirmation dialog, because
        // this wipes everything in My Words at once:
        // manual words, learned words (including
        // progress toward learning), and learned
        // next-word pairs — Wilson said yes for all
        // sections. Built-in dictionary, clipboard,
        // and settings are untouched.
        findViewById<Button>(R.id.clearAllWordsButton).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Clear all personal data?")
                .setMessage(
                    "This removes every manual word, every " +
                        "learned word (including progress toward " +
                        "learning a word), every learned " +
                        "next-word pair, what SafePop learned about " +
                        "where you tap and from your fixes, the recent " +
                        "misses list, and the private typing log. " +
                        "It cannot be undone. Back up My Words first " +
                        "if you want to keep them."
                )
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear all") { _, _ ->
                    personal.clearAllPersonal()
                    // Dec 2026: the touch model and the typing log are
                    // personal too. The keyboard drops its copy of the
                    // touch model when it sees the new reset time.
                    getSharedPreferences("presspop_settings", MODE_PRIVATE).edit()
                        .remove("touch_model")
                        .putLong("touch_model_reset", System.currentTimeMillis())
                        .apply()
                    TypingLog.clear(filesDir)
                    // Dec 17, 2026: what was learned from fixes, and the
                    // recent misses list. The keyboard reloads on change.
                    FixMemoryFiles.clear(filesDir)
                    RecentMisses.clear(filesDir)
                    // Shared exports in the cache go too.
                    java.io.File(cacheDir, "safepop-swipe-data.txt").delete()
                    java.io.File(cacheDir, "safepop-typing-log.txt").delete()
                    refreshWords()
                    refreshAllLabels()
                    Toast.makeText(
                        this, "All personal data cleared.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                .show()
        }
        // Code 39 (Wilson, Nov 3, 2026): select-and-remove.
        // Tick words in the list below My Words instead of
        // typing each one, then remove just those. Select
        // all ticks every box at once; Remove selected
        // confirms (it is destructive, though single
        // words can always be re-added or re-learned)
        // and deletes each ticked word with removeWord(),
        // so manual and learned words are both covered.
        findViewById<Button>(R.id.selectAllWordsButton).setOnClickListener {
            val container =
                findViewById<LinearLayout>(R.id.selectWordsContainer)
            for (i in 0 until container.childCount) {
                val child = container.getChildAt(i)
                if (child is CheckBox) child.isChecked = true
            }
        }
        findViewById<Button>(R.id.removeSelectedButton).setOnClickListener {
            val container =
                findViewById<LinearLayout>(R.id.selectWordsContainer)
            val selected = (0 until container.childCount)
                .mapNotNull { container.getChildAt(it) as? CheckBox }
                .filter { it.isChecked }
                .mapNotNull { it.tag as? String }
            if (selected.isEmpty()) {
                Toast.makeText(
                    this, "No words selected.",
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }
            AlertDialog.Builder(this)
                .setTitle("Remove selected words?")
                .setMessage(
                    "Remove ${selected.size} selected " +
                        "word${if (selected.size == 1) "" else "s"} " +
                        "from My Words?"
                )
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Remove") { _, _ ->
                    for (word in selected) personal.removeWord(word)
                    refreshWords()
                    Toast.makeText(
                        this,
                        "Removed ${selected.size} " +
                            "word${if (selected.size == 1) "" else "s"}.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                .show()
        }
        // Code 36 (Wilson, Oct 30, 2026):
        // "the keyboard should look into your
        // address book / phone book so that way
        // it knows people's names so that it
        // doesn't autocorrect those names."
        // One tap, on-device only: if contacts
        // permission is not yet granted, ask for
        // it (request code 2, handled in
        // onRequestPermissionsResult below);
        // if granted, read display names, split
        // them into first / last / hyphen parts,
        // and add each part as a manual personal
        // word — so a name is never autocorrected
        // and is suggested first, exactly like a
        // word added by hand in My Words. Names
        // are never sent anywhere, and any name
        // can be removed again in My Words.
        // The keyboard picks imported names up
        // next time it opens.
        findViewById<Button>(R.id.contactsButton).setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                val added = importContactNames()
                refreshWords()
                Toast.makeText(
                    this,
                    if (added > 0) "Imported $added new names from contacts."
                    else "No new names found in contacts.",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                ActivityCompat.requestPermissions(
                    this, arrayOf(Manifest.permission.READ_CONTACTS), 2
                )
            }
        }

        // Code 37 (Wilson, Oct 30, 2026): back up
        // and export My Words. Export writes one
        // JSON backup (manual words, learned counts,
        // learned word pairs — nothing else) to the
        // app cache and opens the system share sheet,
        // so the user saves it where they choose:
        // Drive, Files, email. The existing
        // FileProvider cache-path covers that file,
        // so no new permission is needed. Import
        // reads a backup back in and MERGES it —
        // see PersonalDictionary.importJson — so
        // restoring never wipes newer words.
        // This is what protects a reinstall or a
        // new device: without it, the personal
        // dictionary lived only in this app's
        // private storage and was lost on uninstall.
        findViewById<Button>(R.id.exportBackupButton).setOnClickListener {
            try {
                val file = java.io.File(cacheDir, "safepop-backup.json")
                file.writeText(personal.exportJson())
                val uri = androidx.core.content.FileProvider.getUriForFile(
                    this, "$packageName.fileprovider", file
                )
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/json"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "SafePop backup")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "Back up My Words"))
            } catch (e: Exception) {
                Toast.makeText(this, "Backup failed. Try again.", Toast.LENGTH_LONG).show()
            }
        }
        val backupLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri == null) return@registerForActivityResult
            try {
                val text = contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: ""
                val changed = personal.importJson(text)
                refreshWords()
                Toast.makeText(
                    this,
                    if (changed > 0) "Restored $changed words and word pairs. The keyboard picks them up next time it opens."
                    else "Backup read, but nothing new to restore.",
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                Toast.makeText(this, "That file is not a SafePop backup.", Toast.LENGTH_LONG).show()
            }
        }
        findViewById<Button>(R.id.importBackupButton).setOnClickListener {
            backupLauncher.launch("*/*")
        }
        setUpGuidedSetup()
        setUpTypingLog()
    }

    // Private typing log and "Export my swipe data" (Dec 2026, Wilson
    // picked the typing log, then "Start with export"). The log is off
    // until turned on; the export holds only swipe shapes and dictionary
    // words, and leaves the device only when the user shares it from the
    // Android share sheet. See TypingLog.
    private fun setUpTypingLog() {
        val settings = getSharedPreferences("presspop_settings", MODE_PRIVATE)
        val button = findViewById<Button>(R.id.typingLogButton)
        fun refresh() {
            val on = settings.getBoolean("typing_log", false)
            val (taps, swipes) = TypingLog.counts(TypingLog.lines(filesDir))
            button.text = if (on) "Private typing log: On ($taps typed, $swipes swiped words) (tap to turn off)"
                else "Private typing log: Off (tap to turn on)"
        }
        refresh()
        labelRefreshers.add { refresh() }
        button.setOnClickListener {
            val on = !settings.getBoolean("typing_log", false)
            settings.edit().putBoolean("typing_log", on).apply()
            refresh()
            Toast.makeText(
                this,
                if (on) "Typing log on. It stays on this device." else "Typing log off. What it saved stays until you clear it.",
                Toast.LENGTH_SHORT
            ).show()
        }
        findViewById<Button>(R.id.exportSwipeButton).setOnClickListener { exportSwipeData() }
        findViewById<Button>(R.id.exportTypingLogButton).setOnClickListener { exportTypingLog() }
        val misses = findViewById<Button>(R.id.recentMissesButton)
        fun refreshMisses() {
            val n = RecentMisses.list(filesDir).count { it.meant == null }
            misses.text = if (n > 0) "Recent misses ($n to check)" else "Recent misses"
        }
        refreshMisses()
        labelRefreshers.add { refreshMisses() }
        misses.setOnClickListener { showRecentMisses { refreshMisses() } }
    }

    // Recent misses (Dec 17, 2026, Wilson: "Build all 3"). Each word that
    // came out wrong, or may have, with the keyboard's other guesses;
    // tapping the word meant teaches the keyboard that swipe or those
    // keys. The keyboard reads the change the next time it opens.
    private fun showRecentMisses(onChange: () -> Unit) {
        val items = RecentMisses.list(filesDir)
        if (items.isEmpty()) {
            Toast.makeText(this, "No misses yet. Words you fix, and close calls, show up here.", Toast.LENGTH_LONG).show()
            return
        }
        val labels = items.map { m ->
            val how = if (m.kind == 's') "swiped" else "typed"
            if (m.meant != null) "${m.shown} → ${m.meant}  (fixed, $how)"
            else "${m.shown}  ($how, tap to fix)"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Recent misses")
            .setItems(labels) { _, i -> pickMeantWord(i, items[i], onChange) }
            .setNegativeButton("Close", null)
            .setNeutralButton("Clear all") { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle("Clear recent misses?")
                    .setMessage("This empties the list. What SafePop already learned from your fixes stays; Clear all personal data in My Words removes that too.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Clear") { _, _ ->
                        RecentMisses.clear(filesDir)
                        onChange()
                        Toast.makeText(this, "Recent misses cleared.", Toast.LENGTH_SHORT).show()
                    }
                    .show()
            }
            .show()
    }

    private fun pickMeantWord(index: Int, m: RecentMisses.Miss, onChange: () -> Unit) {
        val choices = (listOfNotNull(m.meant) + m.choices).distinct().filter { it != m.shown }
        val options = (choices + "Another word…" + "${m.shown} was right").toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("You swiped or typed \"${m.shown}\". Which word did you mean?")
            .setItems(options) { _, which ->
                when {
                    which < choices.size -> teachMiss(index, m, choices[which], onChange)
                    which == choices.size -> {
                        val input = EditText(this)
                        input.hint = "The word you meant"
                        AlertDialog.Builder(this)
                            .setTitle("Which word did you mean?")
                            .setView(input)
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Teach") { _, _ ->
                                teachMiss(index, m, input.text.toString().trim(), onChange)
                            }
                            .show()
                    }
                    else -> {
                        RecentMisses.resolve(filesDir, index, m.shown)
                        onChange()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun teachMiss(index: Int, m: RecentMisses.Miss, meant: String, onChange: () -> Unit) {
        val swipe = FixMemoryFiles.loadSwipe(filesDir)
        val tap = FixMemoryFiles.loadTap(filesDir)
        if (!RecentMisses.teach(m, meant, swipe, tap)) {
            Toast.makeText(
                this,
                "\"$meant\" doesn't fit that swipe or those keys, so SafePop didn't learn it.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        FixMemoryFiles.save(filesDir, FixMemoryFiles.SWIPE_FILE, swipe.toString())
        FixMemoryFiles.save(filesDir, FixMemoryFiles.TAP_FILE, tap.toString())
        RecentMisses.resolve(filesDir, index, meant)
        onChange()
        Toast.makeText(this, "Learned. That ${if (m.kind == 's') "swipe" else "typing"} now leans toward \"${meant.lowercase()}\".", Toast.LENGTH_SHORT).show()
    }

    // Export typing log (Dec 17, 2026, Wilson: "Can number two report back
    // to us and help improve our keyboard?"). One file of tapped and swiped
    // words and fixed misses, dictionary words only and shuffled, shared
    // from the Android share sheet. Nothing is sent on its own.
    private fun exportTypingLog() {
        val skip = exportSkipNames()
        val mine = personal.allPersonalWords().map { it.lowercase() }.toSet()
        val english = Dictionary.WORDS.map { it.lowercase() }.toHashSet()
        val shareable: (String) -> Boolean = { w ->
            val lw = w.lowercase()
            lw in english && Dictionary.specialCasing(lw) == null && lw !in skip && lw !in mine
        }
        val lines = TypingLog.lines(filesDir).filter { l ->
            val p = l.split('\t')
            p.firstOrNull() == "t" || p.getOrNull(3) == "en"
        }
        val fixes = RecentMisses.exportLines(RecentMisses.list(filesDir), shareable)
        val rows = TypingLog.tuningExport(lines, fixes, shareable)
        if (rows.isEmpty()) {
            val msg = if (!getSharedPreferences("presspop_settings", MODE_PRIVATE).getBoolean("typing_log", false)) {
                "Nothing to export yet. Turn on the private typing log, type for a while, then try again."
            } else {
                "Nothing to export yet. Type and swipe some words first, then try again."
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            return
        }
        val taps = rows.count { it.startsWith("t\t") }
        val swipes = rows.count { it.startsWith("s\t") }
        val fixed = rows.count { it.startsWith("f\t") }
        AlertDialog.Builder(this)
            .setTitle("Export typing log")
            .setMessage(
                "$taps typed words, $swipes swiped words and $fixed fixed misses, shuffled. " +
                    "Each has only the word and where your taps or swipe landed. Dictionary words only: " +
                    "no names, numbers, passwords, sentences, word order, times or device IDs.\n\n" +
                    "Share opens the Android share sheet; you choose where it goes."
            )
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Share") { _, _ ->
                try {
                    val file = java.io.File(cacheDir, "safepop-typing-log.txt")
                    file.writeText(TypingLog.tuningExportText(rows))
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        this, "$packageName.fileprovider", file
                    )
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, "SafePop typing log")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, "Share typing log"))
                } catch (e: Exception) {
                    Toast.makeText(this, "Export failed. Try again.", Toast.LENGTH_LONG).show()
                }
            }
            .show()
    }

    private fun exportSkipNames(): Set<String> = try {
        assets.open("export_skip_names.txt").bufferedReader().readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }.map { it.trim() }.toSet()
    } catch (e: Exception) {
        emptySet()
    }

    private fun exportSwipeData() {
        val lines = TypingLog.lines(filesDir)
        val skip = exportSkipNames()
        val mine = personal.allPersonalWords().map { it.lowercase() }.toSet()
        // English only for now: the built-in proper-English list is the
        // one the filter knows (Tagalog, Spanish and custom packs are left out).
        val english = Dictionary.WORDS.map { it.lowercase() }.toHashSet()
        val rows = TypingLog.swipeExport(lines.filter { it.split('\t').getOrNull(3) == "en" }, { w ->
            w in english && Dictionary.specialCasing(w) == null && w !in skip && w !in mine
        })
        if (rows.isEmpty()) {
            val msg = if (!getSharedPreferences("presspop_settings", MODE_PRIVATE).getBoolean("typing_log", false)) {
                "Nothing to export yet. Turn on the private typing log, swipe for a while, then try again."
            } else {
                "Nothing to export yet. Swipe some words first, then try again."
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            return
        }
        val text = TypingLog.exportText(rows)
        val preview = rows.take(5).joinToString("\n") { r ->
            val p = r.split('\t')
            "${p[0]} (${p[1]} size): ${p[3].split(' ').size} points"
        }
        AlertDialog.Builder(this)
            .setTitle("Export my swipe data")
            .setMessage(
                "${rows.size} swiped words, shuffled, with only the swipe shape, the keyboard size and the word. " +
                    "No names, numbers, sentences, word order, times or device IDs.\n\nFirst few:\n$preview\n\n" +
                    "Share opens the Android share sheet; you choose where it goes."
            )
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Share") { _, _ ->
                try {
                    val file = java.io.File(cacheDir, "safepop-swipe-data.txt")
                    file.writeText(text)
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        this, "$packageName.fileprovider", file
                    )
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, "SafePop swipe data")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, "Share swipe data"))
                } catch (e: Exception) {
                    Toast.makeText(this, "Export failed. Try again.", Toast.LENGTH_LONG).show()
                }
            }
            .show()
    }

    // First-run setup (Dec 2026, Wilson: "a better onboarding when
    // deploying the keyboard to a new user"). Shown at the top until the
    // keyboard is turned on and chosen and the user taps Done; each step
    // shows a check mark once it is done. Called from onCreate.
    private fun setUpGuidedSetup() {
        val settings = getSharedPreferences("presspop_settings", MODE_PRIVATE)
        fun pickSize(mode: String, name: String) {
            settings.edit().putString("one_handed", mode).apply()
            settings.edit().putBoolean("setup_size_picked", true).apply()
            refreshAllLabels()
            refreshSetup()
            Toast.makeText(this, "$name size chosen. It applies the next time the keyboard opens.", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.sizeDockedButton).setOnClickListener { pickSize("full", "Docked") }
        findViewById<Button>(R.id.sizeFloatingButton).setOnClickListener { pickSize("floating", "Floating") }
        findViewById<Button>(R.id.sizeMicroButton).setOnClickListener { pickSize("micro", "Micro") }

        val setupAuto = findViewById<Button>(R.id.setupAutocorrectButton)
        val setupAutoHelp = findViewById<TextView>(R.id.setupAutocorrectHelp)
        fun refreshSetupAuto() {
            val on = settings.getBoolean("autocorrect_auto", true)
            setupAuto.text = if (on) "Autocorrect: Fix clear typos (tap for suggest only)"
                else "Autocorrect: Suggest only (tap to fix clear typos)"
            setupAutoHelp.text = if (on) {
                "SafePop fixes a clear typo when you press Space. Backspace right away puts your word back."
            } else {
                "SafePop leaves your word as typed and shows the fix in the strip; tap it to use it."
            }
        }
        refreshSetupAuto()
        labelRefreshers.add { refreshSetupAuto() }
        setupAuto.setOnClickListener {
            settings.edit().putBoolean("autocorrect_auto", !settings.getBoolean("autocorrect_auto", true))
                .putBoolean("setup_autocorrect_seen", true).apply()
            refreshAllLabels()
            refreshSetup()
        }
        findViewById<Button>(R.id.finishSetupButton).setOnClickListener {
            if (!isKeyboardEnabled() || !isKeyboardChosen()) {
                Toast.makeText(this, "Finish steps 1 and 2 first, so SafePop can be used.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            settings.edit().putBoolean("setup_done", true).apply()
            refreshSetup()
        }
        findViewById<Button>(R.id.showSetupButton).setOnClickListener {
            settings.edit().putBoolean("setup_done", false).apply()
            refreshSetup()
        }
        refreshSetup()
    }

    private fun isKeyboardEnabled(): Boolean = try {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .enabledInputMethodList.any { it.packageName == packageName }
    } catch (e: Exception) {
        false
    }

    private fun isKeyboardChosen(): Boolean = try {
        Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.startsWith("$packageName/") == true
    } catch (e: Exception) {
        false
    }

    private fun refreshSetup() {
        val settings = getSharedPreferences("presspop_settings", MODE_PRIVATE)
        val enabled = isKeyboardEnabled()
        val chosen = isKeyboardChosen()
        val sizePicked = settings.getBoolean("setup_size_picked", false)
        val autoSeen = settings.getBoolean("setup_autocorrect_seen", false)
        fun mark(id: Int, done: Boolean, text: String) {
            findViewById<TextView>(id)?.text = if (done) "✓ $text" else text
        }
        mark(R.id.setupStep1, enabled, "Step 1: Turn on SafePop")
        mark(R.id.setupStep2, chosen, "Step 2: Make SafePop your keyboard")
        mark(R.id.setupStep3, sizePicked, "Step 3: Pick a size")
        mark(R.id.setupStep4, autoSeen, "Step 4: Choose how typos are fixed")
        mark(R.id.setupStep5, false, "Step 5: Try it")
        findViewById<Button>(R.id.enableButton)?.text =
            if (enabled) "SafePop is turned on" else "Open keyboard settings"
        findViewById<Button>(R.id.switchButton)?.text =
            if (chosen) "SafePop is your keyboard (tap to change)" else "Choose SafePop"
        val done = settings.getBoolean("setup_done", false) && enabled && chosen
        findViewById<View>(R.id.setupCard)?.visibility = if (done) View.GONE else View.VISIBLE
        findViewById<View>(R.id.showSetupButton)?.visibility = if (done) View.VISIBLE else View.GONE
    }

    // The keyboard picker is a dialog over this screen, so coming back
    // from it does not call onResume.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) refreshSetup()
    }

    override fun onResume() {
        super.onResume()
        refreshSetup()
        // Code 45: the Install button has to be re-checked
        // every time we come back — a download can finish
        // while the app is open, or the user can return
        // from the system installer without installing.
        refreshInstallButton()
    }

    // Code 45 (Wilson, Nov 9, 2026): show the Install
    // button only when a downloaded update is waiting
    // that is newer than the installed app; hide it
    // otherwise (nothing downloaded, or already installed).
    private fun refreshInstallButton() {
        val button = findViewById<Button>(R.id.installUpdateButton) ?: return
        val tag = UpdateChecker.downloadedUpdateTag(this)
        if (tag != null) {
            button.visibility = View.VISIBLE
            button.text = "Install update ($tag)"
        } else {
            button.visibility = View.GONE
        }
    }

    // Code 36: read contact display names and
    // add their parts as manual personal words.
    // Returns how many NEW or UPDATED names were added.
    // Code 37 (Wilson, Oct 30, 2026): imported
    // names were lowercased here, so My Words
    // showed "angel" instead of "Angel". Keep
    // the contact's own casing, with only the
    // first letter forced uppercase, and keep the
    // rest as written, so "McDonald" is not
    // mangled into "Mcdonald". Re-importing
    // replaces a stored lowercase entry with its
    // capitalized form (addManual dedups by
    // lowercase), so names already imported on
    // code 36 are fixed by tapping Import again.
    private fun importContactNames(): Int {
        return try {
            val before = personal.manualWords().toSet()
            val imported = mutableSetOf<String>()
            val cursor = contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(ContactsContract.Contacts.DISPLAY_NAME),
                null, null, null
            )
            cursor?.use {
                val nameIndex = it.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME)
                if (nameIndex < 0) return 0
                while (it.moveToNext()) {
                    val displayName = it.getString(nameIndex) ?: continue
                    for (part in displayName.split(Regex("[\\s-]+"))) {
                        val raw = part.trim()
                        if (raw.length >= 2 && raw.all { c -> c.isLetter() || c == '\'' }) {
                            val w = raw.replaceFirstChar { c ->
                                if (c.isLowerCase()) c.titlecase() else c.toString()
                            }
                            personal.addManual(w)
                            imported.add(w)
                        }
                    }
                }
            }
            imported.count { it !in before }
        } catch (e: Exception) {
            0
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 2 &&
            grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED
        ) {
            val added = importContactNames()
            Toast.makeText(
                this,
                if (added > 0) "Imported $added new names from contacts. Reopen this screen to see them in My Words."
                else "No new names found in contacts.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}
