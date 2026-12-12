package com.freefcc.app

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Checks for app updates by querying the GitHub Releases API.
 *
 * GitHub API endpoint:
 *   GET https://api.github.com/repos/doesthings/FreeFCC/releases/latest
 *
 * Returns JSON with tag_name, name, body (changelog), and assets[] (download URLs).
 *
 * The download flow:
 *   1. Download the APK to app cache dir
 *   2. Verify the SHA-256 digest against the GitHub asset digest
 *   3. Return the file path — the ViewModel opens an install Intent
 */
data class UpdateInfo(
    val version: String,       // e.g. "1.4"
    val title: String,         // e.g. "v1.4 — Altitude Unlock"
    val changelog: String,    // release body (markdown)
    val downloadUrl: String,  // direct APK URL
    val apkSize: Long,        // bytes
    val publishedAt: String,  // ISO date
    val sha256: String?       // expected hex digest from GitHub, or null if absent
) {
    fun isNewerThan(currentVersion: String): Boolean {
        val cur = parseVersion(currentVersion)
        val new = parseVersion(version)
        val maxLen = maxOf(cur.size, new.size)
        for (i in 0 until maxLen) {
            val c = cur.getOrElse(i) { 0 }
            val n = new.getOrElse(i) { 0 }
            if (n != c) return n > c
        }
        return false
    }

    companion object {
        /**
         * "v1.6.1" / "V1.6.1" / "1.6.1" -> [1, 6, 1]. Each segment counts by
         * its leading digits, so "1.7.0-rc1" -> [1, 7, 0] instead of silently
         * dropping the last segment and comparing as 1.7.
         */
        internal fun parseVersion(v: String): List<Int> =
            v.trim().removePrefix("v").removePrefix("V").split(".").map { seg ->
                seg.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
            }
    }
}

/**
 * True if [header] starts with the ZIP local-file-header signature
 * `PK\x03\x04` — the first bytes of every APK (an APK is a ZIP archive).
 * Anything else (an HTML error page, a truncated file, an empty file)
 * is not a valid APK and must be refused.
 */
internal fun hasApkZipSignature(header: ByteArray): Boolean {
    if (header.size < 4) return false
    return header[0] == 0x50.toByte() &&
        header[1] == 0x4B.toByte() &&
        header[2] == 0x03.toByte() &&
        header[3] == 0x04.toByte()
}

/**
 * Size gate for a downloaded update.
 *
 * Rules:
 *  - Every known expected size must equal the number of bytes actually
 *    written. The known sizes are `contentLength` (HTTP response header)
 *    and `apkSize` (release metadata), each counted only when > 0
 *    (`contentLength` is -1 when the server sent no length). Any
 *    disagreement means the download was truncated or the file changed
 *    underneath us — refuse it.
 *  - When the server provided no SHA-256 digest there is no digest to
 *    verify against, so the download is accepted only if the byte count
 *    exactly matches the release-metadata size (`apkSize > 0`). A
 *    matching Content-Length alone is not enough: it is the same
 *    server's claim about the same response, not an independent
 *    cross-check.
 */
internal fun sizesAcceptable(
    downloadedBytes: Long,
    contentLength: Long,
    apkSize: Long,
    hasSha256: Boolean,
): Boolean {
    val knownSizes = listOf(contentLength, apkSize).filter { it > 0 }
    if (knownSizes.any { it != downloadedBytes }) return false
    if (!hasSha256) {
        return apkSize > 0 && downloadedBytes == apkSize
    }
    return true
}

object UpdateChecker {

    /** Why the last [fetchLatest] / [downloadApk] call failed, for the activity log. */
    @Volatile
    var lastError: String = ""
        private set

    /** The asset name the release workflow publishes and the site links to. */
    private const val PREFERRED_ASSET = "app-release.apk"

    private const val REPO = "doesthings/FreeFCC"
    private const val API_URL = "https://api.github.com/repos/$REPO/releases/latest"

