package com.tyco.fapiao_box.service

import com.tyco.fapiao_box.BuildConfig
import com.tyco.fapiao_box.data.FileStore
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class AppVersionInfo(val version: String, val buildNumber: String) {
    val display: String get() = if (buildNumber.isEmpty()) "v$version" else "v$version ($buildNumber)"
}

data class UpdateInfo(
    val version: String, val tagName: String, val assetName: String, val releaseUrl: String,
    val releaseNotes: String, val assetAvailable: Boolean = true, val versionCode: String? = null,
    val assetDownloadUrl: String? = null, val sha256: String? = null, val mirrors: List<String> = emptyList()
) {
    val display: String get() = if (versionCode.isNullOrEmpty()) "v$version" else "v$version ($versionCode)"
}

sealed class UpdateCheckResult {
    data class Available(val current: AppVersionInfo, val info: UpdateInfo) : UpdateCheckResult()
    data class UpToDate(val current: AppVersionInfo) : UpdateCheckResult()
    data class Failure(val current: AppVersionInfo, val message: String) : UpdateCheckResult()
}

data class DownloadRoute(val url: String, val label: String, val isDirect: Boolean)

/** 检查更新与下载线路探测：GitHub API → 官网 latest.json → Releases 302 兜底。 */
class UpdateService(private val fs: FileStore) {
    private val repoOwner = "JanKinAnn"
    private val repoName = "fapiao-box"
    private val repoUrl = "https://github.com/$repoOwner/$repoName"
    private val websiteLatestJsonUrl = "https://fpbox.email/releases/latest.json"
    private val apiLatestUrl = "https://api.github.com/repos/$repoOwner/$repoName/releases/latest"
    private val releasesLatestUrl = "https://github.com/$repoOwner/$repoName/releases/latest"
    private val assetDownloadPrefix = "https://github.com/$repoOwner/$repoName/releases/download/"
    private val releaseUrlPrefix = "https://github.com/$repoOwner/$repoName/releases/tag/"

    val assetArm64 = "fapiao-box-arm64-v8a.apk"
    val assetX64 = "fapiao-box-x86_64.apk"

    private val routes = listOf(
        Triple("ghfast.top", "https://ghfast.top/", false),
        Triple("v6.gh-proxy.org", "https://v6.gh-proxy.org/", false),
        Triple("hk.gh-proxy.org", "https://hk.gh-proxy.org/", false),
        Triple("cdn.gh-proxy.org", "https://cdn.gh-proxy.org/", false),
        Triple("edgeone.gh-proxy.org", "https://edgeone.gh-proxy.org/", false),
        Triple("GitHub 直连", "", true)
    )

    fun currentVersion(): AppVersionInfo {
        val code = BuildConfig.VERSION_CODE
        val build = when (BuildConfig.FLAVOR) { "x64" -> code - 4000; "arm64" -> code - 2000; else -> code }
        return AppVersionInfo(normalizeVersion(BuildConfig.VERSION_NAME), (if (build > 0) build else code).toString())
    }

