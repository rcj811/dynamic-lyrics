package com.rcj.dynamiclyrics

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

/** 卡拉OK 掃色文字：progress 0~1 由左到右（換行也會接著掃）。 */
@SuppressLint("AppCompatCustomView")
class KaraokeTextView(context: Context) : TextView(context) {
    var progress = 0f
        set(v) { if (field != v) { field = v; invalidate() } }
    var highlight = Color.parseColor("#FFFFD54F")

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val layout = layout ?: return
        if (progress <= 0f) return
        var total = 0f
        for (i in 0 until layout.lineCount) total += layout.getLineWidth(i)
        var remain = total * progress
        val oldColor = paint.color
        paint.color = highlight
        canvas.save()
        canvas.translate(compoundPaddingLeft.toFloat(), extendedPaddingTop.toFloat())
        for (i in 0 until layout.lineCount) {
            if (remain <= 0f) break
            val w = layout.getLineWidth(i)
            val left = layout.getLineLeft(i)
            val take = minOf(w, remain)
            canvas.save()
            canvas.clipRect(left, layout.getLineTop(i).toFloat(), left + take, layout.getLineBottom(i).toFloat())
            layout.draw(canvas)
            canvas.restore()
            remain -= take
        }
        canvas.restore()
        paint.color = oldColor
    }
}

/** 懸浮歌詞視窗（蓋在任何 App 上面，可上下拖曳，點一下出現控制列）。 */
@SuppressLint("ClickableViewAccessibility")
class LyricsOverlay(private val context: Context) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val dp = context.resources.displayMetrics.density
    private var attached = false
    private var locked = false

    private val line = KaraokeTextView(context).apply {
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setShadowLayer(4f, 0f, 1f, Color.BLACK)
    }
    private val trans = TextView(context).apply {
        setTextColor(Color.parseColor("#DDFFFFFF"))
        gravity = Gravity.CENTER
        setShadowLayer(3f, 0f, 1f, Color.BLACK)
    }
    private val playBtn: ImageButton = button(R.drawable.ic_play) { NowPlaying.transport()?.playPause() }
    private val controls: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        visibility = View.GONE
        addView(button(R.drawable.ic_prev) { NowPlaying.transport()?.prev() })
        addView(playBtn)
        addView(button(R.drawable.ic_next) { NowPlaying.transport()?.next() })
        addView(textButton("A−") { Prefs.update { it.copy(overlayFont = (it.overlayFont - 2).coerceAtLeast(12)) } })
        addView(textButton("A+") { Prefs.update { it.copy(overlayFont = (it.overlayFont + 2).coerceAtMost(40)) } })
        addView(textButton("鎖定") {
            Prefs.update { it.copy(overlayLocked = true) }
            Toast.makeText(context, "懸浮窗已鎖定（可點穿），到通知或 App 設定解鎖", Toast.LENGTH_LONG).show()
        })
        addView(textButton("✕") {
            Prefs.update { it.copy(overlay = false) }
            Toast.makeText(context, "已關閉懸浮歌詞，可在 App 設定重新開啟", Toast.LENGTH_SHORT).show()
        })
    }
    private val root: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val p = (10 * dp).toInt()
        setPadding(p, (6 * dp).toInt(), p, (6 * dp).toInt())
        background = GradientDrawable().apply { cornerRadius = 18 * dp; setColor(Color.parseColor("#66000000")) }
        addView(line, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(trans, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(controls, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP
        y = Prefs.overlayY
    }

    private val hideControls: Runnable = Runnable { controls.visibility = View.GONE }

    init {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downY = 0f
        var startY = 0
        var moved = false
        root.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downY = e.rawY; startY = params.y; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dy = e.rawY - downY
                    if (abs(dy) > slop) moved = true
                    if (moved) {
                        params.y = (startY + dy).toInt().coerceAtLeast(0)
                        if (attached) try { wm.updateViewLayout(root, params) } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) Prefs.overlayY = params.y
                    else {
                        controls.visibility = if (controls.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                        root.removeCallbacks(hideControls)
                        if (controls.visibility == View.VISIBLE) root.postDelayed(hideControls, 5000)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun button(icon: Int, onClick: () -> Unit): ImageButton = ImageButton(context).apply {
        setImageResource(icon)
        setColorFilter(Color.WHITE)
        background = null
        val s = (40 * dp).toInt()
        layoutParams = LinearLayout.LayoutParams(s, s)
        setOnClickListener { onClick(); root.removeCallbacks(hideControls); root.postDelayed(hideControls, 5000) }
    }

    private fun textButton(text: String, onClick: () -> Unit): TextView = TextView(context).apply {
        this.text = text
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        gravity = Gravity.CENTER
        val p = (9 * dp).toInt()
        setPadding(p, p, p, p)
        setOnClickListener { onClick(); root.removeCallbacks(hideControls); root.postDelayed(hideControls, 5000) }
    }

    fun canShow() = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(context)

    fun show() {
        if (attached || !canShow()) return
        try {
            wm.addView(root, params)
            attached = true
        } catch (_: Exception) {
        }
    }

    fun hide() {
        if (!attached) return
        try { wm.removeView(root) } catch (_: Exception) {}
        attached = false
        controls.visibility = View.GONE
    }

    val isShown get() = attached

    fun apply(s: AppSettings) {
        line.setTextSize(TypedValue.COMPLEX_UNIT_SP, s.overlayFont.toFloat())
        trans.setTextSize(TypedValue.COMPLEX_UNIT_SP, s.overlayFont * 0.72f)
        if (locked != s.overlayLocked) {
            locked = s.overlayLocked
            params.flags = if (locked) params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            else params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            (root.background as? GradientDrawable)?.setColor(Color.parseColor(if (locked) "#33000000" else "#66000000"))
            controls.visibility = View.GONE
            if (attached) try { wm.updateViewLayout(root, params) } catch (_: Exception) {}
        }
    }

    fun setLines(current: String, translation: String?, progress: Float, showTrans: Boolean, playing: Boolean) {
        if (line.text.toString() != current) line.text = current
        line.progress = progress
        val t = if (showTrans) translation.orEmpty() else ""
        if (trans.text.toString() != t) trans.text = t
        trans.visibility = if (t.isEmpty()) View.GONE else View.VISIBLE
        playBtn.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
    }
}
