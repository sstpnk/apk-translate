package tech.stpnk.translate

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.MediaStore
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import android.widget.ImageView
import android.widget.ArrayAdapter
import android.widget.ListView
import android.text.Editable
import android.text.TextWatcher
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity(), TextToSpeech.OnInitListener {
    private val bg = Color.rgb(16, 17, 20)
    private val card = Color.rgb(36, 36, 38)
    private val raised = Color.rgb(57, 57, 61)
    private val coral = Color.rgb(255, 101, 82)
    private val white = Color.rgb(244, 244, 246)
    private val muted = Color.rgb(170, 169, 174)
    private val executor = Executors.newSingleThreadExecutor()
    private var languages = listOf(
        "en" to "Английский", "ru" to "Русский", "de" to "Немецкий",
        "fr" to "Французский", "es" to "Испанский", "it" to "Итальянский",
        "tr" to "Турецкий", "zh" to "Китайский", "ja" to "Японский"
    )
    private lateinit var prefs: SharedPreferences
    private lateinit var body: LinearLayout
    private var page = "text"
    private var source = languages[0]
    private var target = languages[1]
    private var inputText = ""
    private var outputText = ""
    private var input: EditText? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private data class Conversation(val original: String, val translated: String, val left: Boolean, val targetCode: String)
    private val conversation = mutableListOf<Conversation>()
    private var speechSide: Boolean? = null
    private var photoBusy = false
    private var selectedPhoto: Uri? = null
    private val cameraUri = Uri.parse("content://tech.stpnk.translate.camera/capture.jpg")

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        prefs = getSharedPreferences("translate_lite", MODE_PRIVATE)
        try {
            val cached = prefs.getString("languages", null)
                ?: assets.open("languages.json").bufferedReader().use { it.readText() }
            languages = WebsiteTranslateClient.parseLanguages(cached)
        } catch (_: Exception) { }
        tts = TextToSpeech(this, this)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        draw()
        executor.execute {
            try {
                val raw = WebsiteTranslateClient.fetchLanguages()
                val updated = WebsiteTranslateClient.parseLanguages(raw)
                prefs.edit().putString("languages", raw).apply()
                runOnUiThread { languages = updated }
            } catch (_: Exception) {
                // Cached languages remain available without a network connection.
            }
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        executor.shutdown()
        super.onDestroy()
    }

    override fun onInit(status: Int) { ttsReady = status == TextToSpeech.SUCCESS }

    private fun draw() {
        val all = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(bg) }
        all.setOnApplyWindowInsetsListener { view, insets ->
            view.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            insets
        }
        all.addView(toolbar())
        val scroll = ScrollView(this)
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(20))
        }
        scroll.addView(body)
        all.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
        if (page == "dialog") all.addView(dialogControls())
        all.addView(nav())
        setContentView(all)
        all.requestApplyInsets()
        when (page) {
            "text" -> textPage()
            "saved" -> savedPage()
            "photo" -> photoPage()
            else -> dialogPage()
        }
        if (page == "dialog") scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun toolbar(): View {
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addView(label("Переводчик", 24, white, true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(MATCH, dp(56)))
        }
    }

    private fun nav(): View {
        val outer = LinearLayout(this).apply {
            setPadding(dp(12), dp(6), dp(12), dp(8))
            setBackgroundColor(bg)
        }
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(dp(5), dp(5), dp(5), dp(5))
            background = rounded(card, 26)
        }
        item(bar, "🔖", "избранное", "saved")
        item(bar, "📷", "фото", "photo")
        item(bar, "💬", "текст", "text")
        item(bar, "👥", "диалог", "dialog")
        outer.addView(bar, LinearLayout.LayoutParams(MATCH, WRAP))
        return outer
    }

    private fun item(bar: LinearLayout, icon: String, name: String, destination: String) {
        val selected = page == destination
        bar.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = rounded(if (selected) raised else card, 20)
            setOnClickListener { open(destination) }
            contentDescription = name
            addView(label(icon, 23, if (selected) white else muted).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(MATCH, dp(30)))
            addView(label(name, 12, if (selected) white else muted).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(MATCH, dp(21)))
        }, LinearLayout.LayoutParams(0, dp(58), 1f).apply { marginStart = dp(2); marginEnd = dp(2) })
    }

    private fun textPage() {
        val box = column(card, 28).apply { setPadding(dp(18), dp(12), dp(18), dp(16)) }
        val lang = LinearLayout(this).apply { gravity = Gravity.CENTER }
        lang.addView(btn(source.second.uppercase(), card, white, 16) { choose(true) }, LinearLayout.LayoutParams(0, dp(56), 1f))
        lang.addView(arrow(false).apply {
            contentDescription = "Поменять языки"
            setOnClickListener { inputText = input?.text?.toString().orEmpty(); val old = source; source = target; target = old; draw() }
        }, LinearLayout.LayoutParams(dp(62), dp(56)))
        lang.addView(btn(target.second.uppercase(), card, white, 16) { choose(false) }, LinearLayout.LayoutParams(0, dp(56), 1f))
        box.addView(lang)
        box.addView(line())
        input = EditText(this).apply {
            setText(inputText); hint = "Начните писать текст"; textSize = 29f
            setTextColor(white); setHintTextColor(Color.rgb(151,150,154)); gravity = Gravity.TOP
            background = rounded(card, 0); minLines = 5; maxLines = 8
            setPadding(0, dp(14), 0, dp(7))
        }
        box.addView(input, LinearLayout.LayoutParams(MATCH, WRAP))
        val actions = LinearLayout(this)
        actions.addView(btn("🎙 Голос", raised, white, 16) { speechSide = null; speech(source.first) }, LinearLayout.LayoutParams(0, dp(50), 1f))
        actions.addView(gap(9), LinearLayout.LayoutParams(dp(9), 1))
        actions.addView(btn("Перевести", coral, Color.WHITE, 16) { translateFromInput() }, LinearLayout.LayoutParams(0, dp(50), 1f))
        box.addView(actions)
        body.addView(box)
        if (outputText.isNotBlank()) resultBox()
    }

    private fun resultBox() {
        body.addView(gap(14))
        val box = column(card, 28).apply { setPadding(dp(18), dp(18), dp(18), dp(15)) }
        box.addView(label(outputText, 28, white))
        val row = LinearLayout(this).apply { setPadding(0, dp(14), 0, 0) }
        row.addView(btn("🔊 Оригинал", raised, white, 14) { speak(inputText, source.first) }, LinearLayout.LayoutParams(0, dp(46), 1f))
        row.addView(gap(8), LinearLayout.LayoutParams(dp(8), 1))
        row.addView(btn("🔊 Перевод", raised, white, 14) { speak(outputText, target.first) }, LinearLayout.LayoutParams(0, dp(46), 1f))
        box.addView(row)
        val resultActions = LinearLayout(this).apply { setPadding(0, dp(8), 0, 0) }
        resultActions.addView(btn("Копировать", raised, white, 14) { copy(outputText) }, LinearLayout.LayoutParams(0, dp(46), 1f))
        resultActions.addView(gap(8), LinearLayout.LayoutParams(dp(8), 1))
        resultActions.addView(btn("☆ В избранное", raised, white, 14) { save(true) }, LinearLayout.LayoutParams(0, dp(46), 1f))
        box.addView(resultActions)
        body.addView(box)
        body.addView(gap(13))
        body.addView(label("Без WebView, cookies, учётной записи и AI-перевода.", 14, muted))
    }

    private fun savedPage() {
        body.addView(label("Избранное и история", 27, white, true))
        body.addView(gap(10))
        val settings = column(card, 24).apply { setPadding(dp(18), dp(11), dp(18), dp(11)) }
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(label("История переводов", 18, white), LinearLayout.LayoutParams(0, dp(48), 1f))
        row.addView(Switch(this@MainActivity).apply {
            isChecked = prefs.getBoolean("history", false)
            setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean("history", checked).apply() }
        })
        settings.addView(row); settings.addView(label("Выключена по умолчанию: текст не хранится.", 14, muted))
        body.addView(settings); body.addView(gap(14))
        val records = records()
        if (records.isEmpty()) body.addView(label("Пока ничего не сохранено", 20, muted))
        records.forEachIndexed { index, data ->
            val entry = column(card, 24).apply { setPadding(dp(18), dp(13), dp(18), dp(12)) }
            entry.addView(label(data.optString("source"), 17, muted))
            entry.addView(label(data.optString("translation"), 23, white))
            entry.addView(btn(if (data.optBoolean("favorite")) "★  В избранном" else "☆  История", raised, white, 14) {
                data.put("favorite", !data.optBoolean("favorite")); records[index] = data; store(records); draw()
            }, LinearLayout.LayoutParams(MATCH, dp(42)))
            body.addView(entry); body.addView(gap(10))
        }
        if (records.isNotEmpty()) body.addView(btn("Очистить локальные записи", raised, white, 16) { prefs.edit().remove("records").apply(); draw() }, LinearLayout.LayoutParams(MATCH, dp(50)))
    }

    private fun photoPage() {
        body.addView(label("Перевод по фото", 25, white, true))
        body.addView(gap(14))
        selectedPhoto?.let { uri ->
            val preview = ImageView(this).apply { setImageURI(uri); scaleType = ImageView.ScaleType.FIT_CENTER; adjustViewBounds = true }
            body.addView(preview, LinearLayout.LayoutParams(MATCH, dp(240)))
            body.addView(gap(14))
        }
        body.addView(label(if (photoBusy) "Распознаём текст…" else "Выберите снимок или сфотографируйте текст", 17, muted))
        body.addView(gap(16))
        body.addView(btn("📷  Сфотографировать", coral, white, 16) {
            try {
                val capture = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                    putExtra(MediaStore.EXTRA_OUTPUT, cameraUri)
                    clipData = ClipData.newRawUri("photo", cameraUri)
                    addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivityForResult(capture, 5)
            } catch (_: Exception) { toast("Камера недоступна") }
        }.apply { isEnabled = !photoBusy }, LinearLayout.LayoutParams(MATCH, dp(54)))
        body.addView(gap(10))
        body.addView(btn("🖼  Выбрать из галереи", raised, white, 16) {
            try {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                }, 4)
            } catch (_: Exception) { toast("Галерея недоступна") }
        }.apply { isEnabled = !photoBusy }, LinearLayout.LayoutParams(MATCH, dp(54)))
        body.addView(gap(12))
        body.addView(label("Изображение отправляется Яндексу для распознавания.", 14, muted))
    }

    private fun dialogPage() {
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(label("Озвучивать автоматически", 16, white), LinearLayout.LayoutParams(0, dp(44), 1f))
        top.addView(Switch(this).apply {
            isChecked = prefs.getBoolean("dialog_speak", false)
            setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean("dialog_speak", checked).apply() }
        })
        body.addView(top); body.addView(line()); body.addView(gap(12))
        conversation.forEach { message ->
            val side = if (message.left) Gravity.START else Gravity.END
            body.addView(label(message.original, 15, muted).apply { gravity = side }, LinearLayout.LayoutParams(MATCH, WRAP))
            body.addView(gap(7))
            val row = LinearLayout(this).apply { gravity = side or Gravity.CENTER_VERTICAL }
            val bubble = label(message.translated, 23, white).apply {
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = rounded(if (message.left) Color.rgb(24, 56, 55) else Color.rgb(39, 50, 75), 18)
            }
            val sound = btn("🔊", bg, white, 19) { speak(message.translated, message.targetCode) }
            if (!message.left) row.addView(sound, LinearLayout.LayoutParams(dp(48), dp(48)))
            row.addView(bubble, LinearLayout.LayoutParams(0, WRAP, 1f))
            if (message.left) row.addView(sound, LinearLayout.LayoutParams(dp(48), dp(48)))
            body.addView(row); body.addView(gap(22))
        }
        if (conversation.isNotEmpty()) body.addView(btn("Очистить историю", card, white, 14) { conversation.clear(); draw() }, LinearLayout.LayoutParams(MATCH, dp(44)))
    }

    private fun dialogControls(): View {
        val row = LinearLayout(this).apply { setPadding(dp(18), dp(8), dp(18), dp(10)); gravity = Gravity.CENTER }
        for (left in listOf(true, false)) {
            val lang = if (left) source else target
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
            col.addView(btn("🎙", if (left) Color.rgb(24,63,62) else Color.rgb(39,50,75), white, 25) {
                speechSide = left
                speech(lang.first)
            }, LinearLayout.LayoutParams(dp(64), dp(64)))
            col.addView(gap(6))
            val languageButton = LinearLayout(this).apply {
                gravity = Gravity.CENTER
                background = rounded(card, 21)
                contentDescription = lang.second
                setOnClickListener { choose(left) }
            }
            languageButton.addView(label(lang.second, 15, white).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(0, MATCH, 1f))
            languageButton.addView(arrow(true), LinearLayout.LayoutParams(dp(26), MATCH).apply { marginEnd = dp(8) })
            col.addView(languageButton, LinearLayout.LayoutParams(MATCH, dp(42)))
            row.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(8); marginEnd = dp(8) })
        }
        return row
    }

    private fun choose(isSource: Boolean) {
        if (page == "text") inputText = input?.text?.toString().orEmpty()
        val available = languages.sortedBy { it.second.lowercase(Locale("ru")) }
        var filtered = available
        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), 0) }
        val search = EditText(this).apply { hint = "Найти язык"; setSingleLine(true) }
        val list = ListView(this)
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, filtered.map { it.second }.toMutableList())
        list.adapter = adapter
        container.addView(search, LinearLayout.LayoutParams(MATCH, WRAP))
        container.addView(list, LinearLayout.LayoutParams(MATCH, dp(420)))
        val dialog = AlertDialog.Builder(this).setTitle(if (isSource) "Исходный язык" else "Язык перевода").setView(container).setNegativeButton("Отмена", null).create()
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim().orEmpty()
                filtered = available.filter { it.second.contains(query, ignoreCase = true) || it.first.contains(query, ignoreCase = true) }
                adapter.clear(); adapter.addAll(filtered.map { it.second }); adapter.notifyDataSetChanged()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        list.setOnItemClickListener { _, _, which, _ ->
            if (isSource) source = filtered[which] else target = filtered[which]
            dialog.dismiss(); draw()
        }
        dialog.show()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
    }

    private fun translateFromInput() {
        inputText = input?.text?.toString().orEmpty()
        if (inputText.isBlank()) { toast("Введите текст для перевода"); return }
        outputText = "Переводим…"; draw()
        executor.execute {
            try {
                val result = WebsiteTranslateClient.translate(inputText, source.first, target.first)
                runOnUiThread {
                    outputText = result
                    if (prefs.getBoolean("history", false)) save(false)
                    draw()
                }
            } catch (error: Exception) {
                runOnUiThread { outputText = ""; draw(); toast(error.message ?: "Ошибка перевода") }
            }
        }
    }

    private fun speech(language: String) {
        try {
            startActivityForResult(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.forLanguageTag(language).toLanguageTag())
            }, 3)
        } catch (_: Exception) { toast("Системное распознавание речи недоступно") }
    }

    override fun onActivityResult(code: Int, result: Int, intent: Intent?) {
        super.onActivityResult(code, result, intent)
        if ((code == 4 || code == 5) && result == RESULT_OK) {
            val uri = if (code == 5) cameraUri else intent?.data
            if (uri != null) recognizePhoto(uri)
            return
        }
        if (code == 3 && result == RESULT_OK) {
            val spoken = intent?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
            if (spoken.isBlank()) return
            val side = speechSide
            speechSide = null
            if (side != null && page == "dialog") {
                translateDialogue(spoken, side)
            } else {
                inputText = spoken
                outputText = ""; page = "text"; draw(); translateFromInput()
            }
        }
    }

    private fun translateDialogue(spoken: String, left: Boolean) {
        val from = if (left) source.first else target.first
        val to = if (left) target.first else source.first
        executor.execute {
            try {
                val result = WebsiteTranslateClient.translate(spoken, from, to)
                runOnUiThread {
                    conversation.add(Conversation(spoken, result, left, to))
                    if (page == "dialog") draw()
                    if (prefs.getBoolean("dialog_speak", false)) speak(result, to)
                }
            } catch (error: Exception) {
                runOnUiThread { toast(error.message ?: "Ошибка перевода") }
            }
        }
    }

    private fun recognizePhoto(uri: Uri) {
        selectedPhoto = uri
        photoBusy = true
        draw()
        executor.execute {
            try {
                val bytes = prepareOcrImage(uri)
                val recognized = WebsiteTranslateClient.recognize(bytes, "image/jpeg")
                runOnUiThread {
                    photoBusy = false
                    inputText = recognized.first
                    source = languages.firstOrNull { it.first == recognized.second } ?: source
                    if (source.first == target.first) target = languages.first { it.first != source.first }
                    outputText = ""
                    page = "text"
                    draw()
                    translateFromInput()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    photoBusy = false
                    if (page == "photo") draw()
                    toast(error.message ?: "Не удалось распознать текст")
                }
            }
        }
    }

    private fun prepareOcrImage(uri: Uri): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            ?: throw IllegalStateException("Не удалось открыть изображение")
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IllegalArgumentException("Неподдерживаемое изображение")
        var sample = 1
        while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > 1920) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        var bitmap = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IllegalStateException("Не удалось прочитать изображение")
        var quality = 82
        repeat(6) {
            val output = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)
            if (output.size() <= 1_500_000) {
                val payload = output.toByteArray()
                bitmap.recycle()
                return payload
            }
            if (quality > 48) {
                quality -= 12
            } else {
                val smaller = Bitmap.createScaledBitmap(bitmap, (bitmap.width * 0.75f).toInt().coerceAtLeast(1), (bitmap.height * 0.75f).toInt().coerceAtLeast(1), true)
                bitmap.recycle()
                bitmap = smaller
                quality = 72
            }
        }
        bitmap.recycle()
        throw IllegalArgumentException("Не удалось уменьшить изображение для распознавания")
    }

    private fun speak(value: String, language: String) {
        if (!ttsReady) { toast("Озвучивание запускается"); return }
        val engine = tts ?: return
        val availability = engine.setLanguage(Locale.forLanguageTag(language))
        if (availability == TextToSpeech.LANG_MISSING_DATA || availability == TextToSpeech.LANG_NOT_SUPPORTED) { toast("Голос для этого языка не установлен"); return }
        engine.speak(value, TextToSpeech.QUEUE_FLUSH, null, "result")
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (page != "text") {
            open("text")
        } else {
            super.onBackPressed()
        }
    }

    private fun save(favorite: Boolean) {
        if (inputText.isBlank() || outputText.isBlank() || outputText == "Переводим…") return
        val all = records(); val item = JSONObject()
        item.put("source", inputText); item.put("translation", outputText); item.put("favorite", favorite)
        all.removeAll { it.optString("source") == inputText && it.optString("translation") == outputText }
        all.add(0, item); store(all.take(50)); if (favorite) toast("Добавлено в избранное")
    }

    private fun records(): MutableList<JSONObject> = try {
        val list = JSONArray(prefs.getString("records", "[]"))
        MutableList(list.length()) { list.getJSONObject(it) }
    } catch (_: Exception) { mutableListOf() }
    private fun store(list: List<JSONObject>) {
        val array = JSONArray(); list.forEach { array.put(it) }; prefs.edit().putString("records", array.toString()).apply()
    }
    private fun open(destination: String) { if (page == "text") inputText = input?.text?.toString().orEmpty(); input = null; page = destination; draw() }
    private fun copy(value: String) { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Перевод", value)); toast("Скопировано") }
    private fun column(color: Int, radius: Int) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(color, radius) }
    private fun label(value: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply { text=value; textSize=size.toFloat(); setTextColor(color); typeface=Typeface.create("sans", if (bold) Typeface.BOLD else Typeface.NORMAL); gravity=Gravity.CENTER_VERTICAL }
    private fun btn(value: String, color: Int, foreground: Int, size: Int, action: () -> Unit) = Button(this).apply { text=value; textSize=size.toFloat(); isAllCaps=false; setTextColor(foreground); typeface=Typeface.DEFAULT_BOLD; gravity=Gravity.CENTER; minHeight=0; minimumHeight=0; setPadding(dp(6),0,dp(6),0); background=rounded(color,22); setOnClickListener { action() } }
    private fun line() = View(this).apply { setBackgroundColor(Color.rgb(65,65,68)); layoutParams=LinearLayout.LayoutParams(MATCH, dp(1)) }
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius=dp(radius).toFloat() }
    private fun gap(height: Int) = View(this).apply { layoutParams=LinearLayout.LayoutParams(1, dp(height)) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun toast(value: String) = Toast.makeText(this, value, Toast.LENGTH_SHORT).show()
    private fun arrow(down: Boolean) = object : View(this) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = white; style = Paint.Style.STROKE; strokeWidth = dp(2).toFloat()
            strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val x = width / 2f; val y = height / 2f
            val path = Path()
            if (down) {
                path.moveTo(x - dp(5), y - dp(2)); path.lineTo(x, y + dp(3)); path.lineTo(x + dp(5), y - dp(2))
            } else {
                path.moveTo(x - dp(10), y - dp(4)); path.lineTo(x + dp(9), y - dp(4))
                path.moveTo(x + dp(5), y - dp(8)); path.lineTo(x + dp(9), y - dp(4)); path.lineTo(x + dp(5), y)
                path.moveTo(x + dp(10), y + dp(4)); path.lineTo(x - dp(9), y + dp(4))
                path.moveTo(x - dp(5), y); path.lineTo(x - dp(9), y + dp(4)); path.lineTo(x - dp(5), y + dp(8))
            }
            canvas.drawPath(path, paint)
        }
    }
    private companion object { const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT; const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT }
}

