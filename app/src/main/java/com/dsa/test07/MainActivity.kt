package com.dsa.test07

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.*

class MainActivity : Activity() {
    private lateinit var logView: TextView
    private lateinit var statusView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "dev" } catch (_: Exception) { "dev" }
        val root = ScrollView(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(36, 36, 36, 36) }
        root.addView(col)

        col.addView(TextView(this).apply { text = "제2의나라 자동누르기 $ver"; textSize = 20f })
        statusView = TextView(this).also { col.addView(it) }
        col.addView(TextView(this).apply {
            text = "1) 접근성 2) 오버레이 3) 시작(화면공유)\n※ 감지 중 마커 자동 숨김. [◎]로 위치 조정 후 [완료]\n※ 중간·우측 무기 클릭 후 지정 시간 뒤 무기왼쪽 자동 복귀"
        })

        fun addBtn(label: String, onClick: () -> Unit) {
            col.addView(Button(this).apply { text = label; setOnClickListener { onClick() } })
        }
        addBtn("업데이트 확인") { Updater.check(this, true) }
        addBtn("접근성 설정 열기") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        addBtn("오버레이 허용 열기") { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        addBtn("시작 (화면공유)") {
            @Suppress("DEPRECATION") startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 100)
        }
        addBtn("중지") {
            startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
            refreshStatus()
        }
        addBtn("위치 조정 켜기/끄기") {
            if (CaptureService.instance == null) Toast.makeText(this, "먼저 시작하세요", Toast.LENGTH_SHORT).show()
            else startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_ADJUST))
        }
        addBtn("좌표 기본값 초기화") {
            RoiStore.resetPositions(this); reloadOverlay()
            Toast.makeText(this, "기본 좌표로 초기화됨", Toast.LENGTH_SHORT).show()
        }

        col.addView(TextView(this).apply { text = "\n감지 항목 설정" })
        RoiStore.load(this).forEach { roi ->
            col.addView(CheckBox(this).apply {
                text = "${roi.label} (${"%.3f".format(roi.x)}, ${"%.3f".format(roi.y)})"
                isChecked = roi.enabled
                setOnCheckedChangeListener { _, c -> RoiStore.setEnabled(this@MainActivity, roi.id, c) }
            })
        }

        fun addSlider(title: String, max: Int, init: Int, fmt: (Int) -> String, onSet: (Int) -> Unit) {
            val tv = TextView(this).apply { text = "\n$title: ${fmt(init)}" }
            col.addView(tv)
            col.addView(SeekBar(this).apply {
                this.max = max; progress = init.coerceIn(0, max)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { tv.text = "\n$title: ${fmt(p)}"; onSet(p) }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            })
        }
        addSlider("감지 임계치 (낮을수록 예민)", 40, ((RoiStore.threshold(this) - 0.20f) * 100).toInt(), { "${20 + it}%" }) {
            RoiStore.setThreshold(this, 0.20f + it / 100f)
        }
        addSlider("개별 쿨다운", 45, ((RoiStore.cooldownMs(this) - 500L) / 100L).toInt(), { "${"%.1f".format((500 + it * 100) / 1000f)}초" }) {
            RoiStore.setCooldownMs(this, 500L + it * 100L)
        }
        addSlider("중간·우측 후 왼쪽 복귀 대기", 25, ((RoiStore.weaponReturnDelayMs(this) - 500L) / 100L).toInt(), { "${"%.1f".format((500 + it * 100) / 1000f)}초" }) {
            RoiStore.setWeaponReturnDelayMs(this, 500L + it * 100L)
        }
        addSlider("오버레이 투명도", 80, ((RoiStore.overlayAlpha(this) - 0.20f) * 100).toInt(), { "${20 + it}%" }) {
            RoiStore.setOverlayAlpha(this, 0.20f + it / 100f); reloadOverlay()
        }
        addSlider("오버레이 크기", 65, ((RoiStore.overlayScale(this) - 0.65f) * 100).toInt(), { "${65 + it}%" }) {
            RoiStore.setOverlayScale(this, 0.65f + it / 100f); reloadOverlay()
        }

        col.addView(TextView(this).apply { text = "\n로그" })
        logView = TextView(this).also { col.addView(it) }
        setContentView(root)
        LogBus.listener = { runOnUiThread { logView.text = LogBus.lines.joinToString("\n"); refreshStatus() } }
        logView.text = LogBus.lines.joinToString("\n")
        Updater.check(this, false)
    }

    private fun reloadOverlay() {
        if (CaptureService.instance?.running == true)
            startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_RELOAD_OVERLAY))
    }

    override fun onResume() { super.onResume(); refreshStatus() }

    private fun refreshStatus() {
        val acc = TapAccessibilityService.instance != null
        val ov = Settings.canDrawOverlays(this)
        val run = CaptureService.instance?.running == true
        statusView.text = "접근성 ${if (acc) "켬" else "끔"} · 오버레이 ${if (ov) "허용" else "미허용"} · 감지 ${if (run) "중" else "중지"}"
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
