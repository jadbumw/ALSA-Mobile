package com.aliothmoon.maafw.update

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import com.aliothmoon.maafw.MaaDispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/**
 * 自更新源配置
 *
 * 上游 ALAS-AOS 的发布产物包名是 `io.github.shinarin.alasaos`，与本应用
 * `com.alsamobile` 不同、签名也不同，装不进本应用（PackageManager 会拒）。
 * 因此这里指向本应用自己的发布仓库，资产名按本应用的命名规范匹配：
 * 每个 ABI 一个包 [ALAS-Mobile-<tag>-<abi>.apk]，按设备首选 ABI 选包。
 *
 * 仓库在 GitHub 上，国内直连不稳，所以“查最新版”和“下载 APK”都带镜像回退：
 * 先试官方地址，失败再依次换下面的 gh 镜像前缀（拼在完整 URL 前面）。
 * 下载中途断了的话，下一个源会带 Range 续传（.part 文件保留）。
 */
const val GITHUB_REPO = "jadbumw/ALSA-Mobile"
const val GITHUB_LATEST_RELEASE_URL = "https://api.github.com/repos/$GITHUB_REPO/releases/latest"

/** 发布资产命名规范：<prefix><tag>-<abi>.apk（如 ALAS-Mobile-v1.0.2-arm64-v8a.apk） */
const val GITHUB_RELEASE_ASSET_PREFIX = "ALAS-Mobile-"

/** 本应用发货的两种 ABI（与 build-logic 的 SHIPPED_ABIS 对应） */
private val SHIPPED_ABIS = listOf("arm64-v8a", "x86_64")

/** 查询 release 元数据的镜像前缀（拼在 API URL 前面）；官方 API 排在最前 */
val GITHUB_API_MIRROR_PREFIXES = listOf(
    "https://gh-proxy.com/",
    "https://ghfast.top/",
    "https://ghproxy.net/",
    "https://hk.gh-proxy.com/",
)

/** 下载 APK 资产的镜像前缀（拼在 asset 直链前面）；官方地址排在最前 */
val GITHUB_DOWNLOAD_MIRROR_PREFIXES = listOf(
    "https://gh-proxy.com/",
    "https://ghfast.top/",
    "https://ghproxy.net/",
    "https://gh.llkk.cc/",
    "https://github.moeyy.xyz/",
    "https://hk.gh-proxy.com/",
)

/** 从设备支持的 ABI 列表里挑一个本应用有包的架构（设备首选项优先） */
internal fun pickUpdateAbi(supportedAbis: List<String>): String? =
    supportedAbis.firstOrNull { it in SHIPPED_ABIS }

/** 把官方 URL 展开成候选列表：官方地址 + 各镜像前缀 */
internal fun withMirrorPrefixes(url: String, prefixes: List<String>): List<String> =
    (listOf(url) + prefixes.map { it + url }).distinct()

