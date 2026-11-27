package com.pit.freqpiano

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.SparseIntArray
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * Клавиатура пианино с произвольным числом клавиш, мультитачем и глиссандо.
 * На каждой клавише подписаны частота и ближайшая нота.
 */
class PianoView(context: Context) : View(context) {

    interface Listener {
        fun onKeyDown(key: Int)
        fun onKeyUp(key: Int)
    }

    var listener: Listener? = null

    var freqs: DoubleArray = DoubleArray(0)
        set(value) { field = value; rebuildLayout(); invalidate() }
    var overridden: Set<Int> = emptySet()
        set(value) { field = value; invalidate() }
    var anchorKey: Int = -1
        set(value) { field = value; invalidate() }
    var editMode = false
        set(value) { field = value; invalidate() }

    var firstWhite = 0
        set(value) { field = value.coerceIn(0, max(0, whiteCount - vis)); invalidate() }
    /** Сколько белых клавиш помещается на экране (желаемое значение). */
    var visibleWhite = 15
        set(value) {
            field = value.coerceIn(5, 52)
            firstWhite = firstWhite
            invalidate()
        }
    /** Фактическое число видимых белых клавиш. */
    private val vis get() = max(1, min(visibleWhite, whiteCount))

    /** Подсвеченные клавиши (нажатые пальцем или проигрываемые панелью). */
    private val lit = HashMap<Int, Int>()
    private val pointerKey = SparseIntArray()

    private var whiteIndexOfKey = IntArray(0) // для белых — их номер среди белых, для чёрных — номер белой слева
    var whiteCount = 0; private set