    /**
     * Fetches the latest release info from GitHub.
     * Returns null on any error (network, parse, etc).
     */
    fun fetchLatest(): UpdateInfo? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(API_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "FreeFCC-App")
            }

            val code = conn.responseCode
            if (code != 200) {
                lastError = when (code) {
                    403, 429 -> "GitHub rate limit reached (HTTP $code) — try again later"
                    404 -> "no published release found (HTTP 404)"
                    else -> "GitHub answered HTTP $code"
                }
                return null
            }

            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)

            val tagName = json.optString("tag_name", "").removePrefix("v")
            val name = json.optString("name", "v$tagName")
            val changelog = json.optString("body", "").trim()
            val publishedAt = json.optString("published_at", "")

            // Prefer app-release.apk (the signed build CI publishes); fall
            // back to the first .apk asset for older releases.
            val assets = json.optJSONArray("assets")
            if (assets == null) {
                lastError = "the latest release has no files attached yet"
                return null
            }
            val apkAssets = (0 until assets.length()).map { assets.getJSONObject(it) }
                .filter { it.optString("name", "").endsWith(".apk", ignoreCase = true) }
            val asset = apkAssets.firstOrNull { it.optString("name", "") == PREFERRED_ASSET }
                ?: apkAssets.firstOrNull()
            if (asset == null) {
                lastError = "the latest release has no APK attached yet"
                return null
            }
            val apkUrl = asset.optString("browser_download_url", "").ifEmpty {
                lastError = "the release APK has no download URL"
                return null
            }
            val apkSize = asset.optLong("size", 0)
            // GitHub returns "sha256:<hex>" in the digest field.
            val sha256 = asset.optString("digest", "").removePrefix("sha256:").ifEmpty { null }
            lastError = ""

            UpdateInfo(
                version = tagName,
                title = name,
                changelog = changelog,
                downloadUrl = apkUrl,
                apkSize = apkSize,
                publishedAt = publishedAt,
                sha256 = sha256
            )
        } catch (e: Exception) {
            Log.w("FreeFCC-Update", "fetchLatest failed: ${e.javaClass.simpleName}: ${e.message}")
            lastError = networkReason(e)
            null
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Downloads the APK file to the app cache directory.
     * Calls onProgress with bytes downloaded / total bytes.
     * Verifies the SHA-256 digest if the GitHub release provided one, checks
     * the byte count against every known expected size, and requires the
     * ZIP signature (PK\x03\x04) at the start of the file.
     * Returns the downloaded file, or null on any failure (hash or size
     * mismatch, missing signature, ...) — refused files are deleted.
     */
    fun downloadApk(context: Context, info: UpdateInfo, onProgress: (Float) -> Unit): File? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(info.downloadUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10000
                readTimeout = 30000
                setRequestProperty("User-Agent", "FreeFCC-App")
            }

            if (conn.responseCode != 200) {
                lastError = "download failed: HTTP ${conn.responseCode}"
                return null
            }

            val contentLength = conn.contentLengthLong // -1 when the server sent no length
            // Without a Content-Length, use the release-metadata size so the
            // progress bar does not jump straight to 100 %.
            val totalBytes = listOf(contentLength, info.apkSize).firstOrNull { it > 0 } ?: 1L
            val outputDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val outputFile = File(outputDir, "freefcc_update.apk")
            val md = info.sha256?.let { MessageDigest.getInstance("SHA-256") }

            var downloaded = 0L
            FileOutputStream(outputFile).use { fos ->
                conn.inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        fos.write(buffer, 0, read)
                        md?.update(buffer, 0, read)
                        downloaded += read
                        onProgress((downloaded.toFloat() / totalBytes).coerceIn(0f, 1f))
                    }
                }
            }

            // Verify the digest if GitHub provided one. A mismatch means the
            // file was tampered with, the connection was MITM'd, or the
            // release changed underneath us — refuse to install in all cases.
            if (md != null) {
                val actual = md.digest().joinToString("") { "%02x".format(it) }
                if (!actual.equals(info.sha256, ignoreCase = true)) {
                    lastError = "the downloaded file does not match the release checksum — download again"
                    outputFile.delete()
                    return null
                }
            }
            // Size and format gates: refuse truncated downloads and anything
            // that is not a ZIP/APK (e.g. an HTML error page saved as .apk).
            // See sizesAcceptable() for the exact rules, including the
            // no-SHA-256 rule.
            if (!sizesAcceptable(downloaded, contentLength, info.apkSize, info.sha256 != null)) {
                Log.w("FreeFCC-Update", "downloadApk refused: size mismatch (downloaded=$downloaded, contentLength=$contentLength, apkSize=${info.apkSize}, hasSha256=${info.sha256 != null})")
                lastError = "the download was incomplete ($downloaded of ${maxOf(contentLength, info.apkSize)} bytes) — download again"
                outputFile.delete()
                return null
            }
            val header = ByteArray(4)
            var headerLen = 0
            outputFile.inputStream().use { ins ->
                while (headerLen < header.size) {
                    val n = ins.read(header, headerLen, header.size - headerLen)
                    if (n <= 0) break
                    headerLen += n
                }
            }
            if (!hasApkZipSignature(header.copyOf(headerLen))) {
                Log.w("FreeFCC-Update", "downloadApk refused: not a ZIP/APK signature")
                lastError = "the server did not return an APK (a captive portal or proxy page?)"
                outputFile.delete()
                return null
            }

            lastError = ""
            outputFile
        } catch (e: Exception) {
            Log.w("FreeFCC-Update", "downloadApk failed: ${e.javaClass.simpleName}: ${e.message}")
            lastError = networkReason(e)
            try { File(context.cacheDir, "updates/freefcc_update.apk").delete() } catch (_: Exception) {}
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun networkReason(e: Exception): String = when (e) {
        is java.net.UnknownHostException -> "no internet connection (could not resolve GitHub)"
        is java.net.SocketTimeoutException -> "the connection timed out"
        is javax.net.ssl.SSLException -> "secure connection failed (check the controller's date and time)"
        is java.io.IOException -> "network error: ${e.message ?: e.javaClass.simpleName}"
        else -> "${e.javaClass.simpleName}: ${e.message}"
    }
}