class GithubAppUpdateSource(
    private val context: Context,
    private val endpoint: String = GITHUB_LATEST_RELEASE_URL,
    private val abiProvider: () -> String? = { pickUpdateAbi(Build.SUPPORTED_ABIS.toList()) },
) : AppUpdateSource {

    override suspend fun fetchLatestRelease(): AppRelease = withContext(MaaDispatchers.IO) {
        val abi = abiProvider()
            ?: throw AppUpdateException(
                AppUpdateError.NO_ASSET,
                "Unsupported ABI: ${Build.SUPPORTED_ABIS.joinToString()}",
            )
        var lastError: AppUpdateException? = null
        for (url in withMirrorPrefixes(endpoint, GITHUB_API_MIRROR_PREFIXES)) {
            try {
                val connection = openGet(url)
                val body = try {
                    connection.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    connection.disconnect()
                }
                return@withContext parseGithubRelease(body, GITHUB_RELEASE_ASSET_PREFIX, abi)
            } catch (error: AppUpdateException) {
                lastError = error
                Timber.w("update check via %s failed: %s", url, error.message)
            } catch (error: Exception) {
                lastError = AppUpdateException(AppUpdateError.NETWORK, error.message)
                Timber.w(error, "update check via %s failed", url)
            }
        }
        throw lastError ?: AppUpdateException(AppUpdateError.NETWORK, "No update endpoint reachable")
    }

    override suspend fun download(
        release: AppRelease,
        onProgress: (Long, Long) -> Unit,
    ): File = withContext(MaaDispatchers.IO) {
        val safeTag = release.tagName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val abi = abiProvider() ?: "generic"
        val directory = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(directory, "ALAS-Mobile-$safeTag-$abi.apk")
        val partial = File(directory, "$safeTag.part")

        var lastError: Exception? = null
        for (url in withMirrorPrefixes(release.downloadUrl, GITHUB_DOWNLOAD_MIRROR_PREFIXES)) {
            try {
                downloadFrom(url, partial, target, release.size, onProgress)
                return@withContext target
            } catch (error: Exception) {
                lastError = error
                Timber.w("update download via %s failed: %s", url, error.message)
            }
        }
        partial.delete()
        throw when (lastError) {
            is AppUpdateException -> lastError
            null -> AppUpdateException(AppUpdateError.NETWORK, "No download endpoint reachable")
            else -> AppUpdateException(AppUpdateError.NETWORK, lastError.message)
        }
    }

    /**
     * 从一个源把 APK 下到 [partial]，完整后改名到 [target]
     *
     * 已有 .part 时带 Range 续传：206 追加写，200（源不支持 Range）从头写。
     * 源返回的大小与 release 记录的 [expectedSize] 对不上（比如镜像站返回了 HTML 拦截页）时直接判失败，
     * 免得把坏内容写进 .part 再被后面的源接着续传出坏包。
     */
    private fun downloadFrom(
        url: String,
        partial: File,
        target: File,
        expectedSize: Long,
        onProgress: (Long, Long) -> Unit,
    ) {
        var existing = if (partial.isFile) partial.length() else 0L
        if (expectedSize > 0 && existing >= expectedSize) {
            // .part 已经够长：要么其实下完了（上一次改名失败），要么是坏文件——都重下
            partial.delete()
            existing = 0L
        }
        val connection = openConnection(url)
        try {
            if (existing > 0) connection.setRequestProperty("Range", "bytes=$existing-")
            val code = connection.responseCode
            if (code !in 200..299) {
                throw AppUpdateException(AppUpdateError.NETWORK, "HTTP $code @ $url")
            }
            val append = existing > 0 && code == 206
            val start = if (append) existing else 0L
            val contentLength = connection.contentLengthLong
            val total = when {
                append && contentLength > 0 -> start + contentLength
                contentLength > 0 -> contentLength
                else -> expectedSize
            }
            if (expectedSize > 0 && contentLength > 0 && total != expectedSize) {
                throw AppUpdateException(
                    AppUpdateError.NETWORK,
                    "Unexpected size $total (expected $expectedSize) @ $url",
                )
            }
            onProgress(start, total)
            var downloaded = start
            connection.inputStream.use { input ->
                FileOutputStream(partial, append).use { output ->
                    val buffer = ByteArray(DOWNLOAD_BUFFER_SIZE)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        downloaded += count
                        onProgress(downloaded, total)
                    }
                }
            }
            val finalSize = partial.length()
            if (expectedSize > 0 && finalSize != expectedSize) {
                throw AppUpdateException(AppUpdateError.NETWORK, "Incomplete download $finalSize/$expectedSize")
            }
            if (target.exists() && !target.delete()) {
                throw AppUpdateException(AppUpdateError.INSTALL_FAILED, "Cannot replace download")
            }
            if (!partial.renameTo(target)) {
                throw AppUpdateException(AppUpdateError.INSTALL_FAILED, "Cannot finalize download")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun openConnection(url: String): HttpURLConnection {
        val target = URL(url)
        val connection = target.openConnection(systemProxy(target)) as HttpURLConnection
        connection.instanceFollowRedirects = true
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.setRequestProperty("User-Agent", "ALAS-Mobile-Android")
        return connection
    }

    private fun openGet(url: String): HttpURLConnection {
        val connection = openConnection(url)
        if (connection.responseCode !in 200..299) {
            val code = connection.responseCode
            connection.disconnect()
            throw AppUpdateException(AppUpdateError.NETWORK, "HTTP $code")
        }
        return connection
    }

    private fun systemProxy(url: URL): Proxy {
        if (!url.host.endsWith("github.com", ignoreCase = true)) return Proxy.NO_PROXY
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return Proxy.NO_PROXY
        val info = runCatching { connectivity.defaultProxy }.getOrNull() ?: return Proxy.NO_PROXY
        val host = info.host?.takeIf { it.isNotBlank() } ?: return Proxy.NO_PROXY
        if (info.port <= 0) return Proxy.NO_PROXY
        return Proxy(Proxy.Type.HTTP, InetSocketAddress(host, info.port))
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 8_000
        const val READ_TIMEOUT_MS = 30_000
        const val DOWNLOAD_BUFFER_SIZE = 64 * 1024
    }
}

internal fun parseGithubRelease(
    json: String,
    assetPrefix: String = GITHUB_RELEASE_ASSET_PREFIX,
    abi: String = SHIPPED_ABIS.first(),
): AppRelease {
    val root = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrElse {
        throw AppUpdateException(AppUpdateError.NO_ASSET, "Invalid release JSON")
    } ?: throw AppUpdateException(AppUpdateError.NO_ASSET, "Invalid release object")
    val tag = root["tag_name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        ?: throw AppUpdateException(AppUpdateError.NO_ASSET, "Missing tag_name")
    val expectedName = "$assetPrefix$tag-$abi.apk"
    val assets = root["assets"] as? JsonArray
        ?: throw AppUpdateException(AppUpdateError.NO_ASSET, "Missing assets")
    for (element in assets) {
        val asset = element as? JsonObject ?: continue
        if (asset["name"]?.jsonPrimitive?.contentOrNull != expectedName) continue
        val url = asset["browser_download_url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw AppUpdateException(AppUpdateError.NO_ASSET, "Missing download URL")
        val size = asset["size"]?.jsonPrimitive?.longOrNull ?: 0
        if (size <= 0) throw AppUpdateException(AppUpdateError.NO_ASSET, "Invalid asset size")
        return AppRelease(tagName = tag, downloadUrl = url, size = size)
    }
    throw AppUpdateException(AppUpdateError.NO_ASSET, "No $abi APK for $tag")
}