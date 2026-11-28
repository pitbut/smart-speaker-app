package com.pit.freqpiano

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

class MainActivity : AppCompatActivity(), PianoView.Listener {

    private lateinit var tuning: Tuning
    private val engine = AudioEngine()
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var piano: PianoView
    private lateinit var tvCurFreq: TextView
    private lateinit var tvCurNote: TextView
    private lateinit var chipsRow: LinearLayout
    private lateinit var chipsScroll: HorizontalScrollView
    private lateinit var btnRec: MaterialButton
    private lateinit var btnEdit: MaterialButton
    private lateinit var btnTone: MaterialButton
    private lateinit var btnWave: MaterialButton
    private lateinit var btnPlay: MaterialButton
    private lateinit var btnSpeed: MaterialButton
    private lateinit var btnProject: MaterialButton

    private var recordToPanel = true
    private val pressStart = HashMap<Int, Long>()
    private val pendingEvent = HashMap<Int, NoteEvent>()

    private var playing = false
    private var playIndex = -1

    private val dp by lazy { resources.displayMetrics.density }

    private var afterStorage: (() -> Unit)? = null
    private val storagePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) afterStorage?.invoke()
        else toast("Без доступа к памяти файл не сохранить")
        afterStorage = null
    }

    private var afterPermission: (() -> Unit)? = null
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) afterPermission?.invoke()
        else toast("Без доступа к микрофону запись невозможна")
        afterPermission = null
    }

    // ------------------------------------------------------------------ UI

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        tuning = Tuning(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }

        // --- панель инструментов
        val tools = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6), px(2), px(6), 0)
        }
        btnProject = btn("") { showProjectsDialog() }
        tools.addView(btnProject)
        tools.addView(btn("ƒ(n) Функция") { showFunctionDialog() })
        tools.addView(btn("♭") { shiftTranspose(-1.0) })
        btnTone = btn("") { showTransposeDialog() }
        tools.addView(btnTone)
        tools.addView(btn("♯") { shiftTranspose(1.0) })
        tools.addView(btn("🎤 Микрофон") { withMic { showMicDialog() } })
        btnEdit = btn("✎ Клавиши") { toggleEditMode() }
        tools.addView(btnEdit)
        btnWave = btn("") { showWaveDialog() }
        tools.addView(btnWave)
        tools.addView(btn("◀") { scrollKeys(-7) })
        tools.addView(btn("▶") { scrollKeys(7) })
        tools.addView(btn("－") { zoomKeys(2) })
        tools.addView(btn("＋") { zoomKeys(-2) })
        tools.addView(btn("⟲ Сброс") { showResetDialog() })
        tools.addView(btn("ⓘ") { showAboutDialog() })
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(tools)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // --- нотная панель
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6), px(2), px(6), px(4))
        }
        val cur = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = rounded(PANEL, 10)
            setPadding(px(10), px(4), px(10), px(4))
            minimumWidth = px(120)
        }
        tvCurFreq = TextView(this).apply {
            setTextColor(ACCENT); textSize = 18f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            text = "— Гц"
        }
        tvCurNote = TextView(this).apply {
            setTextColor(TEXT); textSize = 13f; gravity = Gravity.CENTER
            text = "нажмите клавишу"
        }
        cur.addView(tvCurFreq)
        cur.addView(tvCurNote)
        panel.addView(cur, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(62)))

        btnRec = btn("") { recordToPanel = !recordToPanel; updateRecButton() }
        panel.addView(btnRec)

        chipsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chipsScroll = HorizontalScrollView(this).apply {
            addView(chipsRow)
            background = rounded(PANEL_DARK, 10)
            setPadding(px(4), px(2), px(4), px(2))
        }
        panel.addView(chipsScroll, LinearLayout.LayoutParams(0, px(62), 1f).apply { marginStart = px(4); marginEnd = px(4) })

        btnPlay = btn("▶ Играть") { if (playing) stopSequence() else playSequence() }
        panel.addView(btnPlay)
        btnSpeed = btn("") { showSpeedDialog() }
        panel.addView(btnSpeed)
        panel.addView(btn("💾") { showExportDialog() })
        panel.addView(btn("🗑") { confirmClear() })
        root.addView(panel)

        // --- клавиатура
        piano = PianoView(this)
        piano.listener = this
        root.addView(piano, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)

        applyStateToUi()
        updateRecButton()
        updateEditButton()
        rebuildChips()
    }

    override fun onResume() {
        super.onResume()
        engine.start()
    }

    override fun onPause() {
        super.onPause()
        stopSequence()
        engine.stop()
        piano.clearLit()
        tuning.firstWhite = piano.firstWhite
        tuning.visibleWhite = piano.visibleWhite
        tuning.save()
    }

    /** Переносит всё состояние Tuning на экран и в синтезатор (после запуска, открытия проекта и т.п.). */
    private fun applyStateToUi() {
        engine.setSample(null, 44100, 440.0)
        tuning.loadSample()?.let { engine.setSample(it, tuning.sampleRate, tuning.sampleFreq) }
        if (tuning.waveform == Waveform.SAMPLE && !engine.hasSample()) tuning.waveform = Waveform.PIANO
        engine.waveform = tuning.waveform
        piano.visibleWhite = tuning.visibleWhite
        refreshKeys()
        piano.firstWhite = tuning.firstWhite
        updateToneButton()
        updateWaveButton()
        updateSpeedButton()
        updateProjectButton()
    }

    private fun refreshKeys() {
        piano.freqs = tuning.freqs
        piano.overridden = tuning.overrides.keys.toSet()
        piano.anchorKey = if (tuning.anchorFreq > 0) tuning.anchorKey else -1
        rebuildChips()
    }

    // ------------------------------------------------------------------ клавиши

    override fun onKeyDown(key: Int) {
        if (piano.editMode) {
            showKeyEditor(key)
            return
        }
        val f = tuning.freqOf(key)
        engine.noteOn(key, f)
        showCurrent(key, f)
        pressStart[key] = SystemClock.uptimeMillis()
        if (recordToPanel && !playing) {
            val ev = NoteEvent(key, null, 300)
            tuning.sequence.add(ev)
            pendingEvent[key] = ev
            addChip(tuning.sequence.size - 1)
            chipsScroll.post { chipsScroll.fullScroll(View.FOCUS_RIGHT) }
        }
    }

    override fun onKeyUp(key: Int) {
        if (piano.editMode) return
        engine.noteOff(key)
        val start = pressStart.remove(key) ?: return
        pendingEvent.remove(key)?.let { ev ->
            ev.durationMs = (SystemClock.uptimeMillis() - start).toInt().coerceIn(80, 5000)
        }
    }

    private fun showCurrent(key: Int, f: Double) {
        tvCurFreq.text = "${Notes.formatHz(f)} Гц"
        tvCurNote.text = if (key >= 0) "${Notes.nameWithCents(f)} · кл. ${key + 1}" else Notes.nameWithCents(f)
    }

    private fun scrollKeys(d: Int) { piano.firstWhite = piano.firstWhite + d }

    private fun zoomKeys(d: Int) { piano.visibleWhite = piano.visibleWhite + d }

    private fun toggleEditMode() {
        piano.editMode = !piano.editMode
        updateEditButton()
        if (piano.editMode) toast("Режим правки: нажмите клавишу, чтобы задать ей частоту")
    }

    private fun updateEditButton() {
        btnEdit.text = if (piano.editMode) "✎ Правка: ВКЛ" else "✎ Клавиши"
        btnEdit.setBackgroundColor(if (piano.editMode) BLUE else BTN)
    }

    private fun showKeyEditor(key: Int) {
        val byFunc = tuning.computed[key]
        val current = tuning.freqOf(key)
        val box = vbox()
        box.addView(label("По функции: ${Notes.formatHz(byFunc)} Гц (${Notes.nameWithCents(byFunc)})"))
        val input = numberField(Notes.formatHz(current), "Частота, Гц")
        val info = label("")
        fun updInfo() {
            val v = parseNum(input.text.toString())
            info.text = if (v != null && v > 0) "≈ ${Notes.nameWithCents(v)}" else "введите число > 0"
        }
        input.addTextChangedListener(watcher { updInfo() })
        updInfo()
        box.addView(input)
        box.addView(info)
        box.addView(btn("▶ Прослушать") {
            parseNum(input.text.toString())?.let { previewTone(it) }
        })
        MaterialAlertDialogBuilder(this)
            .setTitle("Клавиша ${key + 1} · ${Notes.name(current)}")
            .setView(box)
            .setPositiveButton("Сохранить") { _, _ ->
                val v = parseNum(input.text.toString())
                if (v == null || v <= 0) { toast("Неверная частота"); return@setPositiveButton }
                tuning.overrides[key] = v
                tuning.recompute(); tuning.save(); refreshKeys()
            }
            .setNeutralButton("По функции") { _, _ ->
                tuning.overrides.remove(key)
                tuning.recompute(); tuning.save(); refreshKeys()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun previewTone(f: Double) {
        engine.noteOn(PREVIEW_TAG, f)
        handler.postDelayed({ engine.noteOff(PREVIEW_TAG) }, 700)
    }

    // ------------------------------------------------------------------ функция частот

    private fun showFunctionDialog() {
        val box = vbox()

        val presetNames = listOf("— готовые строи —") + PRESETS.map { it.title }
        val spinner = Spinner(this)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, presetNames)
        box.addView(spinner)

        box.addView(label("f(n) ="))
        val exprField = EditText(this).apply {
            setText(tuning.expression)
            typeface = Typeface.MONOSPACE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setTextColor(Color.WHITE)
        }
        box.addView(exprField)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val f0Field = numberField(Notes.formatHz(tuning.f0), "f0, Гц")
        val keysField = EditText(this).apply {
            setText(tuning.keyCount.toString())
            hint = "клавиш"
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(Color.WHITE)
        }
        row.addView(label("f0 ="))
        row.addView(f0Field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(label("  клавиш:"))
        row.addView(keysField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(row)

        val useAnchor = CheckBox(this).apply {
            text = "Учитывать тон с микрофона (клавиша ${tuning.anchorKey + 1} = ${Notes.formatHz(tuning.anchorFreq)} Гц)"
            isChecked = true
            setTextColor(TEXT)
            visibility = if (tuning.anchorFreq > 0) View.VISIBLE else View.GONE
        }
        box.addView(useAnchor)
        val dropOverrides = CheckBox(this).apply {
            text = "Сбросить ручные правки клавиш (${tuning.overrides.size})"
            setTextColor(TEXT)
            visibility = if (tuning.overrides.isNotEmpty()) View.VISIBLE else View.GONE
        }
        box.addView(dropOverrides)

        val preview = label("").apply { typeface = Typeface.MONOSPACE; textSize = 12f }
        box.addView(preview)
        box.addView(label(HELP).apply { textSize = 12f; setTextColor(MUTED) })

        fun updatePreview() {
            val f0 = parseNum(f0Field.text.toString())
            val keys = keysField.text.toString().toIntOrNull()
            if (f0 == null || keys == null || keys !in 1..128) {
                preview.text = "f0 — число, клавиш — от 1 до 128"
                preview.setTextColor(ERROR); return
            }
            try {
                val fr = tuning.evaluate(exprField.text.toString(), f0, keys)
                val idx = (0 until minOf(6, keys)).toMutableList()
                if (keys > 8) { idx.add(-1); idx.add(keys - 2); idx.add(keys - 1) }
                else for (i in 6 until keys) idx.add(i)
                preview.text = "Предпросмотр (без микрофона и транспонирования):\n" + idx.joinToString("\n") { i ->
                    if (i < 0) "  …" else String.format(Locale.US, "  %3d: %10s Гц  %s", i + 1, Notes.formatHz(fr[i]), Notes.nameWithCents(fr[i]))
                }
                preview.setTextColor(TEXT)
            } catch (e: Exception) {
                preview.text = "Ошибка: ${e.message}"
                preview.setTextColor(ERROR)
            }
        }
        val w = watcher { updatePreview() }
        exprField.addTextChangedListener(w)
        f0Field.addTextChangedListener(w)
        keysField.addTextChangedListener(w)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (pos > 0) exprField.setText(PRESETS[pos - 1].expr)
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        updatePreview()

        MaterialAlertDialogBuilder(this)
            .setTitle("Функция частот клавиш")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Применить") { _, _ ->
                val f0 = parseNum(f0Field.text.toString())
                val keys = keysField.text.toString().toIntOrNull()
                val text = exprField.text.toString()
                if (f0 == null || keys == null || keys !in 1..128) { toast("Проверьте f0 и число клавиш"); return@setPositiveButton }
                try {
                    tuning.evaluate(text, f0, keys)
                } catch (e: Exception) {
                    toast("Ошибка в функции: ${e.message}"); return@setPositiveButton
                }
                tuning.expression = text
                tuning.f0 = f0
                tuning.keyCount = keys
                if (!useAnchor.isChecked || tuning.anchorKey >= keys) { tuning.anchorKey = -1; tuning.anchorFreq = 0.0 }
                if (dropOverrides.isChecked) tuning.overrides.clear()
                tuning.overrides.keys.removeAll { it >= keys }
                tuning.sequence.removeAll { it.key >= keys }
                tuning.recompute(); tuning.save(); refreshKeys()
                toast("Функция применена")
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // ------------------------------------------------------------------ сброс

    private fun showResetDialog() {
        val items = arrayOf(
            "Функция, f0 и число клавиш (12-TET от C3, 49 клавиш)",
            "Тональность (сдвиг 0)",
            "Привязка к тону с микрофона",
            "Ручные правки клавиш (${tuning.overrides.size})",
            "Тембр → пианино, удалить запись",
            "Нотная панель (${tuning.sequence.size} нот)",
            "Масштаб и прокрутка клавиатуры",
            "Скорость проигрывания (общая ×1 и у всех нот)",
        )
        val checked = booleanArrayOf(true, true, true, true, true, false, true, true)
        MaterialAlertDialogBuilder(this)
            .setTitle("Вернуть в исходное состояние")
            .setMultiChoiceItems(items, checked) { _, which, on -> checked[which] = on }
            .setPositiveButton("Сбросить") { _, _ ->
                stopSequence()
                if (checked[0]) {
                    tuning.expression = PRESETS[0].expr
                    tuning.f0 = Tuning.DEFAULT_F0
                    tuning.keyCount = Tuning.DEFAULT_KEYS
                    tuning.overrides.keys.removeAll { it >= tuning.keyCount }
                    tuning.sequence.removeAll { it.key >= tuning.keyCount }
                }
                if (checked[1]) tuning.transpose = 0.0
                if (checked[2] || tuning.anchorKey >= tuning.keyCount) { tuning.anchorKey = -1; tuning.anchorFreq = 0.0 }
                if (checked[3]) tuning.overrides.clear()
                if (checked[4]) {
                    tuning.deleteSample()
                    engine.setSample(null, 44100, 440.0)
                    tuning.waveform = Waveform.PIANO
                    engine.waveform = Waveform.PIANO
                    updateWaveButton()
                }
                if (checked[5]) tuning.sequence.clear()
                if (checked[7]) {
                    tuning.speed = 1.0; tuning.gapMs = 40
                    tuning.sequence.forEach { it.speed = 1.0 }
                    updateSpeedButton()
                }
                tuning.recompute()
                refreshKeys()
                if (checked[6]) {
                    piano.visibleWhite = Tuning.DEFAULT_VISIBLE
                    piano.firstWhite = Tuning.DEFAULT_FIRST_WHITE
                }
                tuning.firstWhite = piano.firstWhite
                tuning.visibleWhite = piano.visibleWhite
                tuning.save()
                updateToneButton()
                toast("Сброшено")
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // ------------------------------------------------------------------ тональность

    private fun shiftTranspose(d: Double) {
        tuning.transpose = ((tuning.transpose + d) * 100).roundToInt() / 100.0
        tuning.recompute(); tuning.save(); refreshKeys(); updateToneButton()
    }

    private fun updateToneButton() {
        val t = tuning.transpose
        val s = if (abs(t - t.roundToInt()) < 1e-6) t.roundToInt().toString() else String.format(Locale.US, "%.2f", t)
        btnTone.text = "Тон: ${if (t > 0) "+" else ""}$s"
    }

    private fun showTransposeDialog() {
        val box = vbox()
        box.addView(label("Сдвиг всей клавиатуры в полутонах (можно дробный: 0.5 = четверть тона, 0.01 = 1 цент). Ручные правки клавиш не сдвигаются."))
        val field = numberField(tuning.transpose.toString(), "полутона", signed = true)
        box.addView(field)
        MaterialAlertDialogBuilder(this)
            .setTitle("Тональность")
            .setView(box)
            .setPositiveButton("OK") { _, _ ->
                val v = parseNum(field.text.toString()) ?: return@setPositiveButton
                tuning.transpose = 0.0
                shiftTranspose(v)
            }
            .setNeutralButton("Сброс") { _, _ -> tuning.transpose = 0.0; shiftTranspose(0.0) }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // ------------------------------------------------------------------ тембр

    private fun updateWaveButton() { btnWave.text = "♪ ${tuning.waveform.title}" }

    private fun showWaveDialog() {
        val items = Waveform.values()
        MaterialAlertDialogBuilder(this)
            .setTitle("Тембр")
            .setSingleChoiceItems(items.map { it.title }.toTypedArray(), items.indexOf(tuning.waveform)) { d, which ->
                val w = items[which]
                if (w == Waveform.SAMPLE && !engine.hasSample()) {
                    toast("Сначала запишите звук через 🎤 Микрофон")
                } else {
                    tuning.waveform = w
                    engine.waveform = w
                    tuning.save()
                    updateWaveButton()
                    d.dismiss()
                }
            }
            .show()
    }

    // ------------------------------------------------------------------ микрофон

    private fun withMic(action: () -> Unit) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            action()
        } else {
            afterPermission = action
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun showMicDialog() {
        val recorder = MicRecorder()
        var recorded: FloatArray? = null
        var detected: PitchDetector.Result? = null

        val box = vbox()
        val status = label("Нажмите «Записать» и спойте, сыграйте или просвистите одну ровную ноту (≈2.5 сек).")
        box.addView(status)
        val level = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        box.addView(level)
        val result = TextView(this).apply {
            setTextColor(ACCENT); textSize = 20f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        }
        box.addView(result)

        box.addView(label("Записанный тон поставить на клавишу:"))
        val keySpinner = Spinner(this)
        fun keyLabels() = tuning.freqs.indices.map { i ->
            "${i + 1} · ${Notes.name(tuning.computed[i])} (сейчас ${Notes.formatHz(tuning.computed[i])} Гц)"
        }
        keySpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, keyLabels())
        if (tuning.anchorKey in tuning.freqs.indices) keySpinner.setSelection(tuning.anchorKey)
        box.addView(keySpinner)

        val asSample = CheckBox(this).apply {
            text = "Использовать записанный звук как тембр клавиш"
            setTextColor(TEXT)
        }
        box.addView(asSample)
        box.addView(label(
            "Остальные клавиши получат частоты пропорционально, с учётом функции:\n" +
                "f(n) = функция(n) × записанная / функция(выбранной клавиши)."
        ).apply { textSize = 12f; setTextColor(MUTED) })

        val btnRecord = btn("⏺ Записать") {}
        val btnListen = btn("▶ Прослушать") {
            val d = recorded ?: return@btn
            val r = detected
            val data = PitchDetector.extractSample(d, recorder.sampleRate, r?.start ?: 0)
            val base = r?.freq ?: 440.0
            // временно подставляем запись и играем её на исходной высоте
            engine.setSample(data, recorder.sampleRate, base)
            val oldWave = engine.waveform
            engine.waveform = Waveform.SAMPLE
            engine.noteOn(PREVIEW_TAG, base)
            engine.waveform = oldWave
            tuning.loadSample()?.let { engine.setSample(it, tuning.sampleRate, tuning.sampleFreq) } ?: engine.setSample(null, 44100, 440.0)
            handler.postDelayed({ engine.noteOff(PREVIEW_TAG) }, (data.size * 1000L / recorder.sampleRate))
        }.apply { isEnabled = false }
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        btnRow.addView(btnRecord)
        btnRow.addView(btnListen)
        box.addView(btnRow, 2)

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Тон с микрофона")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Применить", null)
            .setNegativeButton("Отмена", null)
            .create()

        btnRecord.setOnClickListener {
            btnRecord.isEnabled = false
            btnListen.isEnabled = false
            status.text = "Идёт запись…"
            result.text = ""
            thread {
                try {
                    val data = recorder.record(2.5) { lv -> runOnUiThread { level.progress = (lv * 100).toInt() } }
                    val r = PitchDetector.detect(data, recorder.sampleRate)
                    runOnUiThread {
                        recorded = data
                        detected = r
                        level.progress = 0
                        btnRecord.isEnabled = true
                        btnRecord.text = "⏺ Ещё раз"
                        btnListen.isEnabled = true
                        if (r == null) {
                            status.text = "Тон не распознан. Попробуйте громче и ровнее, ближе к микрофону."
                            result.text = "—"
                        } else {
                            status.text = "Готово. Выберите клавишу и нажмите «Применить»."
                            result.text = "${Notes.formatHz(r.freq)} Гц · ${Notes.nameWithCents(r.freq)}"
                            if (tuning.anchorKey !in tuning.freqs.indices) keySpinner.setSelection(nearestKey(r.freq))
                        }
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        status.text = "Ошибка записи: ${e.message}"
                        btnRecord.isEnabled = true
                    }
                }
            }
        }

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val r = detected
                val d = recorded
                if (r == null || d == null) { toast("Сначала запишите тон"); return@setOnClickListener }
                val key = keySpinner.selectedItemPosition
                tuning.anchorKey = key
                tuning.anchorFreq = r.freq
                tuning.overrides.remove(key)
                if (asSample.isChecked) {
                    val smp = PitchDetector.extractSample(d, recorder.sampleRate, r.start)
                    tuning.saveSample(smp, recorder.sampleRate, r.freq)
                    engine.setSample(smp, recorder.sampleRate, r.freq)
                    tuning.waveform = Waveform.SAMPLE
                    engine.waveform = Waveform.SAMPLE
                    updateWaveButton()
                }
                tuning.recompute(); tuning.save(); refreshKeys()
                piano.ensureVisible(key)
                showCurrent(key, tuning.freqOf(key))
                toast("Клавиша ${key + 1} = ${Notes.formatHz(r.freq)} Гц, остальные пересчитаны")
                dialog.dismiss()
            }
        }
        dialog.setOnDismissListener { recorder.cancel() }
        dialog.show()
    }

    private fun nearestKey(f: Double): Int {
        var best = 0
        var bestD = Double.MAX_VALUE
        tuning.computed.forEachIndexed { i, v ->
            if (v > 0) {
                val d = abs(ln(v / f))
                if (d < bestD) { bestD = d; best = i }
            }
        }
        return best
    }

    // ------------------------------------------------------------------ нотная панель

    private fun updateRecButton() {
        btnRec.text = if (recordToPanel) "● Запись" else "○ Запись"
        btnRec.setBackgroundColor(if (recordToPanel) RED else BTN)
    }

    private fun rebuildChips() {
        if (!::chipsRow.isInitialized) return
        chipsRow.removeAllViews()
        if (tuning.sequence.isEmpty()) {
            chipsRow.addView(label("Здесь появятся сыгранные ноты. Нажмите на ноту, чтобы изменить её.").apply { setTextColor(MUTED) })
            return
        }
        for (i in tuning.sequence.indices) addChip(i)
    }

    private fun addChip(i: Int) {
        if (chipsRow.childCount > 0 && chipsRow.getChildAt(0) !is LinearLayout) chipsRow.removeAllViews()
        val ev = tuning.sequence[i]
        val f = tuning.eventFreq(ev)
        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = rounded(if (ev.customFreq != null) CHIP_CUSTOM else CHIP, 8)
            setPadding(px(8), px(2), px(8), px(2))
            minimumWidth = px(52)
        }
        chip.addView(TextView(this).apply {
            text = Notes.shortHz(f) + if (abs(ev.speed - 1.0) > 1e-6) " ×${fmtSpeed(ev.speed)}" else ""
            setTextColor(ACCENT); textSize = 11f; gravity = Gravity.CENTER
        })
        chip.addView(TextView(this).apply {
            text = Notes.name(f); setTextColor(Color.WHITE); textSize = 15f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        })
        chip.setOnClickListener { showEventEditor(chipsRow.indexOfChild(chip)) }
        chip.setOnLongClickListener {
            val idx = chipsRow.indexOfChild(chip)
            if (idx in tuning.sequence.indices) previewTone(tuning.eventFreq(tuning.sequence[idx]))
            true
        }
        chipsRow.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
            marginEnd = px(4); topMargin = px(2); bottomMargin = px(2)
        })
    }

    private fun highlightChip(i: Int, on: Boolean) {
        val v = chipsRow.getChildAt(i) as? LinearLayout ?: return
        if (i !in tuning.sequence.indices) return
        val ev = tuning.sequence[i]
        v.background = rounded(if (on) ACCENT_DARK else if (ev.customFreq != null) CHIP_CUSTOM else CHIP, 8)
        if (on) chipsScroll.smoothScrollTo(max(0, v.left - chipsScroll.width / 3), 0)
    }

    private fun showEventEditor(i: Int) {
        if (i !in tuning.sequence.indices) return
        val ev = tuning.sequence[i]
        var key = ev.key
        val box = vbox()

        val keyLabel = label("").apply { textSize = 16f; gravity = Gravity.CENTER }
        val keyRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val freqField = numberField(ev.customFreq?.let { Notes.formatHz(it) } ?: "", "")
        fun updKey() {
            keyLabel.text = "Клавиша ${key + 1} · ${Notes.name(tuning.freqOf(key))}"
            freqField.hint = "по клавише: ${Notes.formatHz(tuning.freqOf(key))} Гц"
        }
        keyRow.addView(btn("−") { if (key > 0) { key--; updKey(); previewTone(tuning.freqOf(key)) } })
        keyRow.addView(keyLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        keyRow.addView(btn("+") { if (key < tuning.keyCount - 1) { key++; updKey(); previewTone(tuning.freqOf(key)) } })
        box.addView(keyRow)
        box.addView(label("Своя частота, Гц (пусто — брать с клавиши):"))
        box.addView(freqField)
        box.addView(label("Длительность, мс:"))
        val durField = EditText(this).apply {
            setText(ev.durationMs.toString()); inputType = InputType.TYPE_CLASS_NUMBER; setTextColor(Color.WHITE)
        }
        box.addView(durField)
        box.addView(label("Скорость этой ноты (×2 — вдвое быстрее/короче, ×0.5 — вдвое медленнее):"))
        val speedRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val noteSpeedField = numberField(fmtSpeed(ev.speed), "1")
        speedRow.addView(label("×"))
        speedRow.addView(noteSpeedField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        for (v in listOf(0.5, 1.0, 1.5, 2.0)) speedRow.addView(btn("×${fmtSpeed(v)}") { noteSpeedField.setText(fmtSpeed(v)) })
        box.addView(speedRow)
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        actions.addView(btn("▶ Прослушать") {
            previewTone(parseNum(freqField.text.toString()) ?: tuning.freqOf(key))
        })
        val dialogHolder = arrayOfNulls<AlertDialog>(1)
        actions.addView(btn("⧉ Дублировать") {
            tuning.sequence.add(i + 1, ev.copy())
            tuning.save(); rebuildChips(); dialogHolder[0]?.dismiss()
        })
        actions.addView(btn("▶ Отсюда") {
            dialogHolder[0]?.dismiss(); playSequence(i)
        })
        box.addView(actions)
        updKey()

        dialogHolder[0] = MaterialAlertDialogBuilder(this)
            .setTitle("Нота №${i + 1}")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Сохранить") { _, _ ->
                ev.key = key
                val txt = freqField.text.toString().trim()
                ev.customFreq = if (txt.isEmpty()) null else parseNum(txt)?.takeIf { it > 0 }
                ev.durationMs = (durField.text.toString().toIntOrNull() ?: ev.durationMs).coerceIn(20, 20000)
                ev.speed = (parseNum(noteSpeedField.text.toString()) ?: ev.speed).coerceIn(0.1, 10.0)
                tuning.save(); rebuildChips()
            }
            .setNeutralButton("Удалить") { _, _ ->
                tuning.sequence.removeAt(i)
                tuning.save(); rebuildChips()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun confirmClear() {
        if (tuning.sequence.isEmpty()) return
        MaterialAlertDialogBuilder(this)
            .setMessage("Очистить нотную панель (${tuning.sequence.size} нот)?")
            .setPositiveButton("Очистить") { _, _ ->
                stopSequence()
                tuning.sequence.clear(); tuning.save(); rebuildChips()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun playSequence(from: Int = 0) {
        stopSequence()
        if (tuning.sequence.isEmpty()) { toast("Нотная панель пуста"); return }
        playing = true
        btnPlay.text = "⏹ Стоп"
        playStep(from.coerceIn(0, tuning.sequence.size - 1))
    }

    private fun playStep(i: Int) {
        if (!playing) return
        if (i >= tuning.sequence.size) { stopSequence(); return }
        playIndex = i
        val ev = tuning.sequence[i]
        val f = tuning.eventFreq(ev)
        engine.noteOn(SEQ_TAG, f)
        val lit = ev.customFreq == null && ev.key in tuning.freqs.indices
        if (lit) { piano.ensureVisible(ev.key); piano.setLit(ev.key, true) }
        highlightChip(i, true)
        showCurrent(if (lit) ev.key else -1, f)
        handler.postDelayed({
            engine.noteOff(SEQ_TAG)
            if (lit) piano.setLit(ev.key, false)
            highlightChip(i, false)
            if (playing) handler.postDelayed({ playStep(i + 1) }, tuning.gapDuration().roundToLong())
        }, tuning.eventDuration(ev).roundToLong().coerceAtLeast(10))
    }

    private fun stopSequence() {
        if (!playing) return
        playing = false
        handler.removeCallbacksAndMessages(null)
        engine.noteOff(SEQ_TAG)
        engine.noteOff(PREVIEW_TAG)
        if (playIndex in tuning.sequence.indices) {
            val ev = tuning.sequence[playIndex]
            highlightChip(playIndex, false)
            if (ev.customFreq == null) piano.setLit(ev.key, false)
        }
        playIndex = -1
        btnPlay.text = "▶ Играть"
    }

    // ------------------------------------------------------------------ скорость

    private fun fmtSpeed(v: Double): String {
        val r = (v * 100).roundToInt() / 100.0
        return if (abs(r - r.roundToInt()) < 1e-9) r.roundToInt().toString() else r.toString()
    }

    private fun fmtSeconds(ms: Double) = String.format(Locale.US, "%.1f с", ms / 1000)

    private fun updateSpeedButton() { btnSpeed.text = "⏱ ×${fmtSpeed(tuning.speed)}" }

    private fun showSpeedDialog() {
        val box = vbox()
        val value = TextView(this).apply {
            setTextColor(ACCENT); textSize = 22f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        }
        val info = label("").apply { gravity = Gravity.CENTER }
        // логарифмическая шкала ×0.25 … ×4
        fun toProgress(v: Double) = ((ln(v / 0.25) / ln(16.0)) * 200).roundToInt().coerceIn(0, 200)
        fun fromProgress(p: Int) = ((0.25 * Math.pow(16.0, p / 200.0)) * 100).roundToInt() / 100.0
        fun upd() {
            value.text = "×${fmtSpeed(tuning.speed)}"
            info.text = "Вся мелодия: ${fmtSeconds(tuning.totalDurationMs())} (${tuning.sequence.size} нот)"
            updateSpeedButton()
        }
        val seek = SeekBar(this).apply {
            max = 200
            progress = toProgress(tuning.speed)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) { tuning.speed = fromProgress(p); upd() }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) { tuning.save() }
            })
        }
        box.addView(label("Общая скорость проигрывания нотной панели. Скорость отдельной ноты задаётся, если нажать на неё в панели — она умножается на общую."))
        box.addView(value)
        box.addView(seek)
        val presets = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        for (v in listOf(0.5, 0.75, 1.0, 1.5, 2.0)) presets.addView(btn("×${fmtSpeed(v)}") {
            tuning.speed = v; seek.progress = toProgress(v); upd(); tuning.save()
        })
        box.addView(HorizontalScrollView(this).apply { addView(presets) })
        box.addView(info)

        box.addView(label("Пауза между нотами, мс:"))
        val gapField = EditText(this).apply {
            setText(tuning.gapMs.toString()); inputType = InputType.TYPE_CLASS_NUMBER; setTextColor(Color.WHITE)
        }
        gapField.addTextChangedListener(watcher {
            gapField.text.toString().toIntOrNull()?.let { tuning.gapMs = it.coerceIn(0, 5000); upd() }
        })
        box.addView(gapField)
        val resetNotes = btn("Сбросить скорость у всех нот (×1)") {
            tuning.sequence.forEach { it.speed = 1.0 }
            rebuildChips(); upd(); tuning.save()
        }
        box.addView(resetNotes)
        upd()
        MaterialAlertDialogBuilder(this)
            .setTitle("Скорость")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Готово") { _, _ -> tuning.save() }
            .setOnDismissListener { tuning.save() }
            .show()
    }

    // ------------------------------------------------------------------ сохранение в MP3 / WAV

    private fun showExportDialog() {
        if (tuning.sequence.isEmpty()) { toast("Нотная панель пуста — сначала сыграйте мелодию"); return }
        val box = vbox()
        val defName = tuning.projectName.ifBlank {
            "мелодия_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        }
        box.addView(label("Имя файла:"))
        val nameField = EditText(this).apply { setText(defName); setTextColor(Color.WHITE); setSingleLine() }
        box.addView(nameField)
        val group = RadioGroup(this)
        val rMp3 = RadioButton(this).apply { text = "MP3 (128 кбит/с, маленький файл)"; setTextColor(TEXT); id = View.generateViewId() }
        val rWav = RadioButton(this).apply { text = "WAV (без сжатия, лучшее качество)"; setTextColor(TEXT); id = View.generateViewId() }
        group.addView(rMp3); group.addView(rWav)
        group.check(rMp3.id)
        box.addView(group)
        box.addView(label(
            "Инструмент: ${tuning.waveform.title} · скорость ×${fmtSpeed(tuning.speed)} · " +
                "длительность ≈ ${fmtSeconds(tuning.totalDurationMs())}\n" +
                "Файл сохранится в папку «Музыка/FreqPiano»."
        ).apply { setTextColor(MUTED); textSize = 12f })
        MaterialAlertDialogBuilder(this)
            .setTitle("Сохранить мелодию")
            .setView(box)
            .setPositiveButton("Сохранить") { _, _ ->
                val name = nameField.text.toString().trim().ifBlank { defName }.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                val mp3 = group.checkedRadioButtonId == rMp3.id
                withStorage { runExport(name, mp3) }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun withStorage(action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 29 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        ) {
            action()
        } else {
            afterStorage = action
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    private fun runExport(name: String, mp3: Boolean) {
        stopSequence()
        val notes = tuning.sequence.map { RenderNote(tuning.eventFreq(it), tuning.eventDuration(it), tuning.gapDuration()) }
        val wave = tuning.waveform
        val sample = if (wave == Waveform.SAMPLE) tuning.loadSample() else null
        val sRate = tuning.sampleRate
        val sFreq = tuning.sampleFreq

        val box = vbox()
        val status = label("Подготовка…")
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        box.addView(status); box.addView(bar)
        val progress = MaterialAlertDialogBuilder(this)
            .setTitle("Сохранение")
            .setView(box)
            .setCancelable(false)
            .show()

        thread {
            try {
                val audio = Exporter.render(notes, wave, sample, sRate, sFreq) { f ->
                    runOnUiThread { status.text = "Синтез звука…"; bar.progress = (f * 40).toInt() }
                }
                val bos = ByteArrayOutputStream()
                if (mp3) {
                    Exporter.writeMp3(audio, bos) { f ->
                        runOnUiThread { status.text = "Кодирование MP3…"; bar.progress = 40 + (f * 58).toInt() }
                    }
                } else {
                    Exporter.writeWav(audio, bos)
                }
                val fileName = name + if (mp3) ".mp3" else ".wav"
                val mime = if (mp3) "audio/mpeg" else "audio/wav"
                saveToMusic(fileName, mime, bos.toByteArray()) { uri, where ->
                    runOnUiThread {
                        progress.dismiss()
                        showSaved(uri, mime, where, audio.size.toDouble() / Exporter.SAMPLE_RATE)
                    }
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    progress.dismiss()
                    MaterialAlertDialogBuilder(this)
                        .setTitle("Не удалось сохранить")
                        .setMessage(e.message ?: e.toString())
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }
    }

    /** Записывает файл в общую папку «Музыка/FreqPiano». Вызывается из фонового потока. */
    private fun saveToMusic(fileName: String, mime: String, bytes: ByteArray, done: (Uri?, String) -> Unit) {
        val where = "Музыка/FreqPiano/$fileName"
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Audio.Media.MIME_TYPE, mime)
                put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/FreqPiano")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Не удалось создать файл в «Музыке»")
            contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                ?: throw IllegalStateException("Не удалось открыть файл для записи")
            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            done(uri, where)
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "FreqPiano")
            dir.mkdirs()
            var f = File(dir, fileName)
            var n = 1
            while (f.exists()) { f = File(dir, fileName.substringBeforeLast('.') + "_$n." + fileName.substringAfterLast('.')); n++ }
            f.writeBytes(bytes)
            MediaScannerConnection.scanFile(this, arrayOf(f.absolutePath), arrayOf(mime)) { _, uri -> done(uri, "Музыка/FreqPiano/${f.name}") }
        }
    }

    private fun showSaved(uri: Uri?, mime: String, where: String, seconds: Double) {
        val b = MaterialAlertDialogBuilder(this)
            .setTitle("Сохранено")
            .setMessage("$where\nДлительность: ${String.format(Locale.US, "%.1f", seconds)} с")
            .setPositiveButton("OK", null)
        if (uri != null) {
            b.setNeutralButton("Поделиться") { _, _ ->
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(send, "Поделиться мелодией"))
            }
            b.setNegativeButton("Открыть") { _, _ ->
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    })
                }.onFailure { toast("Нет приложения для воспроизведения") }
            }
        }
        b.show()
    }

    // ------------------------------------------------------------------ проекты

    private fun updateProjectButton() {
        btnProject.text = if (tuning.projectName.isBlank()) "📁 Проект" else "📁 ${tuning.projectName}"
    }

    private fun showProjectsDialog() {
        val box = vbox()
        val holder = arrayOfNulls<AlertDialog>(1)
        box.addView(label(
            if (tuning.projectName.isBlank()) "Текущая работа ещё не сохранена как проект."
            else "Открыт проект «${tuning.projectName}»."
        ))
        box.addView(label("Текущее состояние и так восстанавливается при следующем запуске. Проект — это именованная копия: функция, клавиши, тон с микрофона, тембр, ноты и скорость.").apply {
            setTextColor(MUTED); textSize = 12f
        })
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        if (tuning.projectName.isNotBlank()) actions.addView(btn("💾 Сохранить") {
            saveCurrentProject(tuning.projectName); holder[0]?.dismiss()
        })
        actions.addView(btn("💾 Сохранить как…") { holder[0]?.dismiss(); askProjectName() })
        actions.addView(btn("＋ Новый") {
            holder[0]?.dismiss()
            confirmDiscard("Начать новый проект?") {
                stopSequence(); tuning.newProject(); applyStateToUi(); toast("Новый проект")
            }
        })
        box.addView(HorizontalScrollView(this).apply { addView(actions) })

        val list = tuning.listProjects()
        box.addView(label(if (list.isEmpty()) "Сохранённых проектов пока нет." else "Сохранённые проекты:").apply {
            typeface = Typeface.DEFAULT_BOLD
        })
        val df = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault())
        for (pinfo in list) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(if (pinfo.name == tuning.projectName) CHIP_CUSTOM else PANEL, 8)
                setPadding(px(10), px(4), px(4), px(4))
            }
            val t = TextView(this).apply {
                text = "${pinfo.name}\n${df.format(Date(pinfo.modified))} · нот: ${pinfo.notes}"
                setTextColor(Color.WHITE); textSize = 14f
            }
            row.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(btn("Открыть") {
                holder[0]?.dismiss()
                confirmDiscard("Открыть «${pinfo.name}»?") { openProject(pinfo.name) }
            })
            row.addView(btn("🗑") {
                MaterialAlertDialogBuilder(this)
                    .setMessage("Удалить проект «${pinfo.name}»?")
                    .setPositiveButton("Удалить") { _, _ ->
                        tuning.deleteProject(pinfo.name); updateProjectButton()
                        holder[0]?.dismiss(); showProjectsDialog()
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            })
            box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(4)
            })
        }
        holder[0] = MaterialAlertDialogBuilder(this)
            .setTitle("Проекты")
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("Закрыть", null)
            .show()
    }

    /** Предупреждает, что текущая несохранённая работа будет заменена. */
    private fun confirmDiscard(question: String, action: () -> Unit) {
        val unsaved = tuning.projectName.isBlank() && tuning.sequence.isNotEmpty()
        if (!unsaved && tuning.projectName.isBlank()) { action(); return }
        MaterialAlertDialogBuilder(this)
            .setTitle(question)
            .setMessage(
                if (unsaved) "Текущая работа не сохранена как проект и будет заменена."
                else "Несохранённые изменения в «${tuning.projectName}» будут потеряны."
            )
            .setPositiveButton("Продолжить") { _, _ -> action() }
            .apply {
                if (tuning.projectName.isNotBlank()) setNeutralButton("Сохранить и продолжить") { _, _ ->
                    saveCurrentProject(tuning.projectName); action()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun askProjectName() {
        val box = vbox()
        val field = EditText(this).apply {
            setText(tuning.projectName.ifBlank { "Проект " + SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date()) })
            setTextColor(Color.WHITE); setSingleLine(); selectAll()
        }
        box.addView(field)
        MaterialAlertDialogBuilder(this)
            .setTitle("Имя проекта")
            .setView(box)
            .setPositiveButton("Сохранить") { _, _ ->
                val name = field.text.toString().trim()
                if (name.isEmpty()) { toast("Введите имя"); return@setPositiveButton }
                if (tuning.projectExists(name) && name != tuning.projectName) {
                    MaterialAlertDialogBuilder(this)
                        .setMessage("Проект «$name» уже есть. Заменить?")
                        .setPositiveButton("Заменить") { _, _ -> saveCurrentProject(name) }
                        .setNegativeButton("Отмена", null)
                        .show()
                } else saveCurrentProject(name)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun saveCurrentProject(name: String) {
        tuning.firstWhite = piano.firstWhite
        tuning.visibleWhite = piano.visibleWhite
        try {
            tuning.saveProject(name)
            updateProjectButton()
            toast("Проект «$name» сохранён")
        } catch (e: Exception) {
            toast("Ошибка сохранения: ${e.message}")
        }
    }

    private fun openProject(name: String) {
        stopSequence()
        if (tuning.loadProject(name)) {
            applyStateToUi()
            toast("Открыт проект «$name»")
        } else toast("Не удалось открыть проект — файл повреждён")
    }

    // ------------------------------------------------------------------ о приложении

    private fun showAboutDialog() {
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""
        val box = vbox()
        box.addView(label("Версия $version"))
        box.addView(label(
            "Пианино, у которого частоту каждой клавиши можно задать формулой, вручную " +
                "или по тону, записанному с микрофона. Нотная панель, скорость, сохранение в MP3, проекты."
        ))
        box.addView(label(
            "Микрофон используется только для определения высоты записанного тона. " +
                "Запись хранится на телефоне и никуда не отправляется. Приложение не собирает данные и не требует интернета."
        ).apply { setTextColor(MUTED); textSize = 12f })
        box.addView(btn("Политика конфиденциальности") { openUrl(PRIVACY_URL) })
        box.addView(label("Связь с разработчиком: $CONTACT_EMAIL"))
        box.addView(btn("✉ Написать разработчику") {
            runCatching {
                startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$CONTACT_EMAIL")).apply {
                    putExtra(Intent.EXTRA_SUBJECT, "Частотное пианино $version")
                })
            }.onFailure { toast(CONTACT_EMAIL) }
        })
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.app_name))
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("OK", null)
            .show()
    }

    private fun openUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { toast(url) }
    }

    // ------------------------------------------------------------------ helpers

    private fun px(v: Int) = (v * dp).roundToInt()

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = radiusDp * dp
    }

    private fun btn(text: String, onClick: () -> Unit) = MaterialButton(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 13f
        insetTop = 0; insetBottom = 0
        minHeight = px(40); minimumHeight = px(40)
        minWidth = px(44); minimumWidth = px(44)
        setPadding(px(10), 0, px(10), 0)
        setBackgroundColor(BTN)
        setTextColor(Color.WHITE)
        cornerRadius = px(8)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(40)).apply { marginEnd = px(4) }
    }

    private fun vbox() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(20), px(8), px(20), px(4))
        // фокус на самом контейнере: поля ввода не прокручивают диалог и не открывают клавиатуру сами
        isFocusableInTouchMode = true
        descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
    }

    private fun label(t: String) = TextView(this).apply {
        text = t; setTextColor(TEXT); textSize = 14f
        setPadding(0, px(4), 0, px(4))
    }

    private fun numberField(value: String, hintText: String, signed: Boolean = false) = EditText(this).apply {
        setText(value)
        hint = hintText
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or
            (if (signed) InputType.TYPE_NUMBER_FLAG_SIGNED else 0)
        setTextColor(Color.WHITE)
    }

    private fun parseNum(s: String): Double? = s.trim().replace(',', '.').toDoubleOrNull()?.takeIf { !it.isNaN() && !it.isInfinite() }

    private fun watcher(f: () -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable?) = f()
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    companion object {
        const val PRIVACY_URL = "https://www.robutpit.com/projects/freq-piano/privacy.html"
        const val CONTACT_EMAIL = "gtnz1071980@yandex.com"

        private const val SEQ_TAG = -100
        private const val PREVIEW_TAG = -101

        private val BG = Color.parseColor("#1E2230")
        private val PANEL = Color.parseColor("#2A2F42")
        private val PANEL_DARK = Color.parseColor("#161925")
        private val BTN = Color.parseColor("#363C54")
        private val CHIP = Color.parseColor("#3A4160")
        private val CHIP_CUSTOM = Color.parseColor("#2E5A6E")
        private val ACCENT = Color.parseColor("#FFB74D")
        private val ACCENT_DARK = Color.parseColor("#C77800")
        private val BLUE = Color.parseColor("#0288D1")
        private val RED = Color.parseColor("#B71C1C")
        private val TEXT = Color.parseColor("#DDE1EC")
        private val MUTED = Color.parseColor("#8E94A8")
        private val ERROR = Color.parseColor("#FF6E6E")

        private const val HELP = """Переменные:
  n  — номер клавиши (0, 1, 2 …)
  N  — число клавиш
  f0 — базовая частота
  k  — номер внутри октавы (n % 12)
  o  — номер октавы (n / 12, целое)
Операции: + − * / % ^ ( )
Функции: sin cos tan exp ln log2 log10 sqrt abs floor ceil round pow(a,b) min max mod(a,b) if(усл,a,b) pick(i, a0, a1, …)
Константы: pi, e

Примеры:
  f0 * 2^(n/12)        обычное пианино
  f0 * 2^(n/31)        31 нота в октаве
  f0 * (n + 1)         натуральный ряд
  f0 * 1.5^n           цепочка квинт
  432 * 2^((n-9)/12)   строй A = 432 Гц (при n=9 — ля)"""
    }
}
