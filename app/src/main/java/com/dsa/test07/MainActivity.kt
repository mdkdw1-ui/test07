package com.dsa.test07

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : Activity() {

    private companion object {
        val BG_TOP = 0xFF0B0F1C.toInt()
        val BG_BOTTOM = 0xFF141B30.toInt()
        val SURFACE = 0xFF161D32.toInt()
        val STROKE = 0xFF283354.toInt()
        val TEXT = 0xFFF1F4FF.toInt()
        val SUB = 0xFF8E9BBB.toInt()
        val LABEL = 0xFFC9D3EE.toInt()
        val ACCENT = 0xFFA78BFA.toInt()
        val VIOLET = 0xFF7C3AED.toInt()
        val MAGENTA = 0xFFC026D3.toInt()
        val GREEN = 0xFF34D399.toInt()
        val AMBER = 0xFFFBBF24.toInt()
    }

    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var accValue: TextView
    private lateinit var ovValue: TextView
    private lateinit var runValue: TextView
    private val coordViews = HashMap<String, TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "dev" } catch (_: Exception) { "dev" }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(BG_TOP, BG_BOTTOM))
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(24f), dp(20f), dp(32f))
        }
        scroll.addView(col, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))

        // ── 헤더 ─────────────────────────────────────────────
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(textView("제2의나라", 12f, ACCENT, bold = true).apply { letterSpacing = 0.14f })
        titleCol.addView(textView("자동누르기", 24f, TEXT, bold = true).apply { setPadding(0, dp(2f), 0, 0) })
        header.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val verChip = textView("v$ver", 12f, SUB, bold = true).apply {
            typeface = Typeface.MONOSPACE
            letterSpacing = 0.04f
            gravity = Gravity.CENTER
            setPadding(dp(11f), dp(5f), dp(11f), dp(5f))
            background = shape(0xFF1B2340.toInt(), 20f, 1f, 0xFF33406A.toInt())
        }
        header.addView(verChip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        col.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // ── 상태 카드 3개 ────────────────────────────────────
        val statusRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val accV = statusPill("접근성")
        val ovV = statusPill("오버레이")
        val runV = statusPill("감지")
        accValue = accV.second; ovValue = ovV.second; runValue = runV.second
        statusRow.addView(accV.first, lp(0, dp(62f), weight = 1f))
        statusRow.addView(ovV.first, lp(0, dp(62f), left = 8f, weight = 1f))
        statusRow.addView(runV.first, lp(0, dp(62f), left = 8f, weight = 1f))
        col.addView(statusRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18f) })

        // ── 시작 버튼 (메인 액션) ─────────────────────────────
        val startBtn = makeButton("▶  시작 (화면공유)", Color.WHITE, 16.5f, pressable(0, 16f, colors = intArrayOf(VIOLET, MAGENTA), ripple = 0x55FFFFFF)) {
            @Suppress("DEPRECATION")
            startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 100)
        }
        startBtn.elevation = dp(3f).toFloat()
        col.addView(startBtn, lp(LinearLayout.LayoutParams.MATCH_PARENT, dp(56f), top = 16f))

        // ── 중지 / 위치 조정 ─────────────────────────────────
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val stopBtn = makeButton("■  중지", 0xFFFFB4C0.toInt(), 14.5f, pressable(0xFF2B1A26.toInt(), 14f, 1f, 0xFF6E3046.toInt())) {
            startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
            refreshStatus()
        }
        val adjBtn = makeButton("◎  위치 조정", 0xFFE4EAFF.toInt(), 14.5f, pressable(0xFF1D2642.toInt(), 14f, 1f, 0xFF33416B.toInt())) {
            if (CaptureService.instance == null) Toast.makeText(this, "먼저 시작하세요", Toast.LENGTH_SHORT).show()
            else startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_ADJUST))
        }
        row1.addView(stopBtn, lp(0, dp(46f), weight = 1f))
        row1.addView(adjBtn, lp(0, dp(46f), left = 8f, weight = 1f))
        col.addView(row1, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) })

        // ── 접근성 설정 / 오버레이 허용 ───────────────────────
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val accBtn = makeButton("접근성 설정", 0xFFE4EAFF.toInt(), 14f, pressable(0xFF1D2642.toInt(), 14f, 1f, 0xFF33416B.toInt())) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        val ovBtn = makeButton("오버레이 허용", 0xFFE4EAFF.toInt(), 14f, pressable(0xFF1D2642.toInt(), 14f, 1f, 0xFF33416B.toInt())) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        row2.addView(accBtn, lp(0, dp(44f), weight = 1f))
        row2.addView(ovBtn, lp(0, dp(44f), left = 8f, weight = 1f))
        col.addView(row2, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) })

        // ── 업데이트 확인 / 좌표 초기화 ───────────────────────
        val row3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val updBtn = makeButton("업데이트 확인", 0xFFA9B6D6.toInt(), 13.5f, pressable(0xFF151C30.toInt(), 14f, 1f, 0xFF283354.toInt())) {
            Updater.check(this, true)
        }
        val resetBtn = makeButton("좌표 초기화", 0xFFA9B6D6.toInt(), 13.5f, pressable(0xFF151C30.toInt(), 14f, 1f, 0xFF283354.toInt())) {
            RoiStore.resetPositions(this); reloadOverlay(); refreshCoordLabels()
            Toast.makeText(this, "기본 좌표로 초기화됨", Toast.LENGTH_SHORT).show()
        }
        row3.addView(updBtn, lp(0, dp(42f), weight = 1f))
        row3.addView(resetBtn, lp(0, dp(42f), left = 8f, weight = 1f))
        col.addView(row3, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) })

        // ── 감지 항목 카드 ────────────────────────────────────
        val roiCard = card()
        roiCard.addView(textView("감지 항목", 14.5f, TEXT, bold = true))
        RoiStore.load(this).forEach { roi ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val cb = CheckBox(this).apply {
                isChecked = roi.enabled
                gravity = Gravity.CENTER_VERTICAL
                buttonTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(ACCENT, 0xFF58658C.toInt())
                )
                setOnCheckedChangeListener { _, c -> RoiStore.setEnabled(this@MainActivity, roi.id, c) }
            }
            row.addView(cb, LinearLayout.LayoutParams(dp(36f), dp(44f)))
            row.addView(textView(roi.label, 15f, TEXT), lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, left = 4f, weight = 1f))
            val coord = textView(coordText(roi), 12.5f, SUB).apply {
                typeface = Typeface.MONOSPACE
                fontFeatureSettings = "tnum"
                gravity = Gravity.END
                isSingleLine = true
            }
            row.addView(coord, LinearLayout.LayoutParams(dp(108f), LinearLayout.LayoutParams.WRAP_CONTENT))
            coordViews[roi.id] = coord
            roiCard.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44f)))
        }
        col.addView(roiCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18f) })

        // ── 동작 설정 카드 ────────────────────────────────────
        val setCard = card()
        setCard.addView(textView("동작 설정", 14.5f, TEXT, bold = true))
        addSlider(setCard, "감지 임계치", 40, ((RoiStore.threshold(this) - 0.20f) * 100).toInt(), { "${20 + it}%" }) {
            RoiStore.setThreshold(this, 0.20f + it / 100f)
        }
        addSlider(setCard, "개별 쿨다운", 45, ((RoiStore.cooldownMs(this) - 500L) / 100L).toInt(), { String.format(Locale.US, "%.1f초", (500 + it * 100) / 1000f) }) {
            RoiStore.setCooldownMs(this, 500L + it * 100L)
        }
        addSlider(setCard, "무기 복귀 대기", 25, ((RoiStore.weaponReturnDelayMs(this) - 500L) / 100L).toInt(), { String.format(Locale.US, "%.1f초", (500 + it * 100) / 1000f) }) {
            RoiStore.setWeaponReturnDelayMs(this, 500L + it * 100L)
        }
        addSlider(setCard, "오버레이 투명도", 80, ((RoiStore.overlayAlpha(this) - 0.20f) * 100).toInt(), { "${20 + it}%" }) {
            RoiStore.setOverlayAlpha(this, 0.20f + it / 100f); reloadOverlay()
        }
        addSlider(setCard, "오버레이 크기", 65, ((RoiStore.overlayScale(this) - 0.65f) * 100).toInt(), { "${65 + it}%" }) {
            RoiStore.setOverlayScale(this, 0.65f + it / 100f); reloadOverlay()
        }
        col.addView(setCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14f) })

        // ── 로그 카드 (고정 높이) ─────────────────────────────
        val logCard = card()
        logCard.addView(textView("로그", 14.5f, TEXT, bold = true))
        logScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            background = shape(0xFF0D1324.toInt(), 12f, 1f, 0xFF1F2A47.toInt())
        }
        logView = TextView(this).apply {
            setTextColor(0xFFB8C4E0.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.2f)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            text = LogBus.lines.joinToString("\n")
        }
        logScroll.addView(logView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        logCard.addView(logScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(190f)).apply { topMargin = dp(10f) })
        col.addView(logCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14f) })

        setContentView(scroll)

        LogBus.listener = {
            runOnUiThread {
                logView.text = LogBus.lines.joinToString("\n")
                logScroll.scrollTo(0, 0)
                refreshStatus()
            }
        }
        logView.text = LogBus.lines.joinToString("\n")
        refreshStatus()
        Updater.check(this, false)
    }

    // ── helpers ──────────────────────────────────────────────

    private fun dp(v: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).roundToInt()

    private fun lp(w: Int, h: Int, left: Float = 0f, top: Float = 0f, right: Float = 0f, bottom: Float = 0f, weight: Float = 0f) =
        LinearLayout.LayoutParams(w, h).apply {
            this.weight = weight
            setMargins(dp(left), dp(top), dp(right), dp(bottom))
        }

    private fun shape(fill: Int, radiusDp: Float, strokeDp: Float = 0f, strokeColor: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(fill)
            if (strokeDp > 0f) setStroke(dp(strokeDp), strokeColor)
        }

    private fun pressable(fill: Int, radiusDp: Float, strokeDp: Float = 0f, strokeColor: Int = 0, colors: IntArray? = null, ripple: Int = 0x36FFFFFF): RippleDrawable {
        val content = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            if (colors != null) {
                this.colors = colors
                orientation = GradientDrawable.Orientation.TL_BR
            } else setColor(fill)
            if (strokeDp > 0f) setStroke(dp(strokeDp), strokeColor)
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(Color.WHITE)
        }
        return RippleDrawable(ColorStateList.valueOf(ripple), content, mask)
    }

    private fun textView(t: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView = TextView(this).apply {
        text = t
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        includeFontPadding = false
    }

    private fun makeButton(label: String, textColor: Int, textSizeSp: Float, bg: Drawable, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(textColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        includeFontPadding = false
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(8f), 0, dp(8f), 0)
        background = bg
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun statusPill(title: String): Pair<LinearLayout, TextView> {
        val value = textView("—", 15f, SUB, bold = true)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            background = shape(SURFACE, 14f, 1f, STROKE)
            addView(textView(title, 11.5f, SUB))
            addView(value, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3f) })
        }
        return box to value
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
        background = shape(SURFACE, 18f, 1f, STROKE)
    }

    private fun addSlider(cardView: LinearLayout, title: String, max: Int, init: Int, fmt: (Int) -> String, onSet: (Int) -> Unit) {
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(textView(title, 13.5f, LABEL), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val start = init.coerceIn(0, max)
        val valTv = textView(fmt(start), 13f, ACCENT, bold = true).apply {
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            fontFeatureSettings = "tnum"
            gravity = Gravity.END
            isSingleLine = true
        }
        head.addView(valTv, LinearLayout.LayoutParams(dp(74f), LinearLayout.LayoutParams.WRAP_CONTENT))
        cardView.addView(head, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12f) })
        val sb = SeekBar(this).apply {
            this.max = max
            progress = start
            progressTintList = ColorStateList.valueOf(ACCENT)
            progressBackgroundTintList = ColorStateList.valueOf(0xFF2A3556.toInt())
            thumbTintList = ColorStateList.valueOf(ACCENT)
            splitTrack = false
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    valTv.text = fmt(p)
                    onSet(p)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        cardView.addView(sb, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2f) })
    }

    private fun coordText(r: Roi): String = String.format(Locale.US, "%.3f, %.3f", r.x, r.y)

    private fun refreshCoordLabels() {
        val map = RoiStore.load(this).associateBy { it.id }
        coordViews.forEach { (id, tv) -> map[id]?.let { tv.text = coordText(it) } }
    }

    private fun reloadOverlay() {
        if (CaptureService.instance?.running == true)
            startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_RELOAD_OVERLAY))
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshCoordLabels()
    }

    private fun refreshStatus() {
        val acc = TapAccessibilityService.instance != null
        val ov = Settings.canDrawOverlays(this)
        val run = CaptureService.instance?.running == true
        accValue.text = if (acc) "켬" else "끔"
        accValue.setTextColor(if (acc) GREEN else AMBER)
        ovValue.text = if (ov) "허용" else "미허용"
        ovValue.setTextColor(if (ov) GREEN else AMBER)
        runValue.text = if (run) "감지 중" else "중지"
        runValue.setTextColor(if (run) GREEN else SUB)
    }

    override fun onDestroy() {
        LogBus.listener = null
        super.onDestroy()
    }

    @Deprecated("startActivityForResult")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 100 && resultCode == RESULT_OK && data != null) {
            startForegroundService(Intent(this, CaptureService::class.java).putExtra("code", resultCode).putExtra("data", data))
            Toast.makeText(this, "감지 시작. 게임으로 가세요", Toast.LENGTH_SHORT).show()
        } else if (requestCode == 100) {
            Toast.makeText(this, "화면공유가 거부됐습니다", Toast.LENGTH_SHORT).show()
        }
        refreshStatus()
    }
}