    private val dp = resources.displayMetrics.density
    private val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val blackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#20222B") }
    private val litWhite = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FFB74D") }
    private val litBlack = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F57C00") }
    private val editTint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#334FC3F7") }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#555A6A"); style = Paint.Style.STROKE; strokeWidth = 1.2f * dp
    }
    private val textDark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#30333F"); textAlign = Paint.Align.CENTER; textSize = 11 * dp
    }
    private val textFreq = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#7A8094"); textAlign = Paint.Align.CENTER; textSize = 9.5f * dp
    }
    private val textLight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#C8CCD8"); textAlign = Paint.Align.CENTER; textSize = 8.5f * dp
    }
    private val dotOverride = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#4FC3F7") }
    private val dotAnchor = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E91E63") }
    private val rect = RectF()

    init {
        setBackgroundColor(Color.parseColor("#14161E"))
    }

    private fun rebuildLayout() {
        val n = freqs.size
        whiteIndexOfKey = IntArray(n)
        var w = -1
        for (i in 0 until n) {
            if (!Notes.isBlack(i)) w++
            whiteIndexOfKey[i] = max(0, w)
        }
        whiteCount = w + 1
        firstWhite = firstWhite
    }

    fun setLit(key: Int, on: Boolean) {
        val c = lit[key] ?: 0
        val nc = if (on) c + 1 else max(0, c - 1)
        if (nc == 0) lit.remove(key) else lit[key] = nc
        invalidate()
    }

    fun clearLit() { lit.clear(); invalidate() }

    /** Прокрутить так, чтобы клавиша была видна. */
    fun ensureVisible(key: Int) {
        if (key !in freqs.indices) return
        val w = whiteIndexOfKey[key]
        if (w < firstWhite || w >= firstWhite + vis) firstWhite = w - vis / 2
    }

    private fun whiteWidth() = width.toFloat() / vis

    private fun keyRect(key: Int, out: RectF) {
        val ww = whiteWidth()
        val x = (whiteIndexOfKey[key] - firstWhite) * ww
        if (Notes.isBlack(key)) {
            val bw = ww * 0.62f
            out.set(x + ww - bw / 2, 0f, x + ww + bw / 2, height * 0.6f)
        } else {
            out.set(x, 0f, x + ww, height.toFloat())
        }
    }

    override fun onDraw(canvas: Canvas) {
        val n = freqs.size
        if (n == 0) return
        val ww = whiteWidth()
        val lastWhite = firstWhite + vis
        // белые
        for (k in 0 until n) {
            if (Notes.isBlack(k)) continue
            val w = whiteIndexOfKey[k]
            if (w < firstWhite || w >= lastWhite) continue
            keyRect(k, rect)
            rect.inset(1.5f * dp, 0f)
            canvas.drawRoundRect(rect, 4 * dp, 4 * dp, if (lit.containsKey(k)) litWhite else whitePaint)
            if (editMode) canvas.drawRoundRect(rect, 4 * dp, 4 * dp, editTint)
            canvas.drawRoundRect(rect, 4 * dp, 4 * dp, border)
            val cx = rect.centerX()
            canvas.drawText(Notes.name(freqs[k]), cx, height - 10 * dp, textDark)
            drawVertical(canvas, Notes.shortHz(freqs[k]), cx, height - 26 * dp, textFreq, ww)
            drawMarks(canvas, k, cx, height * 0.64f)
        }
        // чёрные поверх
        for (k in 0 until n) {
            if (!Notes.isBlack(k)) continue
            val w = whiteIndexOfKey[k]
            if (w < firstWhite - 1 || w >= lastWhite) continue
            keyRect(k, rect)
            canvas.drawRoundRect(rect, 3 * dp, 3 * dp, if (lit.containsKey(k)) litBlack else blackPaint)
            if (editMode) canvas.drawRoundRect(rect, 3 * dp, 3 * dp, editTint)
            val cx = rect.centerX()
            drawVertical(canvas, Notes.shortHz(freqs[k]), cx, rect.bottom - 8 * dp, textLight, rect.width())
            drawMarks(canvas, k, cx, rect.top + 10 * dp)
        }
    }

    private fun drawVertical(c: Canvas, text: String, cx: Float, y: Float, p: Paint, maxW: Float) {
        // если подпись не влезает по ширине — уменьшаем шрифт
        val base = p.textSize
        val w = p.measureText(text)
        if (w > maxW * 0.92f) p.textSize = base * (maxW * 0.92f / w)
        c.drawText(text, cx, y, p)
        p.textSize = base
    }

    private fun drawMarks(c: Canvas, k: Int, cx: Float, y: Float) {
        if (k in overridden) c.drawCircle(cx - 5 * dp, y, 3 * dp, dotOverride)
        if (k == anchorKey) c.drawCircle(cx + 5 * dp, y, 3 * dp, dotAnchor)
    }

    private fun keyAt(x: Float, y: Float): Int {
        val n = freqs.size
        if (n == 0 || x < 0 || x > width) return -1
        // сначала чёрные (они сверху)
        if (y < height * 0.6f) {
            for (k in 0 until n) {
                if (!Notes.isBlack(k)) continue
                keyRect(k, rect)
                if (x >= rect.left && x <= rect.right) return k
            }
        }
        val w = firstWhite + (x / whiteWidth()).toInt()
        for (k in 0 until n) if (!Notes.isBlack(k) && whiteIndexOfKey[k] == w) return k
        return -1
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                press(e.getPointerId(i), keyAt(e.getX(i), e.getY(i)))
            }
            MotionEvent.ACTION_MOVE -> {
                if (!editMode) {
                    for (i in 0 until e.pointerCount) {
                        val id = e.getPointerId(i)
                        val k = keyAt(e.getX(i), e.getY(i))
                        if (k != pointerKey.get(id, -1)) {
                            release(id)
                            press(id, k)
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> release(e.getPointerId(e.actionIndex))
            MotionEvent.ACTION_CANCEL -> {
                for (i in 0 until pointerKey.size()) {
                    val k = pointerKey.valueAt(i)
                    if (k >= 0) { setLit(k, false); listener?.onKeyUp(k) }
                }
                pointerKey.clear()
            }
        }
        return true
    }

    private fun press(id: Int, key: Int) {
        pointerKey.put(id, key)
        if (key < 0) return
        setLit(key, true)
        listener?.onKeyDown(key)
    }

    private fun release(id: Int) {
        val k = pointerKey.get(id, -1)
        pointerKey.delete(id)
        if (k < 0) return
        setLit(k, false)
        listener?.onKeyUp(k)
    }

    @Suppress("unused")
    private fun clampF(v: Float, a: Float, b: Float) = min(b, max(a, v))
}