private object WebsiteTranslateClient {
    private const val endpoint = "https://translate.yandex.net/api/v1/tr.json/translate"
    // Captured from the supplied incognito HAR. No cookies, auth, AI, yu/yum, or metrics parameters are used.
    private const val routeBase64 = "aWQ9MzdhZTlhYzMuNmIwYmZiOGQuOTBmYTdjNjYuNzQ3MjJkNzQ2NTc4NzQtMS0wJnNydj10ci10ZXh0JnJlYXNvbj1wYXN0ZSZmb3JtYXQ9dGV4dCZzdHJhdGVneT0wJmRpc2FibGVfY2FjaGU9JmFqYXg9MQ=="
    private const val optionsBase64 = "NA=="
    fun fetchLanguages(): String {
        val connection = URL("https://translate.yandex.net/api/v1/tr.json/getLangs?ui=ru&srv=tr-text").openConnection() as HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 15000
        try {
            if (connection.responseCode != 200) throw IllegalStateException("Список языков недоступен")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally { connection.disconnect() }
    }
    fun parseLanguages(raw: String): List<Pair<String, String>> {
        val langs = JSONObject(raw).getJSONObject("langs")
        val keys = langs.keys()
        val result = mutableListOf<Pair<String, String>>()
        while (keys.hasNext()) {
            val code = keys.next()
            val name = langs.optString(code)
            if (name.isNotBlank()) result.add(code to name)
        }
        require(result.isNotEmpty())
        return result
    }
    fun recognize(image: ByteArray, mime: String): Pair<String, String> {
        try {
            return recognizeRequest(image, mime, null)
        } catch (error: OcrForbidden) {
            val sid = fetchSessionId() ?: throw IllegalStateException("Яндекс отклонил распознавание (HTTP 403)")
            return try {
                recognizeRequest(image, mime, sid)
            } catch (_: OcrForbidden) {
                throw IllegalStateException("Яндекс отклонил распознавание (HTTP 403)")
            }
        }
    }
    private class OcrForbidden : Exception()
    private fun fetchSessionId(): String? {
        val connection = URL("https://translate.yandex.ru/").openConnection() as HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 15000
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 Chrome/130.0.0.0 Mobile Safari/537.36")
        try {
            if (connection.responseCode != 200) return null
            val html = connection.inputStream.bufferedReader().use { it.readText() }
            return Regex("\"SID\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.get(1)
        } finally { connection.disconnect() }
    }
    private fun recognizeRequest(image: ByteArray, mime: String, sid: String?): Pair<String, String> {
        val boundary = "TranslatorBoundary"
        val url = "https://translate.yandex.net/ocr/v1.1/recognize?srv=tr-image&lang=%2A&rotate=auto" +
            if (sid == null) "" else "&sid=" + enc(sid)
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.connectTimeout = 15000
        connection.readTimeout = 45000
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary)
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("Origin", "https://translate.yandex.ru")
        connection.setRequestProperty("Referer", "https://translate.yandex.ru/")
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 Chrome/130.0.0.0 Mobile Safari/537.36")
        val safeMime = if (mime.matches(Regex("image/[a-zA-Z0-9.+-]+"))) mime else "image/jpeg"
        try {
            connection.outputStream.use { out ->
                out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"blob\"\r\nContent-Type: " + safeMime + "\r\n\r\n").toByteArray(StandardCharsets.UTF_8))
                out.write(image)
                out.write(("\r\n--" + boundary + "--\r\n").toByteArray(StandardCharsets.UTF_8))
            }
            val status = connection.responseCode
            if (status == 403) throw OcrForbidden()
            if (status !in 200..299) throw IllegalStateException("Ошибка распознавания: HTTP " + status)
            val root = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            if (root.optString("status") != "success") throw IllegalStateException("Не удалось распознать изображение")
            val data = root.getJSONObject("data")
            val blocks = data.optJSONArray("blocks") ?: JSONArray()
            val lines = mutableListOf<String>()
            for (i in 0 until blocks.length()) {
                val boxes = blocks.optJSONObject(i)?.optJSONArray("boxes") ?: continue
                for (j in 0 until boxes.length()) {
                    val text = boxes.optJSONObject(j)?.optString("text").orEmpty().trim()
                    if (text.isNotEmpty()) lines.add(text)
                }
            }
            if (lines.isEmpty()) throw IllegalStateException("На изображении не найден текст")
            return Pair(lines.joinToString("\n"), data.optString("detected_lang"))
        } finally {
            connection.disconnect()
        }
    }
    fun translate(text: String, source: String, target: String): String {
        val route = decode(routeBase64); val options = decode(optionsBase64)
        check(!route.startsWith("__HAR_")) { "Не настроен анонимный маршрут перевода" }
        val url = URL(endpoint + "?" + route + "&source_lang=" + enc(source) + "&target_lang=" + enc(target))
        val connection = url.openConnection() as HttpURLConnection
        connection.requestMethod = "POST"; connection.connectTimeout = 15000; connection.readTimeout = 15000; connection.doOutput = true
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
        connection.setRequestProperty("Origin", "https://translate.yandex.ru")
        connection.setRequestProperty("Referer", "https://translate.yandex.ru/")
        connection.setRequestProperty("User-Agent", "Translator/0.5 native Android")
        try {
            OutputStreamWriter(connection.outputStream, StandardCharsets.UTF_8).use { it.write("text=" + enc(text) + "&options=" + enc(options)) }
            val status = connection.responseCode
            val raw = (if (status in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) throw IllegalStateException("Сервер перевода вернул HTTP " + status)
            return JSONObject(raw).optJSONArray("text")?.optString(0)?.takeIf { it.isNotBlank() } ?: throw IllegalStateException("Сервер не вернул перевод")
        } finally { connection.disconnect() }
    }
    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")
    private fun decode(value: String) = String(Base64.decode(value, Base64.NO_WRAP), StandardCharsets.UTF_8)
}