    private fun stateFile(): File = fs.updateStateFile()
    private fun readState(): JSONObject = try {
        val f = stateFile(); if (f.exists()) JSONObject(f.readText()) else JSONObject()
    } catch (_: Exception) { JSONObject() }
    private fun saveState(o: JSONObject) {
        try {
            val f = stateFile(); val tmp = File(f.path + ".tmp")
            tmp.writeText(o.toString()); if (f.exists()) f.delete(); tmp.renameTo(f)
        } catch (_: Exception) {}
    }
    fun shouldAutoCheck(): Boolean {
        val last = readState().optString("lastCheckAt", "")
        if (last.isEmpty()) return true
        return try {
            val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val d = f.parse(last) ?: return true
            Date().time - d.time >= 24L * 3600 * 1000
        } catch (_: Exception) { true }
    }
    fun recordCheckAttempt() {
        val o = readState()
        o.put("lastCheckAt", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date()))
        saveState(o)
    }
    fun shouldAutoPrompt(version: String): Boolean = readState().optString("lastPromptedVersion", "") != normalizeVersion(version)
    fun markPrompted(version: String) {
        val o = readState(); o.put("lastPromptedVersion", normalizeVersion(version)); saveState(o)
    }

    fun checkForUpdate(): UpdateCheckResult {
        val current = currentVersion()
        val assetName = if (android.os.Build.SUPPORTED_ABIS.firstOrNull() == "x86_64") assetX64 else assetArm64
        var info: UpdateInfo? = null
        info = try { fetchFromApi(current, assetName) } catch (_: Exception) { null }
        if (info != null && info.versionCode == null) {
            val fallback = tryFetchWebsiteJson(current, assetName)
            if (fallback != null && fallback.version == info.version) {
                info = info.copy(versionCode = fallback.versionCode, assetDownloadUrl = fallback.assetDownloadUrl, sha256 = fallback.sha256, mirrors = fallback.mirrors)
            }
        }
        if (info == null) info = tryFetchWebsiteJson(current, assetName)
        if (info == null) info = try { fetchFromRedirect(current, assetName) } catch (_: Exception) { null }
        if (info == null) return UpdateCheckResult.Failure(current, "无法获取最新版本信息，请检查网络连接或稍后重试。")
        if (compareVersions(info.version, current.version) <= 0) return UpdateCheckResult.UpToDate(current)
        if (!info.assetAvailable) return UpdateCheckResult.Failure(current, "最新版本 v${info.version} 暂未提供适用于当前设备的安装包（$assetName）。")
        return UpdateCheckResult.Available(current, info)
    }

    fun resolveDownloadRoute(info: UpdateInfo): DownloadRoute? {
        val rawUrl = info.assetDownloadUrl ?: "https://github.com/$repoOwner/$repoName/releases/latest/download/${info.assetName}"
        val all = mutableListOf<Triple<String, String, Boolean>>()
        val seen = mutableSetOf<String>()
        for (raw in info.mirrors) {
            val p = normalizeMirrorPrefix(raw) ?: continue
            if (!seen.add(p)) continue
            all.add(Triple(java.net.URI(p).host, p, false))
        }
        for ((label, prefix, direct) in routes) {
            if (prefix.isEmpty() || seen.add(prefix)) all.add(Triple(label, prefix, direct))
        }
        for ((label, prefix, direct) in all) {
            val url = if (prefix.isEmpty()) rawUrl else prefix + rawUrl
            if (probeApk(url, currentVersion())) return DownloadRoute(url, label, direct)
        }
        return null
    }

    private fun open(url: String, connectTimeout: Int = 4000, readTimeout: Int = 6000): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = connectTimeout; c.readTimeout = readTimeout
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "fapiao-box/${currentVersion().version} (Android)")
        return c
    }

    private fun fetchFromApi(current: AppVersionInfo, assetName: String): UpdateInfo? {
        val c = open(apiLatestUrl)
        try {
            c.setRequestProperty("Accept", "application/vnd.github+json")
            if (c.responseCode != 200) return null
            val body = c.inputStream.bufferedReader().use { it.readText() }
            val o = JSONObject(body)
            val tag = o.optString("tag_name").trim()
            if (tag.isEmpty()) return null
            var assetAvailable = false
            var assetUrl: String? = null
            val assets = o.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    if (a.optString("name") == assetName) {
                        assetAvailable = true
                        val u = a.optString("browser_download_url").trim()
                        if (u.startsWith(assetDownloadPrefix)) assetUrl = u
                        break
                    }
                }
            }
            val version = normalizeVersion(tag)
            val htmlUrl = o.optString("html_url").trim()
            val buildNumber = fetchBuildNumber(tag)
            return UpdateInfo(
                version, tag, assetName,
                htmlUrl.ifEmpty { "$repoUrl/releases/tag/${java.net.URLEncoder.encode(tag, "UTF-8")}" },
                o.optString("body").trim(), assetAvailable,
                buildNumber?.let { resolveVersionCode(assetName, it) }, assetUrl
            )
        } finally { c.disconnect() }
    }

    private fun fetchBuildNumber(tag: String): Int? {
        try {
            // Kotlin 原生版版本号在 android/version.properties（BUILD_NUMBER=xx）；旧 tag 无该文件时 404 返回 null，由官网 JSON 回退补全
            val url = "https://api.github.com/repos/$repoOwner/$repoName/contents/android/version.properties?ref=${java.net.URLEncoder.encode(tag, "UTF-8")}"
            val c = open(url, 2000, 2000)
            c.setRequestProperty("Accept", "application/vnd.github.raw+json")
            if (c.responseCode != 200) return null
            val body = c.inputStream.bufferedReader().use { it.readText() }
            return Regex("""^BUILD_NUMBER\s*=\s*(\d+)\s*$""", RegexOption.MULTILINE).find(body)?.groupValues?.get(1)?.toIntOrNull()
        } catch (_: Exception) { return null }
    }

    private fun tryFetchWebsiteJson(current: AppVersionInfo, assetName: String): UpdateInfo? {
        return try { fetchFromWebsiteJson(assetName) } catch (_: Exception) { null }
    }

    private fun fetchFromWebsiteJson(assetName: String): UpdateInfo? {
        val c = open(websiteLatestJsonUrl, 4000, 4000)
        try {
            c.setRequestProperty("Accept", "application/json")
            if (c.responseCode != 200) return null
            val body = c.inputStream.bufferedReader().use { it.readText() }
            if (body.length > 256 * 1024) return null
            val o = JSONObject(body)
            var rawTag = o.optString("tag").trim()
            var rawVersion = o.optString("version").trim()
            if (rawTag.isEmpty() && rawVersion.isNotEmpty()) rawTag = "v${normalizeVersion(rawVersion)}"
            if (rawVersion.isEmpty() && rawTag.isNotEmpty()) rawVersion = rawTag
            val version = normalizeVersion(rawVersion)
            if (rawTag.isEmpty() || version == "0.0.0") return null
            val tag = if (rawTag.startsWith("v") || rawTag.startsWith("V")) rawTag else "v$rawTag"
            val htmlUrl = o.optString("release_url").trim()
            val releaseUrl = if (htmlUrl.startsWith(releaseUrlPrefix)) htmlUrl else "$releaseUrlPrefix${java.net.URLEncoder.encode(tag, "UTF-8")}"
            val notes = o.optString("notes").trim()
            val assets = o.optJSONObject("assets") ?: return null
            val asset = assets.optJSONObject(assetName) ?: return UpdateInfo(version, tag, assetName, releaseUrl, notes, assetAvailable = false)
            val rawCode = if (asset.has("version_code")) asset.get("version_code") else null
            val code = when (rawCode) { is Number -> rawCode.toInt().toString(); else -> null } ?: return null
            if (code.toIntOrNull() == null || code.toInt() <= 0) return null
            val sha = asset.optString("sha256").trim().lowercase()
            val url = asset.optString("url").trim()
            if (!Regex("""^[0-9a-f]{64}${'$'}""").matches(sha)) return null
            if (!url.startsWith(assetDownloadPrefix)) return null
            val mirrors = mutableListOf<String>()
            val arr = o.optJSONArray("mirrors")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    if (mirrors.size >= 10) break
                    val m = normalizeMirrorPrefix(arr.optString(i)) ?: continue
                    if (m !in mirrors) mirrors.add(m)
                }
            }
            return UpdateInfo(version, tag, assetName, releaseUrl, notes, true, code, url, sha, mirrors)
        } finally { c.disconnect() }
    }

    private fun fetchFromRedirect(current: AppVersionInfo, assetName: String): UpdateInfo? {
        val c = URL(releasesLatestUrl).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false; c.connectTimeout = 3000; c.readTimeout = 3000
        c.setRequestProperty("User-Agent", "fapiao-box/${current.version} (Android)")
        try {
            val code = c.responseCode
            if (code !in 300..399) return null
            val loc = c.getHeaderField("Location") ?: return null
            val m = Regex("""/releases/tag/([^/?#]+)""").find(loc) ?: return null
            val tag = java.net.URLDecoder.decode(m.groupValues[1], "UTF-8")
            if (tag.isEmpty() || tag == "latest") return null
            val version = normalizeVersion(tag)
            if (version == "0.0.0") return null
            return UpdateInfo(version, tag, assetName, "$repoUrl/releases/tag/${java.net.URLEncoder.encode(tag, "UTF-8")}", "", true)
        } finally { c.disconnect() }
    }

    private fun probeApk(url: String, version: AppVersionInfo): Boolean {
        try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 3000; c.readTimeout = 3000; c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "fapiao-box/$version (Android)")
            c.setRequestProperty("Range", "bytes=0-1023")
            try {
                val code = c.responseCode
                if (code != 200 && code != 206) return false
                val mime = (c.contentType ?: "").lowercase()
                if (mime.contains("text/html") || mime.contains("application/json")) return false
                if (c.contentLength.toLong() == 0L) return false
                val head = ByteArray(2)
                val n = c.inputStream.read(head)
                return n >= 2 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte()
            } finally { c.disconnect() }
        } catch (_: Exception) { return false }
    }

    private fun normalizeMirrorPrefix(raw: String): String? {
        return try {
            val u = java.net.URI(raw.trim())
            if (u.scheme != "https" || u.host.isNullOrEmpty() || u.query != null || u.fragment != null) return null
            val host = u.host.lowercase()
            if (host != "ghfast.top" && !host.endsWith(".gh-proxy.org")) return null
            val t = u.toString(); if (t.endsWith("/")) t else "$t/"
        } catch (_: Exception) { null }
    }

    private fun resolveVersionCode(assetName: String, buildNumber: Int): String? = when (assetName) {
        assetArm64 -> "${2000 + buildNumber}"
        assetX64 -> "${4000 + buildNumber}"
        else -> null
    }

    companion object {
        fun normalizeVersion(raw: String): String {
            var v = raw.trim()
            if (v.startsWith("v") || v.startsWith("V")) v = v.substring(1).trim()
            v = v.substringBefore("+").substringBefore("-")
            return if (v.isEmpty()) "0.0.0" else v
        }
        fun compareVersions(a: String, b: String): Int {
            fun parse(s: String): List<Int> = normalizeVersion(s).split(".").map { seg ->
                Regex("""^\d+""").find(seg.trim())?.value?.toIntOrNull() ?: 0
            }
            val pa = parse(a); val pb = parse(b)
            for (i in 0 until maxOf(pa.size, pb.size)) {
                val va = pa.getOrElse(i) { 0 }; val vb = pb.getOrElse(i) { 0 }
                if (va != vb) return va.compareTo(vb)
            }
            return 0
        }
    }
}