package com.dsa.test07

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

object Updater {
    private const val API = "https://api.github.com/repos/mdkdw1-ui/test07/releases/latest"

    fun check(activity: Activity, manual: Boolean) {
        thread {
            try {
                val conn = URL(API).openConnection() as HttpURLConnection
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.setRequestProperty("User-Agent", "test07")
                conn.connectTimeout = 10000; conn.readTimeout = 10000
                if (conn.responseCode != 200) throw Exception("HTTP ${conn.responseCode}")
                val json = JSONObject(conn.inputStream.bufferedReader().readText())
                val tag = json.optString("tag_name").removePrefix("v")
                val assets = json.optJSONArray("assets")
                var apkUrl = ""
                if (assets != null) for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.optString("name").endsWith(".apk")) apkUrl = a.optString("browser_download_url")
                }
                val current = activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "0"
                activity.runOnUiThread {
                    if (apkUrl.isNotEmpty() && isNewer(tag, current)) {
                        AlertDialog.Builder(activity)
                            .setTitle("새 버전 $tag")
                            .setMessage("지금 $current 입니다. 다운로드해 설치하시겠습니까?")
                            .setPositiveButton("다운로드·설치") { _, _ -> download(activity, apkUrl) }
                            .setNegativeButton("나중에", null).show()
                    } else if (manual) Toast.makeText(activity, "최신 버전입니다 ($current)", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                if (manual) activity.runOnUiThread {
                    Toast.makeText(activity, "업데이트 확인 실패: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun isNewer(remote: String, current: String): Boolean {
        val r = remote.split(".").map { it.toIntOrNull() ?: 0 }
        val c = current.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(r.size, c.size)) {
            val rv = r.getOrElse(i) { 0 }; val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    private fun download(activity: Activity, url: String) {
        Toast.makeText(activity, "다운로드 중…", Toast.LENGTH_SHORT).show()
        thread {
            try {
                val file = File(activity.cacheDir, "update.apk")
                var u = url; var hops = 0
                while (true) {
                    val conn = URL(u).openConnection() as HttpURLConnection
                    conn.instanceFollowRedirects = false
                    conn.setRequestProperty("User-Agent", "test07")
                    conn.connectTimeout = 15000; conn.readTimeout = 30000
                    val code = conn.responseCode
                    if (code in 300..399 && hops < 5) {
                        u = conn.getHeaderField("Location") ?: throw Exception("리다이렉트 없음"); hops++; continue
                    }
                    if (code != 200) throw Exception("HTTP $code")
                    conn.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
                    break
                }
                activity.runOnUiThread { install(activity, file) }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    Toast.makeText(activity, "다운로드 실패: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun install(activity: Activity, file: File) {
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(activity, "설치 허용을 켜고 다시 업데이트를 눌러주세요", Toast.LENGTH_LONG).show()
            activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            return
        }
        val uri = FileProvider.getUriForFile(activity, activity.packageName + ".fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activity.startActivity(intent)
    }
}
