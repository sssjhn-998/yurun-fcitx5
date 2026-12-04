package org.fcitx.fcitx5.android.yurun

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.core.reloadPinyinDict
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.pinyin.PinyinDictManager
import org.fcitx.fcitx5.android.data.pinyin.dict.LibIMEDictionary
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class RemoteDictItem(
    val id: String,
    val title: String,
    val desc: String,
    val sizeLabel: String,
    val fileName: String,
    val downloadUrl: String,
    val prebuiltAssetName: String? = null
)

object YuRunDictCenter {

    private val CN_MIRRORS = listOf(
        "https://ghfast.top/",
        "https://gh-proxy.com/",
        "https://ghproxy.net/",
        "https://mirror.ghproxy.com/"
    )

    val ONLINE_DICTS = listOf(
        RemoteDictItem(
            id = "custom_sogou",
            title = "搜狗/综合超级大词库",
            desc = "覆盖海量日常高频词、地名、人名、成语与流行语（强烈推荐）",
            sizeLabel = "28.3 MB",
            fileName = "sogou_super.dict",
            downloadUrl = "https://github.com/wuhgit/CustomPinyinDictionary/releases/download/assets/CustomPinyinDictionary_Fcitx.dict"
        ),
        RemoteDictItem(
            id = "zhwiki",
            title = "中文维基百科全量词库",
            desc = "近 50 万专业词条、科技、历史、地理与影视全覆盖",
            sizeLabel = "34.2 MB",
            fileName = "zhwiki.dict",
            downloadUrl = "https://github.com/felixonmars/fcitx5-pinyin-zhwiki/releases/download/0.3.1/zhwiki-20261018.dict"
        ),
        RemoteDictItem(
            id = "zhwiktionary",
            title = "汉语词典 & 成语俗语词库",
            desc = "现代常用书面语、成语与俗语（已随安装包预置）",
            sizeLabel = "5.0 MB",
            fileName = "zhwiktionary.dict",
            downloadUrl = "https://github.com/felixonmars/fcitx5-pinyin-zhwiki/releases/download/0.3.1/zhwiktionary-20261018.dict",
            prebuiltAssetName = "zhwiktionary.dict"
        ),
        RemoteDictItem(
            id = "moegirl",
            title = "萌娘百科 & 影视游戏热词",
            desc = "年轻人高频聊天词、游戏、动漫与网络热梗（已随安装包预置）",
            sizeLabel = "2.7 MB",
            fileName = "moegirl.dict",
            downloadUrl = "https://github.com/outloudvi/mw2fcitx/releases/download/20261024/moegirl.dict",
            prebuiltAssetName = "moegirl.dict"
        ),
        RemoteDictItem(
            id = "web_slang",
            title = "2026 网络热词与流行语",
            desc = "最新网络流行词条，极致轻巧（已随安装包预置）",
            sizeLabel = "10 KB",
            fileName = "web_slang.dict",
            downloadUrl = "https://github.com/felixonmars/fcitx5-pinyin-zhwiki/releases/download/0.3.1/web-slang-20261018.dict",
            prebuiltAssetName = "web_slang.dict"
        )
    )

    fun isInstalled(fileName: String): Boolean {
        val baseName = fileName.removeSuffix(".dict")
        return PinyinDictManager.listDictionaries().any {
            it.name.equals(baseName, ignoreCase = true)
        }
    }

    /**
     * 首次启动自动将随包预置的常用中文词库导入 Fcitx5 拼音引擎
     */
    suspend fun installPrebuiltDictsIfNeeded(context: Context): Int = withContext(Dispatchers.IO) {
        var importedCount = 0
        val assetFiles = runCatching { context.assets.list("prebuilt_dicts")?.toList().orEmpty() }.getOrDefault(emptyList())
        if (assetFiles.isEmpty()) return@withContext 0

        assetFiles.filter { it.endsWith(".dict", ignoreCase = true) }.forEach { name ->
            if (!isInstalled(name)) {
                runCatching {
                    context.assets.open("prebuilt_dicts/$name").use { stream ->
                        PinyinDictManager.importFromInputStream(stream, name).getOrThrow()
                        importedCount++
                    }
                }
            }
        }
        if (importedCount > 0) {
            triggerFcitxReload()
        }
        importedCount
    }

    suspend fun downloadAndInstall(
        context: Context,
        item: RemoteDictItem,
        useCnMirrors: Boolean = true,
        customProxy: String = "",
        onRoute: (String) -> Unit = {},
        onProgress: (Int) -> Unit
    ): Result<LibIMEDictionary> = withContext(Dispatchers.IO) {
        val routes = buildList {
            if (customProxy.isNotBlank()) add("自定义加速" to (customProxy.trim().trimEnd('/') + "/" + item.downloadUrl))
            if (useCnMirrors) CN_MIRRORS.forEachIndexed { idx, m -> add("国内高速线路 ${idx + 1}" to (m + item.downloadUrl)) }
            add("GitHub 直连" to item.downloadUrl)
        }

        val tempFile = File(context.cacheDir, item.fileName)
        var lastError = "下载失败"
        for ((routeName, url) in routes) {
            withContext(Dispatchers.Main) { onRoute(routeName) }
            val dl = downloadSingleRoute(url, tempFile, onProgress)
            if (dl.isSuccess) {
                val imported = PinyinDictManager.importFromFile(tempFile)
                tempFile.delete()
                if (imported.isSuccess) {
                    triggerFcitxReload()
                }
                return@withContext imported
            }
            lastError = dl.exceptionOrNull()?.message ?: lastError
        }
        tempFile.delete()
        Result.failure(IOException(lastError))
    }

    fun deleteUserDict(fileName: String): Boolean {
        val baseName = fileName.removeSuffix(".dict")
        val target = PinyinDictManager.listDictionaries()
            .filterIsInstance<LibIMEDictionary>()
            .firstOrNull { it.name.equals(baseName, ignoreCase = true) }
            ?: return false
        val ok = target.file.delete()
        if (ok) triggerFcitxReload()
        return ok
    }

    private fun triggerFcitxReload() {
        runCatching {
            FcitxDaemon.getFirstConnectionOrNull()?.runIfReady {
                reloadPinyinDict()
            }
        }
    }

    private suspend fun downloadSingleRoute(
        urlStr: String,
        outFile: File,
        onProgress: (Int) -> Unit
    ): Result<File> {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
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
            conn.inputStream.use { input ->
                FileOutputStream(outFile).use { output ->
                    val buf = ByteArray(16384)
                    var done = 0L
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        output.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = ((done * 100) / total).toInt().coerceIn(0, 100)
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
            if (outFile.length() < 1024L) {
                return Result.failure(IOException("下载文件过小，自动切换线路"))
            }
            Result.success(outFile)
        } catch (e: Exception) {
            Result.failure(IOException(e.message ?: "连接超时", e))
        }
    }
}
