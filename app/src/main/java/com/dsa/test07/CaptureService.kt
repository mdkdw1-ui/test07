package com.dsa.test07

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.Settings
import android.view.*
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlin.math.max
import kotlin.math.min

class CaptureService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var handler: Handler? = null
    private var thread: HandlerThread? = null
    @Volatile var running = false
    @Volatile var paused = false
    private var screenW = 0; private var screenH = 0
    private val lastTap = mutableMapOf<String, Long>()
    private val wasActive = mutableMapOf<String, Boolean>()
    private var lastFrame = 0L
    private var lastLog = 0L
    private var overlayBtn: LinearLayout? = null
    private var pauseBtn: Button? = null
    private var statusTv: TextView? = null
    private var metricsTv: TextView? = null
    private var lastAnyTap = 0L
    private val metrics = mutableMapOf<String, String>()
    private val markers = mutableListOf<View>()
    var adjusting = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopAll(); stopSelf(); return START_NOT_STICKY }
        if (intent?.action == ACTION_ADJUST) { adjusting = !adjusting; refreshMarkers(); return START_STICKY }
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION") val data: Intent? = intent?.getParcelableExtra("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        startForegroundWithNotif()
        val wm = getSystemService(WindowManager::class.java)
        val bounds = wm.currentWindowMetrics.bounds
        screenW = bounds.width(); screenH = bounds.height()
        val mpm = getSystemService(MediaProjectionManager::class.java)
        projection = mpm.getMediaProjection(code, data)
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopAll() }
        }, Handler(Looper.getMainLooper()))
        // 배터리 절약: 절반 해상도, 400ms 간격 분석
        val w = max(320, screenW / 2); val h = max(240, screenH / 2)
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        thread = HandlerThread("capture").apply { start() }
        handler = Handler(thread!!.looper)
        display = projection?.createVirtualDisplay(
            "test07", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, handler
        )
        running = true; instance = this
        reader?.setOnImageAvailableListener({ r -> onFrame(r) }, handler)
        showOverlayButton()
        LogBus.add("감지 시작 ${screenW}x$screenH")
        return START_STICKY
    }

    private fun startForegroundWithNotif() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("cap", "자동누르기", NotificationManager.IMPORTANCE_LOW))
        val notif = NotificationCompat.Builder(this, "cap")
            .setContentTitle("자동누르기 감지 중").setSmallIcon(android.R.drawable.ic_media_play).build()
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(1, notif)
    }

    private fun onFrame(r: ImageReader) {
        val image = try { r.acquireLatestImage() } catch (e: Exception) { null } ?: return
        try {
            val now = System.currentTimeMillis()
            if (!running || paused || adjusting || now - lastFrame < 400) return
            // 가로/세로 전환 시 탭 좌표 기준 갱신
            try {
                val b = getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
                if (b.width() != screenW || b.height() != screenH) {
                    screenW = b.width(); screenH = b.height()
                    Handler(Looper.getMainLooper()).post { repositionOverlay() }
                }
            } catch (e: Exception) {}
            lastFrame = now
            val plane = image.planes[0]
            val buf = plane.buffer; val rowStride = plane.rowStride; val pixStride = plane.pixelStride
            val w = image.width; val h = image.height
            val threshold = RoiStore.threshold(this)
            val cooldown = RoiStore.cooldownMs(this)
            var weaponTappedThisFrame = false
            for (roi in RoiStore.load(this)) {
                if (!roi.enabled) continue
                val cx = (roi.x * w).toInt(); val cy = (roi.y * h).toInt()
                val rad = if (roi.head || roi.id == "purple_big") max(12, min(w, h) / 18) else max(6, min(w, h) / 40)
                var total = 0; var vivid = 0; var blue = 0; var bright = 0; var pink = 0
                var yy = max(0, cy - rad)
                while (yy < min(h, cy + rad)) {
                    var xx = max(0, cx - rad)
                    while (xx < min(w, cx + rad)) {
                        val i = yy * rowStride + xx * pixStride
                        if (i + 2 < buf.capacity()) {
                            val red = buf.get(i).toInt() and 0xFF
                            val green = buf.get(i + 1).toInt() and 0xFF
                            val blueC = buf.get(i + 2).toInt() and 0xFF
                            total++
                            val mx = max(red, max(green, blueC)); val mn = min(red, min(green, blueC))
                            // 채도 높고 밝은 픽셀 = 파랑·노랑·보라·빨강·녹색 아이콘
                            if (mx > 110 && mx - mn > 70) vivid++
                            if (mx > 200 && mx - mn > 100) bright++
                            if (blueC > 90 && green > 70 && blueC > red + 20 && blueC >= green - 40) blue++ // 하늘색 포함
                            if (red > 130 && blueC > 80 && red > green + 30 && blueC > green + 5) pink++ // 분홍·보라 글로우
                        }
                        xx += 3
                    }
                    yy += 3
                }
                if (total == 0) continue
                val vividRatio = vivid.toFloat() / total
                val brightRatio = bright.toFloat() / total
                val blueRatio = blue.toFloat() / total
                val pinkRatio = pink.toFloat() / total
                // 모자얼굴 게이지 바: 얼굴 왼쪽으로 뻗은 바가 끝까지 하늘색으로 찼는지 측정
                var gaugeRatio = 0f
                if (roi.head) {
                    var gTotal = 0; var gBlue = 0
                    val gy = ((roi.y + 0.035f) * h).toInt()
                    var gx = ((roi.x - 0.135f) * w).toInt()
                    val gxEnd = ((roi.x - 0.015f) * w).toInt()
                    while (gx < gxEnd) {
                        var dy = -2
                        while (dy <= 2) {
                            val yy2 = gy + dy
                            if (gx in 0 until w && yy2 in 0 until h) {
                                val i = yy2 * rowStride + gx * pixStride
                                if (i + 2 < buf.capacity()) {
                                    val red = buf.get(i).toInt() and 0xFF
                                    val green = buf.get(i + 1).toInt() and 0xFF
                                    val blueC = buf.get(i + 2).toInt() and 0xFF
                                    gTotal++
                                    if (blueC > 110 && green > 90 && blueC > red + 30) gBlue++
                                }
                            }
                            dy += 2
                        }
                        gx += 3
                    }
                    if (gTotal > 0) gaugeRatio = gBlue.toFloat() / gTotal
                }
                // 무기칸: 테두리 색만으로는 누르지 않음. 활성화 글로우(밝기+채도 동시)가 강할 때만
                val ratio = when { roi.head -> gaugeRatio; roi.weapon -> brightRatio; else -> pinkRatio }
                // 게이지/활성화가 가득 찬 상태일 때만 클릭. 배경 수치(분홍16%·밝음16%)에서는 클릭 안 함
                val active = when {
                    roi.head -> gaugeRatio >= 0.85f
                    roi.weapon -> brightRatio >= max(threshold * 2.2f, 0.40f) && vividRatio >= 0.50f
                    else -> pinkRatio >= 0.25f && vividRatio >= 0.35f
                }
                if (now - lastLog >= 2000) {
                    Handler(Looper.getMainLooper()).post {
                        LogBus.add("${roi.label} 채도${(vividRatio*100).toInt()}% 밝음${(brightRatio*100).toInt()}% 파랑${(blueRatio*100).toInt()}% 분홍${(pinkRatio*100).toInt()}% ${if (active) "활성" else "대기"}")
                    }
                }
                wasActive[roi.id] = active
                metrics[roi.id] = "${roi.label} ${when { roi.head -> "게이지" + (gaugeRatio*100).toInt(); roi.id == "purple_big" -> "분홍" + (pinkRatio*100).toInt(); else -> "밝음" + (brightRatio*100).toInt() }}%${if (active) "●" else ""}"
                // 활성화가 유지되는 동안 쿨다운마다 다시 탭. 동시 탭 충돌 방지로 전체 간격 300ms
                val last = lastTap[roi.id] ?: 0L
                val roiCooldown = if (roi.head) max(cooldown, 10000L) else max(cooldown, 4000L)
                if (active && now - last >= roiCooldown && now - lastAnyTap >= 300 && !(roi.weapon && weaponTappedThisFrame)) {
                    lastAnyTap = now
                    if (roi.weapon) weaponTappedThisFrame = true
                    lastTap[roi.id] = now
                    val tx = roi.x * screenW; val ty = roi.y * screenH
                    Handler(Looper.getMainLooper()).post {
                        val svc = TapAccessibilityService.instance
                        if (svc == null) LogBus.add("${roi.label} 감지됐지만 접근성 꺼짐")
                        else { svc.tap(tx, ty); LogBus.add("${roi.label} 눌림 (${(ratio * 100).toInt()}%)") }
                    }
                }
            }
            if (now - lastLog >= 500) {
                val text = metrics.values.joinToString("  ")
                Handler(Looper.getMainLooper()).post { metricsTv?.text = text }
            }
            if (now - lastLog >= 2000) lastLog = now
        } finally { image.close() }
    }

    private fun overlayParams(x: Int, y: Int, w: Int, h: Int) = WindowManager.LayoutParams(
        w, h, x, y,
        if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private fun showOverlayButton() {
        if (!Settings.canDrawOverlays(this) || overlayBtn != null) return
        val wm = getSystemService(WindowManager::class.java)
        fun bigBtn(label: String, color: Int, action: () -> Unit) = Button(this).apply {
            text = label; textSize = 13f; setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xE6000000.toInt()); cornerRadius = 18f; setStroke(3, Color.WHITE)
            }
            setTextColor(color); setPadding(10, 4, 10, 4)
            setOnClickListener { action() }
        }
        val status = TextView(this).apply {
            text = "● 감지 중"; textSize = 11f; setTextColor(0xFF69F0AE.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD); gravity = Gravity.CENTER
            setShadowLayer(6f, 2f, 2f, Color.BLACK)
        }
        statusTv = status
        val pause = bigBtn("⏸ 멈춤", 0xFFFFEB3B.toInt()) { togglePause() }
        pauseBtn = pause
        val stop = bigBtn("■ 중단", 0xFFFF8A80.toInt()) { stopAll(); stopSelf() }
        val metricsView = TextView(this).apply {
            text = "수치 대기"; textSize = 9f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setShadowLayer(4f, 1f, 1f, Color.BLACK)
        }
        metricsTv = metricsView
        val tapTest = bigBtn("탭테스트", 0xFF80D8FF.toInt()) {
            val svc = TapAccessibilityService.instance
            if (svc == null) LogBus.add("탭 테스트 실패: 접근성 꺼짐")
            else { svc.tap(screenW * 0.786f, screenH * 0.565f); LogBus.add("탭 테스트: 분홍보라 위치") }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(pause, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
            addView(stop, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x99000000.toInt()); cornerRadius = 20f; setStroke(3, Color.WHITE)
            }
            setPadding(8, 4, 8, 8)
            addView(status, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 30))
            addView(metricsView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 26))
            addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(tapTest, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 44))
        }
        overlayBtn = box
        val landscape = screenW > screenH
        val bw = if (landscape) 460 else 360; val bh = if (landscape) 168 else 160
        val saved = RoiStore.overlayPos(this)
        wm.addView(box, overlayParams(saved?.first ?: 24, saved?.second ?: if (landscape) 24 else 120, bw, bh))
        attachLongDrag(box); attachLongDrag(status); attachLongDrag(pause); attachLongDrag(stop); attachLongDrag(tapTest)
        refreshMarkers()
    }

    // 롱탭(400ms) 후 끌어서 오버레이 이동, 위치 저장. 짧은 탭은 버튼 클릭 그대로
    private fun attachLongDrag(view: View) {
        view.isClickable = true
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragging = false
        val handler = Handler(Looper.getMainLooper())
        var longPress: Runnable? = null
        view.setOnTouchListener { _, ev ->
            val box = overlayBtn ?: return@setOnTouchListener false
            val params = box.layoutParams as? WindowManager.LayoutParams ?: return@setOnTouchListener false
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY; startX = params.x; startY = params.y; dragging = false
                    longPress = Runnable { dragging = true; statusTv?.text = "⠿ 이동 중"; LogBus.add("오버레이 이동 시작") }
                    handler.postDelayed(longPress!!, 400); false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (dragging) {
                        params.x = (startX + (ev.rawX - downX).toInt()).coerceIn(0, max(0, screenW - params.width))
                        params.y = (startY + (ev.rawY - downY).toInt()).coerceIn(0, max(0, screenH - params.height))
                        try { getSystemService(WindowManager::class.java).updateViewLayout(box, params) } catch (e: Exception) {}
                        true
                    } else false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    longPress?.let { handler.removeCallbacks(it) }
                    if (dragging) {
                        RoiStore.saveOverlayPos(this, params.x, params.y)
                        statusTv?.text = if (paused) "⏸ 멈춤 중" else "● 감지 중"
                        LogBus.add("오버레이 위치 저장"); dragging = false; true
                    } else false
                }
                else -> false
            }
        }
    }

    private fun togglePause() {
        paused = !paused
        if (!paused) { wasActive.clear(); lastTap.clear() }
        pauseBtn?.text = if (paused) "▶ 재개" else "⏸ 멈춤"
        pauseBtn?.setTextColor(if (paused) 0xFF69F0AE.toInt() else 0xFFFFEB3B.toInt())
        statusTv?.text = if (paused) "⏸ 멈춤 중 (감지·탭 안 함)" else "● 감지 중"
        statusTv?.setTextColor(if (paused) 0xFFFFEB3B.toInt() else 0xFF69F0AE.toInt())
        LogBus.add(if (paused) "일시멈춤" else "재개")
    }

    private fun repositionOverlay() {
        val btn = overlayBtn ?: return
        val wm = getSystemService(WindowManager::class.java)
        val landscape = screenW > screenH
        val params = btn.layoutParams as? WindowManager.LayoutParams ?: return
        params.width = if (landscape) 460 else 360
        params.height = if (landscape) 168 else 160
        if (RoiStore.overlayPos(this) == null) { params.x = 24; params.y = if (landscape) 24 else 120 }
        try { wm.updateViewLayout(btn, params) } catch (e: Exception) {}
        refreshMarkers()
    }

    private fun refreshMarkers() {
        val wm = getSystemService(WindowManager::class.java)
        markers.forEach { try { wm.removeView(it) } catch (e: Exception) {} }
        markers.clear()
        if (!running || !Settings.canDrawOverlays(this)) return
        LogBus.add(if (adjusting) "위치 조정 켬: 표시를 끌어 아이콘 위에 맞추세요" else "감지 위치 표시 중")
        val rois = RoiStore.load(this)
        for (roi in rois) {
            val tv = TextView(this).apply {
                text = roi.label; setTextColor(0xCCFFFFFF.toInt()); textSize = 9f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setShadowLayer(6f, 2f, 2f, Color.BLACK)
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(0x33FF1744.toInt()); setStroke(3, 0x88FFFFFF.toInt())
                }
                gravity = Gravity.CENTER
            }
            val size = 100
            // 표시 마커가 실제 탭 위치보다 오른쪽에 보여 표시만 화면 너비 4% 왼쪽으로 보정 (탭 좌표 유지)
            val markerOffsetX = (screenW * 0.04f).toInt()
            val params = overlayParams((roi.x * screenW).toInt() - size / 2 - markerOffsetX, (roi.y * screenH).toInt() - size / 2, size, size)
            var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
            tv.setOnTouchListener { _, ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY; startX = params.x; startY = params.y; true }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = (startX + (ev.rawX - downX).toInt()).coerceIn(-size/2, screenW - size/2)
                        params.y = (startY + (ev.rawY - downY).toInt()).coerceIn(-size/2, screenH - size/2)
                        wm.updateViewLayout(tv, params); true
                    }
                    MotionEvent.ACTION_UP -> {
                        roi.x = ((params.x + size / 2 + markerOffsetX).toFloat() / screenW).coerceIn(0f, 1f)
                        roi.y = ((params.y + size / 2).toFloat() / screenH).coerceIn(0f, 1f)
                        RoiStore.save(this, rois); LogBus.add("${roi.label} 위치 저장 x${"%.3f".format(roi.x)} y${"%.3f".format(roi.y)}"); true
                    }
                    else -> false
                }
            }
            markers.add(tv); wm.addView(tv, params)
        }
    }

    private fun stopAll() {
        running = false; paused = false
        val wm = getSystemService(WindowManager::class.java)
        overlayBtn?.let { try { wm.removeView(it) } catch (e: Exception) {} }; overlayBtn = null
        markers.forEach { try { wm.removeView(it) } catch (e: Exception) {} }; markers.clear()
        try { display?.release() } catch (e: Exception) {}
        try { reader?.close() } catch (e: Exception) {}
        try { projection?.stop() } catch (e: Exception) {}
        thread?.quitSafely()
        if (instance === this) instance = null
        LogBus.add("감지 중지")
    }

    override fun onDestroy() { stopAll(); super.onDestroy() }

    companion object {
        const val ACTION_STOP = "stop"; const val ACTION_ADJUST = "adjust"
        @Volatile var instance: CaptureService? = null
    }
}
