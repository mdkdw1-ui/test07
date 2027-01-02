package com.dsa.test07

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.Settings
import android.util.TypedValue
import android.view.*
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class CaptureService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var handler: Handler? = null
    private var thread: HandlerThread? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile var running = false
    @Volatile var paused = false
    @Volatile var adjusting = false
    @Volatile private var returnGen = 0

    private var screenW = 0; private var screenH = 0
    private var capW = 0; private var capH = 0
    private var lastFrame = 0L; private var lastLog = 0L
    private var lastUiUpdate = 0L; private var lastAnyTap = 0L
    private var pendingReturnRunnable: Runnable? = null

    private val lastTap = mutableMapOf<String, Long>()
    private val armed = mutableMapOf<String, Boolean>()
    private val confirmCount = mutableMapOf<String, Int>()
    private val metrics = linkedMapOf<String, String>()

    private var overlayBtn: LinearLayout? = null
    private var detailBox: LinearLayout? = null
    private var pauseBtn: Button? = null
    private var adjustBtn: Button? = null
    private var foldBtn: Button? = null
    private var statusTv: TextView? = null
    private var metricsTv: TextView? = null
    private val markers = mutableListOf<View>()
    private var gaugeBox: View? = null
    private var orbBox: View? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopAll(); stopSelf(); return START_NOT_STICKY }
            ACTION_ADJUST -> { toggleAdjust(); return START_STICKY }
            ACTION_RELOAD_OVERLAY -> { mainHandler.post { rebuildOverlay() }; return START_STICKY }
        }
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION") val data: Intent? = intent?.getParcelableExtra("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        stopAll(); startForegroundWithNotif(); updateScreenSize()
        projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopAll(); stopSelf() }
        }, mainHandler)

        capW = max(320, screenW / 2); capH = max(240, screenH / 2)
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        thread = HandlerThread("capture").apply { start() }
        handler = Handler(thread!!.looper)
        display = projection?.createVirtualDisplay(
            "test07", capW, capH, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, handler
        )
        running = true; paused = false; adjusting = false; instance = this
        lastAnyTap = System.currentTimeMillis()
        reader?.setOnImageAvailableListener({ r -> onFrame(r) }, handler)
        showOverlayButton()
        LogBus.add("감지 시작 ${screenW}x$screenH")
        return START_STICKY
    }

    private fun startForegroundWithNotif() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("cap", "자동누르기", NotificationManager.IMPORTANCE_LOW)
        )
        val notif = NotificationCompat.Builder(this, "cap")
            .setContentTitle("자동누르기 감지 중").setSmallIcon(android.R.drawable.ic_media_play).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(1, notif)
    }

    private fun updateScreenSize(): Boolean {
        val wm = getSystemService(WindowManager::class.java)
        val (bw, bh) = if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds; b.width() to b.height()
        } else {
            val pt = Point(); @Suppress("DEPRECATION") wm.defaultDisplay.getRealSize(pt); pt.x to pt.y
        }
        val changed = bw != screenW || bh != screenH
        screenW = bw; screenH = bh
        return changed
    }

    private fun recreateCaptureIfNeeded() {
        val newW = max(320, screenW / 2); val newH = max(240, screenH / 2)
        if (!running || (newW == capW && newH == capH)) return
        try {
            val old = reader; old?.setOnImageAvailableListener(null, null)
            val nr = ImageReader.newInstance(newW, newH, PixelFormat.RGBA_8888, 2)
            display?.resize(newW, newH, resources.displayMetrics.densityDpi)
            display?.surface = nr.surface
            nr.setOnImageAvailableListener({ r -> onFrame(r) }, handler)
            reader = nr; capW = newW; capH = newH; old?.close()
            LogBus.add("회전 감지 → 캡처 ${capW}x$capH")
        } catch (e: Exception) { LogBus.add("캡처 재조정 실패: ${e.message}") }
    }

    private fun onFrame(r: ImageReader) {
        val image = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try {
            val now = System.currentTimeMillis()
            if (!running || paused || adjusting || now - lastFrame < 250L) return
            if (updateScreenSize()) {
                mainHandler.post { recreateCaptureIfNeeded(); rebuildOverlay() }
                return
            }
            val w = image.width; val h = image.height
            if (abs(w - capW) > 4 || abs(h - capH) > 4) return
            lastFrame = now

            val plane = image.planes[0]
            val buf = plane.buffer; val rowStride = plane.rowStride; val pixStride = plane.pixelStride; val cap = buf.capacity()
            val threshold = RoiStore.threshold(this)
            val cooldown = RoiStore.cooldownMs(this)
            val rois = RoiStore.load(this)
            var weaponTapped = false
            metrics.clear()

            for (roi in rois) {
                if (!roi.enabled) { confirmCount[roi.id] = 0; armed[roi.id] = true; continue }
                val ratio: Float; val isActive: Boolean; val isReset: Boolean
                var headBlueRatio = 0f; var lR = 0f; var rR = 0f
                var purpleBanned = false; var purpleCool = false
                val isPurple = !roi.head && !roi.weapon

                if (roi.head) {
                    var gt = 0; var gf = 0; var glt = 0; var glf = 0; var grt = 0; var grf = 0
                    val x0 = max(0, ((roi.x + RoiStore.GAUGE_DX_START) * w).toInt())
                    val x1 = min(w - 1, ((roi.x + RoiStore.GAUGE_DX_END) * w).toInt())
                    val y0 = max(0, ((roi.y + RoiStore.GAUGE_DY - GAUGE_CORE_HALF_H) * h).toInt())
                    val y1 = min(h - 1, ((roi.y + RoiStore.GAUGE_DY + GAUGE_CORE_HALF_H) * h).toInt())
                    val segW = max(1, (x1 - x0) / 4)
                    val leftEdge = x0 + segW; val rightEdge = x1 - segW
                    var gx = x0
                    while (gx <= x1) {
                        var gy = y0
                        while (gy <= y1) {
                            val i = gy * rowStride + gx * pixStride
                            if (i >= 0 && i + 2 < cap) {
                                val rd = buf.get(i).toInt() and 0xFF
                                val gr = buf.get(i + 1).toInt() and 0xFF
                                val bl = buf.get(i + 2).toInt() and 0xFF
                                val fill = (bl > 115 && gr > 95 && bl > rd + 25) || (rd > 175 && gr > 215 && bl > 215)
                                gt++; if (fill) gf++
                                if (gx <= leftEdge) { glt++; if (fill) glf++ }
                                if (gx >= rightEdge) { grt++; if (fill) grf++ }
                            }
                            gy++
                        }
                        gx += 2
                    }
                    val cx = (roi.x * w).toInt(); val cy = (roi.y * h).toInt()
                    val rad = max(12, (min(w, h) * 0.045f).toInt()); val rad2 = rad * rad
                    var ht = 0; var hb = 0
                    var yy = max(0, cy - rad); val yyEnd = min(h - 1, cy + rad)
                    while (yy <= yyEnd) {
                        val dy = yy - cy; val dy2 = dy * dy
                        var xx = max(0, cx - rad); val xxEnd = min(w - 1, cx + rad)
                        while (xx <= xxEnd) {
                            val dx = xx - cx
                            if (dx * dx + dy2 <= rad2) {
                                val i = yy * rowStride + xx * pixStride
                                if (i >= 0 && i + 2 < cap) {
                                    val rd = buf.get(i).toInt() and 0xFF
                                    val gr = buf.get(i + 1).toInt() and 0xFF
                                    val bl = buf.get(i + 2).toInt() and 0xFF
                                    ht++; if (bl > 115 && gr > 95 && bl > rd + 25) hb++
                                }
                            }
                            xx += 2
                        }
                        yy += 2
                    }
                    if (gt == 0 || ht == 0) continue
                    ratio = gf.toFloat() / gt
                    lR = if (glt > 0) glf.toFloat() / glt else 0f
                    rR = if (grt > 0) grf.toFloat() / grt else 0f
                    headBlueRatio = hb.toFloat() / ht
                    isActive = ratio >= 0.96f && lR >= 0.95f && rR >= 0.95f && headBlueRatio >= 0.40f
                    isReset = ratio <= 0.20f || (ratio <= 0.40f && headBlueRatio <= 0.25f)
                } else if (isPurple) {
                    // 1) 위쪽 순수 분홍 halo만 측정 (흰빛/데미지 숫자 오탐 제거)
                    val x0 = max(0, ((roi.x - ORB_HALF_W) * w).toInt())
                    val x1 = min(w - 1, ((roi.x + ORB_HALF_W) * w).toInt())
                    val y0 = max(0, ((roi.y + ORB_DY_TOP) * h).toInt())
                    val y1 = min(h - 1, ((roi.y + ORB_DY_BOT) * h).toInt())
                    var ot = 0; var op = 0
                    var yy = y0
                    while (yy <= y1) {
                        var xx = x0
                        while (xx <= x1) {
                            val i = yy * rowStride + xx * pixStride
                            if (i >= 0 && i + 2 < cap) {
                                val rd = buf.get(i).toInt() and 0xFF
                                val gr = buf.get(i + 1).toInt() and 0xFF
                                val bl = buf.get(i + 2).toInt() and 0xFF
                                ot++
                                if (rd > 150 && bl > 120 && rd > gr + 20 && bl > gr + 10) op++
                            }
                            xx++
                        }
                        yy++
                    }
                    // 2) 가운데 빨간 금지(⊘) 및 쿨타임 어두움(31분 등) 동시 검사
                    val cx = (roi.x * w).toInt(); val cy = (roi.y * h).toInt()
                    val rad = max(10, (min(w, h) * 0.030f).toInt()); val rad2 = rad * rad
                    var bt = 0; var br = 0; var bp = 0; var bd = 0
                    var by = max(0, cy - rad); val byEnd = min(h - 1, cy + rad)
                    while (by <= byEnd) {
                        val dy = by - cy; val dy2 = dy * dy
                        var bx = max(0, cx - rad); val bxEnd = min(w - 1, cx + rad)
                        while (bx <= bxEnd) {
                            val dx = bx - cx
                            if (dx * dx + dy2 <= rad2) {
                                val i = by * rowStride + bx * pixStride
                                if (i >= 0 && i + 2 < cap) {
                                    val rd = buf.get(i).toInt() and 0xFF
                                    val gr = buf.get(i + 1).toInt() and 0xFF
                                    val bl = buf.get(i + 2).toInt() and 0xFF
                                    bt++
                                    if (rd > 145 && gr < 110 && bl < 115 && rd - gr > 75 && rd - bl > 65) br++
                                    if (rd > 170 && bl > 150 && rd > gr + 25 && bl > gr + 15) bp++
                                    if (rd + gr + bl < 315) bd++
                                }
                            }
                            bx++
                        }
                        by++
                    }
                    if (ot == 0 || bt == 0) continue
                    ratio = op.toFloat() / ot
                    purpleBanned = br.toFloat() / bt >= 0.08f
                    purpleCool = !purpleBanned && (bp.toFloat() / bt < 0.25f || bd.toFloat() / bt > 0.10f)
                    isActive = !purpleBanned && !purpleCool && ratio >= 0.35f
                    isReset = purpleBanned || purpleCool || ratio <= 0.18f
                } else {
                    val cx = (roi.x * w).toInt(); val cy = (roi.y * h).toInt()
                    val outerR = max(13, (min(w, h) * 0.040f).toInt())
                    val innerR = (outerR * 0.50f).toInt()
                    var tot = 0; var hi = 0
                    var yy = max(0, cy - outerR); val yyEnd = min(h - 1, cy + outerR)
                    while (yy <= yyEnd) {
                        val dy = abs(yy - cy)
                        var xx = max(0, cx - outerR); val xxEnd = min(w - 1, cx + outerR)
                        while (xx <= xxEnd) {
                            if (abs(xx - cx) + dy in innerR..outerR) {
                                val i = yy * rowStride + xx * pixStride
                                if (i >= 0 && i + 2 < cap) {
                                    val rd = buf.get(i).toInt() and 0xFF
                                    val gr = buf.get(i + 1).toInt() and 0xFF
                                    val bl = buf.get(i + 2).toInt() and 0xFF
                                    tot++; if (rd + gr + bl >= 600) hi++
                                }
                            }
                            xx += 2
                        }
                        yy += 2
                    }
                    if (tot == 0) continue
                    ratio = hi.toFloat() / tot
                    val onTh = max(0.22f, threshold)
                    isActive = ratio >= onTh
                    isReset = ratio <= max(0.10f, onTh * 0.5f)
                }

                val isArmed = armed[roi.id] ?: true
                if (isActive) confirmCount[roi.id] = (confirmCount[roi.id] ?: 0) + 1
                else if (isReset) { confirmCount[roi.id] = 0; armed[roi.id] = true }
                else confirmCount[roi.id] = 0

                val pct = (ratio * 100).toInt()
                val dot = if (isActive) "●" else if (!(armed[roi.id] ?: true)) "·" else ""
                metrics[roi.id] = when {
                    roi.head -> "${roi.shortLabel}$pct/${(headBlueRatio * 100).toInt()}%$dot"
                    isPurple -> "${roi.shortLabel}${pct}%${if (purpleBanned) "⊘" else if (purpleCool) "쿨" else dot}"
                    else -> "${roi.shortLabel}${pct}%$dot"
                }

                val last = lastTap[roi.id] ?: 0L
                val cd = if (roi.head) max(cooldown, 4000L) else cooldown
                val needFrames = if (roi.head) 3 else 2
                val headRetry = roi.head && ratio >= 0.98f && lR >= 0.98f && rR >= 0.98f && headBlueRatio >= 0.45f && now - last >= 30000L
                val purpleRetry = isPurple && !purpleBanned && !purpleCool && ratio >= 0.42f && now - last >= 4500L
                val blocked = roi.weapon && pendingReturnRunnable != null

                if ((isArmed || headRetry || purpleRetry) && (confirmCount[roi.id] ?: 0) >= needFrames &&
                    now - last >= cd && now - lastAnyTap >= 400L && !(roi.weapon && weaponTapped) && !blocked
                ) {
                    val tag = if (purpleRetry && !isArmed) "(재시도)" else if (headRetry && !isArmed) "(재확인)" else ""
                    armed[roi.id] = false; confirmCount[roi.id] = 0; lastTap[roi.id] = now; lastAnyTap = now
                    if (roi.weapon) weaponTapped = true
                    val tx = roi.x * screenW; val ty = roi.y * screenH; val ret = roi.returnToLeft
                    mainHandler.post {
                        val svc = TapAccessibilityService.instance
                        if (svc == null) LogBus.add("${roi.label} 감지(접근성 꺼짐)")
                        else {
                            // 팝업 방지를 위해 분홍 포함 모든 버튼은 짧은 탭 사용
                            svc.tap(tx, ty); LogBus.add("${roi.label} 눌림$tag ($pct%)")
                            if (ret) scheduleReturnToLeft(rois)
                        }
                    }
                }
            }

            // 60초 동안 아무 탭이 없으면 빈 배경을 1회 탭하여 화면 보호기 방지
            if (lastAnyTap > 0L && now - lastAnyTap >= KEEP_ALIVE_MS) {
                lastAnyTap = now
                val kx = screenW * KEEP_ALIVE_X; val ky = screenH * KEEP_ALIVE_Y
                mainHandler.post {
                    val svc = TapAccessibilityService.instance
                    if (svc != null) { svc.tap(kx, ky); LogBus.add("화면유지 탭 (60초)") }
                }
            }

            if (now - lastUiUpdate >= 450L) {
                lastUiUpdate = now
                val v = metrics.values.toList()
                val text = if (v.size > 3) v.take(3).joinToString("  ") + "\n" + v.drop(3).joinToString("  ") else v.joinToString("  ")
                mainHandler.post { metricsTv?.text = text }
            }
            if (now - lastLog >= 2500L) {
                lastLog = now
                val s = metrics.values.joinToString(" ")
                mainHandler.post { LogBus.add("측정: $s") }
            }
        } finally { image.close() }
    }

    private fun scheduleReturnToLeft(rois: List<Roi>) {
        val left = rois.firstOrNull { it.id == "weapon_left" } ?: return
        val delay = RoiStore.weaponReturnDelayMs(this)
        val gen = ++returnGen
        pendingReturnRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            pendingReturnRunnable = null
            if (gen != returnGen || !running || paused || adjusting) return@Runnable
            val svc = TapAccessibilityService.instance
            val now = System.currentTimeMillis()
            lastTap[left.id] = now; lastAnyTap = now
            if (svc == null) LogBus.add("무기왼쪽 복귀 실패(접근성 꺼짐)")
            else { svc.tap(left.x * screenW, left.y * screenH); LogBus.add("무기왼쪽 복귀 눌림") }
            updateStatusText()
        }
        pendingReturnRunnable = r
        mainHandler.postDelayed(r, delay)
        LogBus.add("${"%.1f".format(delay / 1000f)}초 후 무기왼쪽 복귀")
        updateStatusText()
    }

    private fun cancelPendingReturn() {
        returnGen++
        pendingReturnRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingReturnRunnable = null
    }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).roundToInt()
    private fun sdp(v: Float) = max(1, (dp(v) * RoiStore.overlayScale(this)).roundToInt())

    private fun overlayParams(x: Int, y: Int, w: Int, h: Int, touchable: Boolean = true): WindowManager.LayoutParams {
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        return WindowManager.LayoutParams(
            w, h, x, y,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            flags, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun showOverlayButton() {
        if (!Settings.canDrawOverlays(this) || overlayBtn != null) return
        val wm = getSystemService(WindowManager::class.java)
        val scale = RoiStore.overlayScale(this)
        val expanded = RoiStore.overlayExpanded(this)

        fun miniBtn(label: String, color: Int, action: () -> Unit) = Button(this).apply {
            text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * scale)
            setTypeface(typeface, Typeface.BOLD); setTextColor(color); isAllCaps = false
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(sdp(7f), sdp(2f), sdp(7f), sdp(2f))
            background = GradientDrawable().apply {
                setColor(0x66000000); cornerRadius = sdp(6f).toFloat(); setStroke(max(1, dp(0.8f)), 0x55FFFFFF)
            }
            setOnClickListener { action() }
        }

        val status = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * scale); setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START; setPadding(sdp(5f), 0, sdp(5f), 0)
            setShadowLayer(3f, 1f, 1f, Color.BLACK)
        }.also { statusTv = it }
        val pause = miniBtn("⏸", 0xFFFFEB3B.toInt()) { togglePause() }.also { pauseBtn = it }
        val adjust = miniBtn("◎", Color.WHITE) { toggleAdjust() }.also { adjustBtn = it }
        val fold = miniBtn(if (expanded) "▴" else "▾", 0xFFE0E0E0.toInt()) {
            val next = !RoiStore.overlayExpanded(this)
            RoiStore.setOverlayExpanded(this, next)
            detailBox?.visibility = if (next) View.VISIBLE else View.GONE
            foldBtn?.text = if (next) "▴" else "▾"
        }.also { foldBtn = it }
        val stop = miniBtn("■", 0xFFFF8A80.toInt()) { stopAll(); stopSelf() }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(status, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, sdp(30f)))
            listOf(pause, adjust, fold, stop).forEach { b ->
                addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, sdp(30f)).apply { leftMargin = sdp(3f) })
            }
        }
        val metricsView = TextView(this).apply {
            text = "수치 대기"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f * scale)
            setTextColor(0xF5FFFFFF.toInt()); gravity = Gravity.CENTER
            setPadding(sdp(3f), sdp(4f), sdp(3f), sdp(3f)); setShadowLayer(2f, 1f, 1f, Color.BLACK)
        }.also { metricsTv = it }
        val tapTest = miniBtn("분홍 탭테스트", 0xFF80D8FF.toInt()) {
            val svc = TapAccessibilityService.instance
            val t = RoiStore.load(this).firstOrNull { it.id == "purple_big" }
            if (svc == null) LogBus.add("탭 테스트 실패: 접근성 꺼짐")
            else if (t != null) { svc.tap(t.x * screenW, t.y * screenH); LogBus.add("탭 테스트: ${t.label}") }
        }
        val detail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = if (expanded) View.VISIBLE else View.GONE
            addView(metricsView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(tapTest, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, sdp(28f)).apply { topMargin = sdp(2f) })
        }.also { detailBox = it }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(sdp(6f), sdp(4f), sdp(6f), sdp(4f))
            alpha = RoiStore.overlayAlpha(this@CaptureService)
            background = GradientDrawable().apply {
                setColor(0xB0101418.toInt()); cornerRadius = sdp(10f).toFloat(); setStroke(max(1, dp(1f)), 0x66FFFFFF)
            }
            addView(topRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(detail, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }.also { overlayBtn = it }

        val land = screenW > screenH
        val saved = RoiStore.overlayPos(this)
        val ix = saved?.first ?: if (land) (screenW * 0.28f).toInt() else dp(16f)
        val iy = saved?.second ?: if (land) dp(6f) else dp(48f)
        wm.addView(box, overlayParams(ix, iy, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT))
        updateStatusText()
        listOf(box, status, pause, adjust, fold, stop, tapTest).forEach { attachLongDrag(it) }
        refreshMarkers()
    }

    private fun rebuildOverlay() {
        val wm = getSystemService(WindowManager::class.java)
        overlayBtn?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        overlayBtn = null
        if (running) showOverlayButton()
    }

    private fun attachLongDrag(view: View) {
        view.isClickable = true
        var dx = 0f; var dy = 0f; var sx = 0; var sy = 0; var drag = false; var lp: Runnable? = null
        view.setOnTouchListener { _, ev ->
            val box = overlayBtn ?: return@setOnTouchListener false
            val p = box.layoutParams as? WindowManager.LayoutParams ?: return@setOnTouchListener false
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    dx = ev.rawX; dy = ev.rawY; sx = p.x; sy = p.y; drag = false
                    lp = Runnable { drag = true; statusTv?.text = "⠿ 이동"; statusTv?.setTextColor(0xFF80D8FF.toInt()) }
                    mainHandler.postDelayed(lp!!, 280L); false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (drag) {
                        p.x = (sx + (ev.rawX - dx).toInt()).coerceIn(0, max(0, screenW - box.width.coerceAtLeast(100)))
                        p.y = (sy + (ev.rawY - dy).toInt()).coerceIn(0, max(0, screenH - box.height.coerceAtLeast(60)))
                        try { getSystemService(WindowManager::class.java).updateViewLayout(box, p) } catch (_: Exception) {}
                        true
                    } else false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    lp?.let { mainHandler.removeCallbacks(it) }
                    if (drag) { RoiStore.saveOverlayPos(this, p.x, p.y); updateStatusText(); drag = false; true } else false
                }
                else -> false
            }
        }
    }

    private fun updateStatusText() {
        val tv = statusTv ?: return
        when {
            adjusting -> { tv.text = "◎ 조정"; tv.setTextColor(0xFF80D8FF.toInt()) }
            paused -> { tv.text = "⏸ 멈춤"; tv.setTextColor(0xFFFFEB3B.toInt()) }
            pendingReturnRunnable != null -> { tv.text = "↩ 복귀"; tv.setTextColor(0xFF80D8FF.toInt()) }
            else -> { tv.text = "● 감지"; tv.setTextColor(0xFF69F0AE.toInt()) }
        }
        pauseBtn?.text = if (paused) "▶" else "⏸"
        pauseBtn?.setTextColor(if (paused) 0xFF69F0AE.toInt() else 0xFFFFEB3B.toInt())
        adjustBtn?.text = if (adjusting) "완료" else "◎"
        adjustBtn?.setTextColor(if (adjusting) 0xFF80D8FF.toInt() else Color.WHITE)
    }

    private fun togglePause() {
        paused = !paused
        if (paused) cancelPendingReturn() else { armed.clear(); confirmCount.clear(); lastTap.clear(); lastAnyTap = System.currentTimeMillis() }
        updateStatusText(); LogBus.add(if (paused) "일시멈춤" else "감지 재개")
    }

    private fun toggleAdjust() {
        adjusting = !adjusting
        if (adjusting) cancelPendingReturn() else { armed.clear(); confirmCount.clear(); lastAnyTap = System.currentTimeMillis() }
        updateStatusText(); refreshMarkers()
    }

    private fun removeMarkers() {
        val wm = getSystemService(WindowManager::class.java)
        markers.forEach { try { wm.removeView(it) } catch (_: Exception) {} }; markers.clear()
        gaugeBox?.let { try { wm.removeView(it) } catch (_: Exception) {} }; gaugeBox = null
        orbBox?.let { try { wm.removeView(it) } catch (_: Exception) {} }; orbBox = null
    }

    private fun refreshMarkers() {
        removeMarkers()
        if (!running || !adjusting || !Settings.canDrawOverlays(this)) return
        val wm = getSystemService(WindowManager::class.java)
        val rois = RoiStore.load(this)
        LogBus.add("위치 조정 켬: 원을 맞추고 [완료]를 누르세요")

        fun updateGauge(h: Roi) {
            val gx0 = ((h.x + RoiStore.GAUGE_DX_START) * screenW).toInt()
            val gx1 = ((h.x + RoiStore.GAUGE_DX_END) * screenW).toInt()
            val gy0 = ((h.y + RoiStore.GAUGE_DY - GAUGE_CORE_HALF_H) * screenH).toInt()
            val gy1 = ((h.y + RoiStore.GAUGE_DY + GAUGE_CORE_HALF_H) * screenH).toInt()
            val gw = max(20, gx1 - gx0); val gh = max(6, gy1 - gy0)
            val v = gaugeBox ?: View(this).apply {
                background = GradientDrawable().apply { setColor(0x2200E5FF); setStroke(max(2, dp(1.2f)), 0xFF00E5FF.toInt()) }
            }.also { gaugeBox = it; wm.addView(it, overlayParams(gx0, gy0, gw, gh, false)) }
            val p = v.layoutParams as WindowManager.LayoutParams
            p.x = gx0; p.y = gy0; p.width = gw; p.height = gh
            try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
        }

        fun updateOrb(r: Roi) {
            val ox0 = ((r.x - ORB_HALF_W) * screenW).toInt()
            val ox1 = ((r.x + ORB_HALF_W) * screenW).toInt()
            val oy0 = ((r.y + ORB_DY_TOP) * screenH).toInt()
            val oy1 = ((r.y + ORB_DY_BOT) * screenH).toInt()
            val ow = max(14, ox1 - ox0); val oh = max(14, oy1 - oy0)
            val v = orbBox ?: View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x22FF4081); setStroke(max(2, dp(1.2f)), 0xFFFF4081.toInt()) }
            }.also { orbBox = it; wm.addView(it, overlayParams(ox0, oy0, ow, oh, false)) }
            val p = v.layoutParams as WindowManager.LayoutParams
            p.x = ox0; p.y = oy0; p.width = ow; p.height = oh
            try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
        }

        for (roi in rois) {
            val sc = when { !roi.enabled -> 0x669E9E9E; roi.head -> 0xCC00E5FF.toInt(); roi.weapon -> 0xCCFFCA28.toInt(); else -> 0xCCFF4081.toInt() }
            val fc = when { !roi.enabled -> 0x11000000; roi.head -> 0x2200E5FF; roi.weapon -> 0x22FFCA28; else -> 0x22FF4081 }
            val tv = TextView(this).apply {
                text = if (roi.enabled) "${roi.shortLabel}\n+" else "${roi.shortLabel}(끔)"
                setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                setTypeface(typeface, Typeface.BOLD); setShadowLayer(4f, 1f, 1f, Color.BLACK)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fc); setStroke(max(2, dp(1.5f)), sc) }
                gravity = Gravity.CENTER
            }
            val sz = if (roi.head || roi.id == "purple_big") dp(40f) else dp(34f)
            val p = overlayParams((roi.x * screenW).toInt() - sz / 2, (roi.y * screenH).toInt() - sz / 2, sz, sz, true)
            var dx = 0f; var dy = 0f; var sx = 0; var sy = 0
            tv.setOnTouchListener { _, ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> { dx = ev.rawX; dy = ev.rawY; sx = p.x; sy = p.y; true }
                    MotionEvent.ACTION_MOVE -> {
                        p.x = (sx + (ev.rawX - dx).toInt()).coerceIn(-sz / 2, screenW - sz / 2)
                        p.y = (sy + (ev.rawY - dy).toInt()).coerceIn(-sz / 2, screenH - sz / 2)
                        wm.updateViewLayout(tv, p)
                        roi.x = ((p.x + sz / 2).toFloat() / screenW).coerceIn(0f, 1f)
                        roi.y = ((p.y + sz / 2).toFloat() / screenH).coerceIn(0f, 1f)
                        if (roi.head) updateGauge(roi)
                        if (roi.id == "purple_big") updateOrb(roi)
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        roi.x = ((p.x + sz / 2).toFloat() / screenW).coerceIn(0f, 1f)
                        roi.y = ((p.y + sz / 2).toFloat() / screenH).coerceIn(0f, 1f)
                        RoiStore.save(this, rois)
                        if (roi.head) updateGauge(roi)
                        if (roi.id == "purple_big") updateOrb(roi)
                        LogBus.add("${roi.label} 저장 x${"%.3f".format(roi.x)} y${"%.3f".format(roi.y)}")
                        true
                    }
                    else -> false
                }
            }
            markers.add(tv); wm.addView(tv, p)
            if (roi.head) updateGauge(roi)
            if (roi.id == "purple_big") updateOrb(roi)
        }
    }

    private fun stopAll() {
        running = false; paused = false; adjusting = false; cancelPendingReturn()
        val wm = getSystemService(WindowManager::class.java)
        overlayBtn?.let { try { wm.removeView(it) } catch (_: Exception) {} }; overlayBtn = null
        removeMarkers()
        try { reader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
        try { display?.release() } catch (_: Exception) {}; display = null
        try { reader?.close() } catch (_: Exception) {}; reader = null
        try { projection?.stop() } catch (_: Exception) {}; projection = null
        try { thread?.quitSafely() } catch (_: Exception) {}; thread = null; handler = null
        if (instance === this) instance = null
        LogBus.add("감지 중지")
    }

    override fun onDestroy() { stopAll(); super.onDestroy() }

    companion object {
        const val ACTION_STOP = "stop"
        const val ACTION_ADJUST = "adjust"
        const val ACTION_RELOAD_OVERLAY = "reload_overlay"
        private const val GAUGE_CORE_HALF_H = 0.0025f
        private const val ORB_HALF_W = 0.015f
        private const val ORB_DY_TOP = -0.074f
        private const val ORB_DY_BOT = -0.044f
        private const val KEEP_ALIVE_MS = 60_000L
        private const val KEEP_ALIVE_X = 0.30f
        private const val KEEP_ALIVE_Y = 0.20f
        @Volatile var instance: CaptureService? = null
    }
}
