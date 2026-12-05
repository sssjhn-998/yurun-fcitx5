package org.fcitx.fcitx5.android.yurun

import android.content.Context
import android.content.Intent
import android.os.Environment
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class YuRunReleaseInfo(
    val tagName: String,
    val versionName: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val apkFileName: String
)

object YuRunUpdater {

    const val DEFAULT_REPO = "sssjhn-998/yurun-fcitx5"
    const val CURRENT_VERSION = "2.3.4"

    private val CN_MIRRORS = listOf(
        "https://ghfast.top/",
        "https://gh-proxy.com/",
        "https://ghproxy.net/",
        "https://mirror.ghproxy.com/"
    )

    suspend fun checkLatestRelease(
        repo: String = DEFAULT_REPO,
        useCnMirrors: Boolean = true,
        customProxy: String = ""
    ): Result<YuRunReleaseInfo> = withContext(Dispatchers.IO) {
        val cleanRepo = repo.trim().trim('/')
        val manifestRawUrl = "https://github.com/$cleanRepo/releases/latest/download/latest.json"

        val candidates = buildList {
            if (customProxy.isNotBlank()) add(normProxy(customProxy) + manifestRawUrl)
            if (useCnMirrors) CN_MIRRORS.forEach { add(it + manifestRawUrl) }
        }
        for (url in candidates) {
            val info = tryFetchManifest(url)
            if (info != null) return@withContext Result.success(info)
        }

        // Fallback to GitHub Releases API
        try {
            val conn = (URL("https://api.github.com/repos/$cleanRepo/releases/latest").openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 12_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "YuRun-Fcitx5-Android")
            }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            conn.disconnect()
            if (code !in 200..299) return@withContext Result.failure(IOException("检查更新失败（HTTP $code）"))

            val json = JSONObject(body)
            val tag = json.optString("tag_name", "").trim()
            val ver = tag.removePrefix("v").removePrefix("V")
            val notes = json.optString("body", "").ifBlank { "常规优化与体验提升" }
            val assets = json.optJSONArray("assets")
            var apkUrl = ""
            var apkName = "yurun-fcitx5-$tag.apk"
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val n = a.optString("name", "")
                    if (n.endsWith(".apk", ignoreCase = true)) {
                        apkName = n
                        apkUrl = a.optString("browser_download_url", "")
                        break
                    }
                }
            }
            if (apkUrl.isBlank()) return@withContext Result.failure(IOException("该版本未附带 APK"))
            Result.success(YuRunReleaseInfo(tag, ver, notes, apkUrl, apkName))
        } catch (e: Exception) {
            Result.failure(IOException("检查更新失败：${e.message ?: "请检查网络"}", e))
        }
    }

    private fun tryFetchManifest(url: String): YuRunReleaseInfo? {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 10_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "YuRun-Fcitx5-Android")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                return null
            }
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
            conn.disconnect()
            if (!text.startsWith("{")) return null
            val o = JSONObject(text)
            val tag = o.optString("tagName", "").trim()
            val apkUrl = o.optString("apkDownloadUrl", "").trim()
            if (tag.isBlank() || apkUrl.isBlank()) return null
            YuRunReleaseInfo(
                tagName = tag,
                versionName = o.optString("versionName", tag.removePrefix("v")),
                releaseNotes = o.optString("releaseNotes", "体验优化"),
                apkDownloadUrl = apkUrl,
                apkFileName = o.optString("apkFileName", "yurun-fcitx5-$tag.apk")
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun downloadApk(
        context: Context,
        downloadUrl: String,
        useCnMirrors: Boolean = true,
        customProxy: String = "",
        onRoute: (String) -> Unit = {},
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val routes = buildList {
            if (customProxy.isNotBlank()) add("自定义加速" to (normProxy(customProxy) + downloadUrl))
            if (useCnMirrors) CN_MIRRORS.forEachIndexed { idx, p -> add("国内高速线路 ${idx + 1}" to (p + downloadUrl)) }
            add("GitHub 直连" to downloadUrl)
        }
        var lastErr = "下载失败"
        for ((name, url) in routes) {
            withContext(Dispatchers.Main) { onRoute(name) }
            val res = tryDownload(context, url, onProgress)
            if (res.isSuccess) return@withContext res
            lastErr = res.exceptionOrNull()?.message ?: lastErr
        }
        Result.failure(IOException(lastErr))
    }

    private suspend fun tryDownload(
        context: Context,
        targetUrl: String,
        onProgress: (Int) -> Unit
    ): Result<File> {
        return try {
            val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "YuRun-Fcitx5-Android")
            }
            if (conn.responseCode !in 200..299) {
                val c = conn.responseCode
                conn.disconnect()
                return Result.failure(IOException("HTTP $c"))
            }
            val total = conn.contentLengthLong
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.cacheDir
            if (!dir.exists()) dir.mkdirs()
            val partFile = File(dir, "yurun-fcitx5-update.apk.part")
            val outFile = File(dir, "yurun-fcitx5-update.apk")
            if (partFile.exists()) partFile.delete()
            if (outFile.exists()) outFile.delete()

            var downloaded = 0L
            conn.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    val buf = ByteArray(16384)
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        output.write(buf, 0, n)
                        downloaded += n
                        if (total > 0) {
                            val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                withContext(Dispatchers.Main) { onProgress(pct) }
                            }
                        }
                    }
                    output.flush()
                }
            }
            conn.disconnect()
            if (total > 0 && downloaded != total) {
                partFile.delete()
                return Result.failure(IOException("下载未完整（$downloaded/$total），自动切换下一线路"))
            }
            if (partFile.length() < 5_000_000L) {
                partFile.delete()
                return Result.failure(IOException("文件不完整，自动切换下一线路"))
            }
            if (!partFile.renameTo(outFile)) {
                partFile.copyTo(outFile, overwrite = true)
                partFile.delete()
            }
            Result.success(outFile)
        } catch (e: Exception) {
            Result.failure(IOException(e.message ?: "连接超时", e))
        }
    }

    fun installApk(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.yurun.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    fun isNewer(remote: String, current: String = CURRENT_VERSION): Boolean {
        val r = remote.split(".").mapNotNull { it.toIntOrNull() }
        val c = current.split(".").mapNotNull { it.toIntOrNull() }
        val len = maxOf(r.size, c.size)
        for (i in 0 until len) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv > cv) return true
            if (rv < cv) return false
        }
        return false
    }

    private fun normProxy(p: String) = p.trim().trimEnd('/') + "/"
}
