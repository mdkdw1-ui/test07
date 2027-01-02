package com.dsa.test07

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class CaptureService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var screenW = 0
    private var screenH = 0
    private var capW = 0
    private var capH = 0

    @Volatile var running = false
    @Volatile private var paused = false
    @Volatile private var adjusting = false
    @Volatile private var shiftX = 0f
    private var markerShiftX = 0f

    private var rois: MutableList<Roi> = mutableListOf()
    private val lastTap = HashMap<String, Long>()
    private var lastFrameAt = 0L
    private var lastAnyTapAt = 0L
    private var gestureBusyUntil = 0L

    // 모자 100% -> 0% -> 100% 사이클
    private var headNeedsDrain = false
    private var headFullFrames = 0
    private var headLastTapAt = 0L

    // 분홍 (1.25초 롱프레스 + 2프레임 확인 + 금지/쿨타임 가드)
    private var purpleReadyFrames = 0
    private var purpleRetryAt = 0L

    // 중간/오른쪽 무기 탭 후 첫 번째(왼쪽) 무기 무조건 복귀
    private var needReturnToLeft = false
    private var returnToLeftDueAt = 0L

    // 오버레이 UI
    private var overlayRoot: LinearLayout? = null
    private var overlayParamsRef: WindowManager.LayoutParams? = null
    private var statusView: TextView? = null
    private var statusDetail: TextView? = null
    private var pauseBtn: TextView? = null
    private var adjustBtn: TextView? = null
    private var extraPanel: LinearLayout? = null
    private var collapseBtn: TextView? = null
    private var expanded = false
    private val markerViews = mutableListOf<View>()

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopAll()
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RELOAD_OVERLAY) {
            rois = RoiStore.load(this)
            if (running) {
                showOverlayButton()
                if (adjusting) refreshMarkers()
            }
            return START_STICKY
        }
        if (intent?.action == ACTION_ADJUST) {
            adjusting = !adjusting
            refreshMarkers()
            updateAdjustUi()
            return START_STICKY
        }
        if (running) return START_STICKY

        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra("data")
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundWithNotif()
        updateScreenBounds()
        rois = RoiStore.load(this)
        lastAnyTapAt = System.currentTimeMillis()
        headNeedsDrain = false
        headFullFrames = 0
        purpleReadyFrames = 0
        needReturnToLeft = false
        shiftX = 0f

        val mpm = getSystemService(MediaProjectionManager::class.java)
        projection = mpm.getMediaProjection(code, data)
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopAll()
                stopSelf()
            }
        }, mainHandler)

        capW = max(320, screenW / 2)
        capH = max(240, screenH / 2)
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        thread = HandlerThread("capture").apply { start() }
        handler = Handler(thread!!.looper)
        display = projection?.createVirtualDisplay(
            "test07", capW, capH, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, handler
        )
        running = true
        instance = this
        reader?.setOnImageAvailableListener({ r -> onFrame(r) }, handler)
        showOverlayButton()
        LogBus.add("감지 시작 ${screenW}x$screenH")
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!running) return
        val oldW = screenW
        val oldH = screenH
        updateScreenBounds()
        if (screenW != oldW || screenH != oldH) {
            resizeVirtualDisplay()
            repositionOverlay()
            if (adjusting) refreshMarkers()
            LogBus.add("화면 회전 감지 ${screenW}x$screenH")
        }
    }

    private fun updateScreenBounds() {
        val wm = getSystemService(WindowManager::class.java)
        val b = if (Build.VERSION.SDK_INT >= 30) wm.maximumWindowMetrics.bounds else wm.currentWindowMetrics.bounds
        screenW = b.width()
        screenH = b.height()
    }

    private fun resizeVirtualDisplay() {
        val w = max(320, screenW / 2)
        val h = max(240, screenH / 2)
        if (w == capW && h == capH) return
        capW = w
        capH = h
        val oldReader = reader
        val newReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        newReader.setOnImageAvailableListener({ r -> onFrame(r) }, handler)
        reader = newReader
        display?.resize(w, h, resources.displayMetrics.densityDpi)
        display?.surface = newReader.surface
        oldReader?.close()
    }

    private fun startForegroundWithNotif() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("cap", "자동누르기", NotificationManager.IMPORTANCE_LOW)
        )
        val notif = NotificationCompat.Builder(this, "cap")
            .setContentTitle("자동누르기 감지 중")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, notif)
        }
    }

    private fun readWeaponReturnMs(): Long {
        val p = getSharedPreferences("roi", Context.MODE_PRIVATE)
        return p.getLong("weapon_return_ms", 1200L).coerceIn(300L, 5000L)
    }

    private fun onFrame(r: ImageReader) {
        val img = r.acquireLatestImage() ?: return
        try {
            if (!running || paused || adjusting) return
            val now = System.currentTimeMillis()
            if (now - lastFrameAt < FRAME_INTERVAL_MS) return
            lastFrameAt = now

            val w = img.width
            val h = img.height
            val plane = img.planes[0]
            val buf = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val cap = buf.capacity()

            // 역방향 가로 회전 시 좌/우 검은 컷아웃 바 폭 자동 감지
            val detectedShift = detectCutoutShiftX(buf, w, h, rowStride, pixelStride, cap)
            if (detectedShift != null) {
                shiftX = detectedShift
            }
            val sx = shiftX

            val currentRois = RoiStore.load(this)
            rois = currentRois
            val threshold = RoiStore.threshold(this)
            val cooldown = RoiStore.cooldownMs(this)
            val returnDelayMs = readWeaponReturnMs()

            val weapons = currentRois.filter { it.weapon }.sortedBy { it.x }
            val leftWeapon = weapons.firstOrNull()
            val svc = TapAccessibilityService.instance

            // 1) 중간/오른쪽 무기 탭 이후 첫 번째(왼쪽) 무기 무조건 복귀 최우선 처리
            if (needReturnToLeft && leftWeapon != null) {
                if (now >= returnToLeftDueAt && now >= gestureBusyUntil && svc != null) {
                    val tx = ((leftWeapon.x + sx) * screenW).coerceIn(1f, (screenW - 2).toFloat())
                    val ty = (leftWeapon.y * screenH).coerceIn(1f, (screenH - 2).toFloat())
                    needReturnToLeft = false
                    lastTap[leftWeapon.id] = now
                    lastAnyTapAt = now
                    gestureBusyUntil = now + 400L
                    mainHandler.post { svc.tap(tx, ty) }
                    updateStatus("무기복귀(좌) 완료")
                    return
                }
            }

            // 2) 분홍 (Lv.14 리미트 브레이크): 순수 핑크 헤일로 + 금지(⊘) 차단 + 쿨타임 차단 + 1.25초 롱프레스
            val purpleRoi = currentRois.firstOrNull {
                it.id == "purple_big" || it.label.contains("분홍")
            }
            var pLabel = ""
            if (purpleRoi != null && purpleRoi.enabled) {
                val pcx = purpleRoi.x + sx
                val pcy = purpleRoi.y
                val orb = ovalFraction(buf, w, h, rowStride, pixelStride, cap, pcx, pcy - 0.053f, 0.015f, 0.013f) { rr, gg, bb ->
                    rr > 180 && bb > 150 && rr - gg > 45 && bb - gg > 25
                }
                val ban = ovalFraction(buf, w, h, rowStride, pixelStride, cap, pcx, pcy, 0.018f, 0.028f) { rr, gg, bb ->
                    rr > 145 && gg < 110 && bb < 115 && rr - gg > 75 && rr - bb > 65
                }
                val centerPurple = ovalFraction(buf, w, h, rowStride, pixelStride, cap, pcx, pcy, 0.016f, 0.024f) { rr, gg, bb ->
                    rr > 130 && bb > 120 && ((rr + bb) / 2 - gg) > 25
                }
                val centerDark = ovalFraction(buf, w, h, rowStride, pixelStride, cap, pcx, pcy, 0.016f, 0.024f) { rr, gg, bb ->
                    rr < 70 && gg < 70 && bb < 75
                }

                val isBanned = ban >= 0.08f
                val isCooldown = centerPurple < 0.30f || centerDark > 0.10f
                val isReady = orb >= PURPLE_ORB_THRESH && !isBanned && !isCooldown

                pLabel = when {
                    isBanned -> "분홍⊘"
                    isCooldown -> "분홍쿨"
                    orb >= PURPLE_ORB_THRESH -> "분홍${(orb * 100).roundToInt()}%"
                    else -> "분홍대기"
                }

                if (isReady) {
                    purpleReadyFrames++
                    if (purpleReadyFrames >= 2 && now >= purpleRetryAt && now >= gestureBusyUntil && svc != null) {
                        val tx = (pcx * screenW).coerceIn(1f, (screenW - 2).toFloat())
                        val ty = (pcy * screenH).coerceIn(1f, (screenH - 2).toFloat())
                        purpleReadyFrames = 0
                        purpleRetryAt = now + PURPLE_RETRY_MS
                        lastTap[purpleRoi.id] = now
                        lastAnyTapAt = now
                        gestureBusyUntil = now + PURPLE_HOLD_MS + 350L
                        mainHandler.post { svc.longPress(tx, ty, PURPLE_HOLD_MS) }
                        LogBus.add("분홍 롱프레스(1.25s) P=${(orb * 100).roundToInt()}% cP=${(centerPurple * 100).roundToInt()}%")
                        updateStatus("분홍 1.25s 누름")
                        return
                    }
                } else {
                    purpleReadyFrames = 0
                }
            }

            // 3) 모자 게이지 (100% -> 0% -> 100% 엄격 사이클)
            val headRoi = currentRois.firstOrNull { it.head && it.enabled }
            var hLabel = ""
            if (headRoi != null) {
                val hcx = headRoi.x + sx
                val hcy = headRoi.y
                val (gAll, gLeft, gRight) = headGaugeStats(buf, w, h, rowStride, pixelStride, cap, hcx, hcy)
                val headBlue = ovalFraction(buf, w, h, rowStride, pixelStride, cap, hcx, hcy, 0.016f, 0.024f) { rr, gg, bb ->
                    bb > 160 && gg > 135 && bb - rr > 25
                }
                hLabel = "모${(gAll * 100).roundToInt()}%"

                if (headNeedsDrain) {
                    if (gAll <= 0.20f || (gAll <= 0.40f && headBlue <= 0.25f)) {
                        headNeedsDrain = false
                        headFullFrames = 0
                    } else if (now - headLastTapAt >= HEAD_RETRY_MS && gAll >= 0.98f && headBlue >= 0.40f && now >= gestureBusyUntil && svc != null) {
                        val tx = (hcx * screenW).coerceIn(1f, (screenW - 2).toFloat())
                        val ty = (hcy * screenH).coerceIn(1f, (screenH - 2).toFloat())
                        headLastTapAt = now
                        lastAnyTapAt = now
                        gestureBusyUntil = now + 350L
                        mainHandler.post { svc.tap(tx, ty) }
                        LogBus.add("모자 재시도 ${(gAll * 100).roundToInt()}%")
                        updateStatus("모자 재탭")
                        return
                    }
                } else {
                    val isFull = gAll >= 0.96f && gLeft >= 0.95f && gRight >= 0.95f && headBlue >= 0.40f
                    if (isFull) {
                        headFullFrames++
                        if (headFullFrames >= 3 && now >= gestureBusyUntil && svc != null) {
                            val tx = (hcx * screenW).coerceIn(1f, (screenW - 2).toFloat())
                            val ty = (hcy * screenH).coerceIn(1f, (screenH - 2).toFloat())
                            headNeedsDrain = true
                            headFullFrames = 0
                            headLastTapAt = now
                            lastAnyTapAt = now
                            gestureBusyUntil = now + 350L
                            mainHandler.post { svc.tap(tx, ty) }
                            LogBus.add("모자 100% 탭")
                            updateStatus("모자 100% 탭")
                            return
                        }
                    } else {
                        headFullFrames = 0
                    }
                }
            }

            // 4) 무기 3종 (순수 고휘도 r+g+b >= 600). 중간/오른쪽 누른 직후에는 왼쪽 복귀 대기.
            var bestWeapon: Roi? = null
            var bestScore = 0f
            var wDbg = ""
            if (weapons.isNotEmpty() && !needReturnToLeft) {
                val sb = StringBuilder()
                for ((idx, wr) in weapons.withIndex()) {
                    val wcx = wr.x + sx
                    val hi = ovalFraction(buf, w, h, rowStride, pixelStride, cap, wcx, wr.y, 0.017f, 0.032f) { rr, gg, bb ->
                        rr + gg + bb >= 600
                    }
                    if (idx > 0) sb.append('/')
                    sb.append((hi * 100).roundToInt())
                    if (!wr.enabled) continue
                    val last = lastTap[wr.id] ?: 0L
                    if (hi >= threshold && now - last >= cooldown && hi > bestScore) {
                        bestScore = hi
                        bestWeapon = wr
                    }
                }
                wDbg = "무$sb"
            } else if (needReturnToLeft) {
                wDbg = "무복귀대기"
            }

            if (bestWeapon != null && now >= gestureBusyUntil && svc != null) {
                val tx = ((bestWeapon.x + sx) * screenW).coerceIn(1f, (screenW - 2).toFloat())
                val ty = (bestWeapon.y * screenH).coerceIn(1f, (screenH - 2).toFloat())
                lastTap[bestWeapon.id] = now
                lastAnyTapAt = now
                gestureBusyUntil = now + 400L
                val isLeft = leftWeapon != null && bestWeapon.id == leftWeapon.id
                if (!isLeft && leftWeapon != null) {
                    needReturnToLeft = true
                    returnToLeftDueAt = now + returnDelayMs
                }
                mainHandler.post { svc.tap(tx, ty) }
                val tag = if (isLeft) "무기좌" else "${bestWeapon.label}→좌예약"
                LogBus.add("$tag ${(bestScore * 100).roundToInt()}%")
                updateStatus("$tag 탭")
                return
            }

            // 5) 60초 무동작 시 화면보호기 방지 안전 탭
            if (now - lastAnyTapAt >= KEEP_ALIVE_MS && now >= gestureBusyUntil && !needReturnToLeft && svc != null) {
                val tx = ((0.30f + sx).coerceIn(0.05f, 0.90f) * screenW)
                val ty = 0.20f * screenH
                lastAnyTapAt = now
                gestureBusyUntil = now + 250L
                mainHandler.post { svc.tap(tx, ty) }
                updateStatus("유지탭(60s)")
                return
            }

            val shiftTag = if (abs(sx) > 0.002f) " 보정${(sx * 1000).roundToInt() / 10f}%" else ""
            updateStatus("$pLabel $hLabel $wDbg$shiftTag".trim())
        } finally {
            img.close()
        }
    }

    private fun detectCutoutShiftX(
        buf: ByteBuffer, w: Int, h: Int, rowStride: Int, pixelStride: Int, cap: Int
    ): Float? {
        val maxScan = min(w / 10, 120)
        val yStart = h / 10
        val yEnd = h - h / 10
        val yStep = max(1, (yEnd - yStart) / 20)
        var sampleRows = 0
        var y = yStart
        while (y < yEnd) {
            sampleRows++
            y += yStep
        }
        val needDark = max(1, (sampleRows * 85) / 100)

        var leftBlack = 0
        for (x in 0 until maxScan) {
            var dark = 0
            y = yStart
            while (y < yEnd) {
                val i = y * rowStride + x * pixelStride
                if (i >= 0 && i + 2 < cap) {
                    val rr = buf.get(i).toInt() and 0xFF
                    val gg = buf.get(i + 1).toInt() and 0xFF
                    val bb = buf.get(i + 2).toInt() and 0xFF
                    if (rr + gg + bb < 15) dark++
                }
                y += yStep
            }
            if (dark >= needDark) leftBlack = x + 1 else break
        }

        var rightBlack = 0
        for (x in w - 1 downTo w - maxScan) {
            var dark = 0
            y = yStart
            while (y < yEnd) {
                val i = y * rowStride + x * pixelStride
                if (i >= 0 && i + 2 < cap) {
                    val rr = buf.get(i).toInt() and 0xFF
                    val gg = buf.get(i + 1).toInt() and 0xFF
                    val bb = buf.get(i + 2).toInt() and 0xFF
                    if (rr + gg + bb < 15) dark++
                }
                y += yStep
            }
            if (dark >= needDark) rightBlack = w - x else break
        }

        // 로딩 화면 등 좌우가 통째로 검을 때는 보정값 무시
        if (leftBlack >= maxScan || rightBlack >= maxScan) return null
        return (leftBlack - rightBlack) / (2f * w)
    }

    private inline fun ovalFraction(
        buf: ByteBuffer, w: Int, h: Int, rowStride: Int, pixelStride: Int, cap: Int,
        cx: Float, cy: Float, rx: Float, ry: Float,
        pred: (Int, Int, Int) -> Boolean
    ): Float {
        val x0 = max(0, ((cx - rx) * w).toInt())
        val x1 = min(w - 1, ((cx + rx) * w).toInt())
        val y0 = max(0, ((cy - ry) * h).toInt())
        val y1 = min(h - 1, ((cy + ry) * h).toInt())
        var n = 0
        var m = 0
        for (y in y0..y1) {
            val dy = (y.toFloat() / h - cy) / ry
            val rowOff = y * rowStride
            for (x in x0..x1) {
                val dx = (x.toFloat() / w - cx) / rx
                if (dx * dx + dy * dy > 1f) continue
                val i = rowOff + x * pixelStride
                if (i < 0 || i + 2 >= cap) continue
                val rr = buf.get(i).toInt() and 0xFF
                val gg = buf.get(i + 1).toInt() and 0xFF
                val bb = buf.get(i + 2).toInt() and 0xFF
                n++
                if (pred(rr, gg, bb)) m++
            }
        }
        return if (n == 0) 0f else m.toFloat() / n
    }

    private fun headGaugeStats(
        buf: ByteBuffer, w: Int, h: Int, rowStride: Int, pixelStride: Int, cap: Int,
        hcx: Float, hcy: Float
    ): Triple<Float, Float, Float> {
        val gx0 = max(0, ((hcx + GAUGE_DX_START) * w).toInt())
        val gx1 = min(w - 1, ((hcx + GAUGE_DX_END) * w).toInt())
        val gy0 = max(0, ((hcy + GAUGE_DY - GAUGE_CORE_HALF_H) * h).toInt())
        val gy1 = min(h - 1, ((hcy + GAUGE_DY + GAUGE_CORE_HALF_H) * h).toInt())
        if (gx1 <= gx0 || gy1 < gy0) return Triple(0f, 0f, 0f)

        val cols = gx1 - gx0 + 1
        val rows = gy1 - gy0 + 1
        val need = max(1, rows / 2)
        val seg = max(1, cols / 5)

        var allHit = 0
        var leftHit = 0
        var rightHit = 0
        for (x in gx0..gx1) {
            var hits = 0
            for (y in gy0..gy1) {
                val i = y * rowStride + x * pixelStride
                if (i < 0 || i + 2 >= cap) continue
                val rr = buf.get(i).toInt() and 0xFF
                val gg = buf.get(i + 1).toInt() and 0xFF
                val bb = buf.get(i + 2).toInt() and 0xFF
                if (bb > 140 && gg > 110 && bb - rr > 20) hits++
            }
            if (hits >= need) {
                allHit++
                val rel = x - gx0
                if (rel < seg) leftHit++
                if (rel >= cols - seg) rightHit++
            }
        }
        return Triple(allHit.toFloat() / cols, leftHit.toFloat() / seg, rightHit.toFloat() / seg)
    }

    private fun updateStatus(text: String) {
        mainHandler.post { statusDetail?.text = text }
    }

    private fun dp(v: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).roundToInt()

    private fun overlayParams(x: Int, y: Int, w: Int, h: Int) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        this.x = x
        this.y = y
        if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun showOverlayButton() {
        mainHandler.post {
            removeOverlay()
            val wm = getSystemService(WindowManager::class.java)
            val pos = RoiStore.overlayPos(this) ?: (dp(20f) to dp(16f))
            val scale = RoiStore.overlayScale(this).coerceIn(0.5f, 1.5f)
            val panelAlpha = RoiStore.overlayAlpha(this).coerceIn(0.2f, 1f)

            // 오버레이 크기 설정(scale)을 모든 치수·글자에 반영한다.
            fun sd(v: Float): Int = max(1, (dp(v) * scale).roundToInt())
            fun ss(v: Float): Float = max(8f, v * scale)

            fun rounded(fill: Int, radius: Float, strokeW: Float = 0f, strokeColor: Int = 0): GradientDrawable =
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = radius
                    setColor(fill)
                    if (strokeW > 0f) setStroke(max(1, strokeW.roundToInt()), strokeColor)
                }

            // 고정 크기 칩/버튼: 문구가 바뀌어도 폭·높이가 변하지 않는다.
            fun chip(label: String, fill: Int, textColor: Int, radius: Float, sizeSp: Float): TextView =
                TextView(this).apply {
                    text = label
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    isSingleLine = true
                    setTextColor(textColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    isClickable = true
                    isFocusable = false
                    val content = rounded(fill, radius)
                    val mask = GradientDrawable().apply { cornerRadius = radius; setColor(Color.WHITE) }
                    background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), content, mask)
                }

            val panelW = sd(260f)
            val padH = sd(8f)
            val padV = sd(5f)
            val rowH = sd(32f)
            val detailH = sd(17f)

            val root = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(padH, padV, padH, padV)
                alpha = panelAlpha
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = sd(15f).toFloat()
                    colors = intArrayOf(0xF2161D33.toInt(), 0xF20C1222.toInt())
                    orientation = GradientDrawable.Orientation.TOP_BOTTOM
                    setStroke(max(1, sd(1f)), 0x808B9CF0.toInt())
                }
            }

            // ── 1행: 상태 칩(드래그 핸들) + 고정 크기 아이콘 버튼 ──
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val st = TextView(this).apply {
                text = if (paused) "⏸ 정지" else "● 감지"
                gravity = Gravity.CENTER
                includeFontPadding = false
                isSingleLine = true
                setTextColor(if (paused) 0xFFFBBF24.toInt() else 0xFF34D399.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, ss(11f))
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setPadding(sd(3f), 0, sd(3f), 0)
                background = rounded(0xFF1C2742.toInt(), sd(9f).toFloat(), sd(1f).toFloat(), 0xFF32426B.toInt())
            }
            statusView = st

            val btnSize = sd(30f)
            fun ctrlBtn(label: String, fill: Int, color: Int, action: () -> Unit): TextView =
                chip(label, fill, color, sd(9f).toFloat(), ss(13f)).apply { setOnClickListener { action() } }

            val pBtn = ctrlBtn(if (paused) "▶" else "Ⅱ", 0xFF243A5C.toInt(), if (paused) 0xFF34D399.toInt() else 0xFFDBEAFE.toInt()) { togglePause() }
            pauseBtn = pBtn
            val adjBtn = ctrlBtn(if (adjusting) "✓" else "◎", 0xFF1E4438.toInt(), if (adjusting) 0xFF6EE7B7.toInt() else 0xFFA7F3D0.toInt()) {
                adjusting = !adjusting
                refreshMarkers()
                updateAdjustUi()
            }
            adjustBtn = adjBtn
            val colBtn = ctrlBtn(if (expanded) "▲" else "▼", 0xFF2A3147.toInt(), 0xFFC7D2EA.toInt()) {
                expanded = !expanded
                extraPanel?.visibility = if (expanded) View.VISIBLE else View.GONE
                collapseBtn?.text = if (expanded) "▲" else "▼"
            }
            collapseBtn = colBtn
            val stopBtn = ctrlBtn("■", 0xFF4A1F2B.toInt(), 0xFFFF9AA8.toInt()) {
                stopAll()
                stopSelf()
            }

            fun btnLp() = LinearLayout.LayoutParams(btnSize, btnSize).apply { leftMargin = sd(4f) }

            val dragSpace = View(this)
            topRow.addView(st, LinearLayout.LayoutParams(sd(56f), sd(26f)))
            topRow.addView(dragSpace, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
            topRow.addView(pBtn, btnLp())
            topRow.addView(adjBtn, btnLp())
            topRow.addView(colBtn, btnLp())
            topRow.addView(stopBtn, btnLp())
            root.addView(topRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, rowH))

            // ── 2행: 고정 폭·고정 높이 상태 줄 (글자 길이가 변해도 창 크기 불변) ──
            val detail = TextView(this).apply {
                text = "대기"
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                includeFontPadding = false
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(0xFFE6EDFF.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, ss(11f))
                typeface = Typeface.MONOSPACE
                fontFeatureSettings = "tnum"
            }
            statusDetail = detail
            root.addView(detail, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, detailH).apply { topMargin = sd(3f) })

            // ── 3행(펼침): 테스트 버튼 2개 (동일 폭 분할 → 폭 변화 없음) ──
            val extra = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                visibility = if (expanded) View.VISIBLE else View.GONE
            }
            val testPurpleBtn = chip("분홍 1.25s", 0xFF3A2350.toInt(), 0xFFF0ABFC.toInt(), sd(9f).toFloat(), ss(10.5f)).apply {
                setOnClickListener {
                    val pRoi = rois.firstOrNull { it.id == "purple_big" || it.label.contains("분홍") }
                    val svc = TapAccessibilityService.instance
                    if (pRoi != null && svc != null) {
                        val tx = (pRoi.x + shiftX) * screenW
                        val ty = pRoi.y * screenH
                        lastAnyTapAt = System.currentTimeMillis()
                        gestureBusyUntil = lastAnyTapAt + PURPLE_HOLD_MS + 350L
                        svc.longPress(tx, ty, PURPLE_HOLD_MS)
                    }
                }
            }
            val testLeftBtn = chip("무기좌탭", 0xFF1B3A52.toInt(), 0xFF7DD3FC.toInt(), sd(9f).toFloat(), ss(10.5f)).apply {
                setOnClickListener {
                    val wl = rois.filter { it.weapon }.minByOrNull { it.x }
                    val svc = TapAccessibilityService.instance
                    if (wl != null && svc != null) {
                        svc.tap((wl.x + shiftX) * screenW, wl.y * screenH)
                    }
                }
            }
            val extraH = sd(27f)
            extra.addView(testPurpleBtn, LinearLayout.LayoutParams(0, extraH, 1f))
            extra.addView(testLeftBtn, LinearLayout.LayoutParams(0, extraH, 1f).apply { leftMargin = sd(4f) })
            extraPanel = extra
            root.addView(extra, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = sd(4f) })

            val params = overlayParams(pos.first, pos.second, panelW, WindowManager.LayoutParams.WRAP_CONTENT)
            overlayParamsRef = params
            overlayRoot = root
            attachDrag(root, st, params, wm)
            attachDrag(root, dragSpace, params, wm)
            attachDrag(root, detail, params, wm)
            wm.addView(root, params)
        }
    }

    private fun updateAdjustUi() {
        mainHandler.post {
            adjustBtn?.text = if (adjusting) "✓" else "◎"
            adjustBtn?.setTextColor(if (adjusting) 0xFF6EE7B7.toInt() else 0xFFA7F3D0.toInt())
        }
    }

    private fun attachDrag(
        root: View, handle: View, params: WindowManager.LayoutParams, wm: WindowManager
    ) {
        var sx = 0f
        var sy = 0f
        var px = 0
        var py = 0
        handle.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX; sy = e.rawY; px = params.x; py = params.y; true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = px + (e.rawX - sx).roundToInt()
                    params.y = py + (e.rawY - sy).roundToInt()
                    wm.updateViewLayout(root, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    RoiStore.saveOverlayPos(this, params.x, params.y)
                    true
                }
                else -> false
            }
        }
    }

    private fun togglePause() {
        paused = !paused
        if (paused) {
            needReturnToLeft = false
            headFullFrames = 0
            purpleReadyFrames = 0
        }
        pauseBtn?.text = if (paused) "▶" else "Ⅱ"
        pauseBtn?.setTextColor(if (paused) 0xFF34D399.toInt() else 0xFFDBEAFE.toInt())
        statusView?.text = if (paused) "⏸ 정지" else "● 감지"
        statusView?.setTextColor(if (paused) 0xFFFBBF24.toInt() else 0xFF34D399.toInt())
    }

    private fun repositionOverlay() {
        mainHandler.post {
            val v = overlayRoot ?: return@post
            val p = overlayParamsRef ?: return@post
            val wm = getSystemService(WindowManager::class.java)
            val vw = if (v.width > 0) v.width else dp(160f)
            val vh = if (v.height > 0) v.height else dp(40f)
            p.x = p.x.coerceIn(0, max(0, screenW - vw))
            p.y = p.y.coerceIn(0, max(0, screenH - vh))
            wm.updateViewLayout(v, p)
        }
    }

    private fun refreshMarkers() {
        mainHandler.post {
            val wm = getSystemService(WindowManager::class.java)
            markerViews.forEach { runCatching { wm.removeView(it) } }
            markerViews.clear()
            if (!adjusting) return@post

            val sx = shiftX
            markerShiftX = sx
            val mSize = dp(44f)
            val half = mSize / 2
            val current = RoiStore.load(this)
            rois = current

            for (r in current) {
                val tv = TextView(this).apply {
                    text = r.label.take(2)
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.argb(120, if (r.head) 60 else 220, if (r.weapon) 180 else 90, 200))
                        setStroke(dp(2f), Color.YELLOW)
                    }
                }
                val lp = overlayParams(
                    ((r.x + sx) * screenW - half).roundToInt(),
                    (r.y * screenH - half).roundToInt(),
                    mSize, mSize
                )

                var dX = 0f; var dY = 0f; var oX = 0; var oY = 0
                tv.setOnTouchListener { _, e ->
                    when (e.action) {
                        MotionEvent.ACTION_DOWN -> {
                            dX = e.rawX; dY = e.rawY; oX = lp.x; oY = lp.y; true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            lp.x = oX + (e.rawX - dX).roundToInt()
                            lp.y = oY + (e.rawY - dY).roundToInt()
                            wm.updateViewLayout(tv, lp)
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            r.x = ((lp.x + half).toFloat() / screenW - shiftX).coerceIn(0.02f, 0.98f)
                            r.y = ((lp.y + half).toFloat() / screenH).coerceIn(0.02f, 0.98f)
                            RoiStore.save(this, current)
                            refreshMarkers()
                            true
                        }
                        else -> false
                    }
                }
                wm.addView(tv, lp)
                markerViews.add(tv)

                // 분홍 상단 헤일로 오브 미리보기 타원
                if (r.id == "purple_big" || r.label.contains("분홍")) {
                    val ow = (0.030f * screenW).roundToInt()
                    val oh = (0.026f * screenH).roundToInt()
                    val orbView = View(this).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(Color.argb(60, 255, 110, 240))
                            setStroke(dp(1.5f), Color.MAGENTA)
                        }
                    }
                    val olp = overlayParams(
                        ((r.x + sx) * screenW - ow / 2f).roundToInt(),
                        ((r.y - 0.053f) * screenH - oh / 2f).roundToInt(),
                        ow, oh
                    )
                    wm.addView(orbView, olp)
                    markerViews.add(orbView)
                }

                // 모자 게이지 바 미리보기 박스
                if (r.head) {
                    val gw = ((GAUGE_DX_END - GAUGE_DX_START) * screenW).roundToInt()
                    val gh = max(dp(4f), (GAUGE_CORE_HALF_H * 2f * screenH).roundToInt())
                    val gView = View(this).apply {
                        background = GradientDrawable().apply {
                            setColor(Color.argb(80, 60, 200, 255))
                            setStroke(dp(1.5f), Color.CYAN)
                        }
                    }
                    val glp = overlayParams(
                        ((r.x + sx + GAUGE_DX_START) * screenW).roundToInt(),
                        ((r.y + GAUGE_DY) * screenH - gh / 2f).roundToInt(),
                        gw, gh
                    )
                    wm.addView(gView, glp)
                    markerViews.add(gView)
                }
            }
        }
    }

    private fun removeOverlay() {
        val wm = getSystemService(WindowManager::class.java)
        markerViews.forEach { runCatching { wm.removeView(it) } }
        markerViews.clear()
        overlayRoot?.let { runCatching { wm.removeView(it) } }
        overlayRoot = null
        overlayParamsRef = null
        statusView = null
        statusDetail = null
        pauseBtn = null
        adjustBtn = null
        collapseBtn = null
        extraPanel = null
    }

    private fun stopAll() {
        if (!running && instance == null) return
        running = false
        paused = false
        adjusting = false
        needReturnToLeft = false
        headFullFrames = 0
        purpleReadyFrames = 0
        if (instance === this) instance = null
        mainHandler.post { removeOverlay() }
        runCatching { reader?.close() }; reader = null
        runCatching { display?.release() }; display = null
        runCatching { projection?.stop() }; projection = null
        runCatching { thread?.quitSafely() }; thread = null
        handler = null
        LogBus.add("감지 중지")
    }

    override fun onDestroy() {
        stopAll()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "stop"
        const val ACTION_ADJUST = "adjust"
        const val ACTION_RELOAD_OVERLAY = "reload_overlay"
        private const val FRAME_INTERVAL_MS = 350L
        private const val PURPLE_ORB_THRESH = 0.28f
        private const val PURPLE_HOLD_MS = 1250L
        private const val PURPLE_RETRY_MS = 3500L
        private const val HEAD_RETRY_MS = 30_000L
        private const val KEEP_ALIVE_MS = 60_000L
        private const val GAUGE_DX_START = -0.097f
        private const val GAUGE_DX_END = 0.006f
        private const val GAUGE_DY = 0.052f
        private const val GAUGE_CORE_HALF_H = 0.0025f
        @Volatile var instance: CaptureService? = null
    }
}
