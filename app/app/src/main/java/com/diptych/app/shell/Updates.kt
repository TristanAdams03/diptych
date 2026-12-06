package com.diptych.app.shell

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

const val GITHUB_RELEASES_API = "https://api.github.com/repos/TristanAdams03/diptych/releases?per_page=10"
const val GITHUB_RELEASES_PAGE = "https://github.com/TristanAdams03/diptych/releases"

data class ReleaseAsset(val name: String, val downloadUrl: String, val versionTag: String)

data class ReleaseSnapshot(
    val latestTag: String,
    val appUrl: String?,
    val mods: Map<String, ReleaseAsset>,
    val checkedAtMs: Long,
)

private val ModPrefixes = mapOf(
    "kh1" to "Diptych-KH1-mod-",
    "kh2" to "Diptych-KH1-mod-",
    "ttw" to "Diptych-TTW-mod-",
)

fun modZipPrefix(gameId: String): String? = ModPrefixes[gameId]

/** Numeric dot-segments before any suffix (`"v0.4.0"` -> `[0, 4, 0]`, `"0.2.1-kh1-map"` -> `[0, 2, 1]`). */
internal fun parseVersionParts(version: String?): List<Int>? {
    val clean = version?.trim()?.removePrefix("v")?.removePrefix("V")?.takeIf { it.isNotEmpty() } ?: return null
    val core = clean.substringBefore('-')
    val parts = core.split('.').map { seg -> seg.takeWhile { it.isDigit() }.toIntOrNull() ?: return null }
    return parts.takeIf { it.isNotEmpty() }
}

/** True when [remoteTag] is strictly newer than [localVersion]. Returns false if either cannot be parsed. */
fun isNewerRelease(remoteTag: String?, localVersion: String?): Boolean {
    val remote = parseVersionParts(remoteTag) ?: return false
    val local = parseVersionParts(localVersion) ?: return false
    for (i in 0 until maxOf(remote.size, local.size)) {
        val r = remote.getOrElse(i) { 0 }
        val l = local.getOrElse(i) { 0 }
        if (r != l) return r > l
    }
    return false
}

/**
 * Parses the JSON returned by GitHub's `/repos/.../releases` array. Includes pre-releases because Diptych publishes
 * milestones as pre-releases; ignores drafts. Finds the newest release overall and the newest mod zip per game.
 */
fun parseReleasesJson(body: String, checkedAtMs: Long): ReleaseSnapshot? {
    val root = runCatching { Json.parseToJsonElement(body).jsonArray }.getOrNull() ?: return null
    var latestTag: String? = null
    var appUrl: String? = null
    val mods = mutableMapOf<String, ReleaseAsset>()

    for (el in root) {
        val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
        if (obj["draft"]?.jsonPrimitive?.booleanOrNull == true) continue
        val tag = obj["tag_name"]?.jsonPrimitive?.content ?: continue
        val assets = obj["assets"]?.jsonArray.orEmpty()
        val releasePage = obj["html_url"]?.jsonPrimitive?.content ?: GITHUB_RELEASES_PAGE
        if (latestTag == null || isNewerRelease(tag, latestTag)) {
            latestTag = tag
            val apk = assets.firstNotNullOfOrNull { a ->
                val ao = runCatching { a.jsonObject }.getOrNull() ?: return@firstNotNullOfOrNull null
                val name = ao["name"]?.jsonPrimitive?.content ?: return@firstNotNullOfOrNull null
                if (name.endsWith(".apk", ignoreCase = true) && !name.contains("-mod-")) {
                    ao["browser_download_url"]?.jsonPrimitive?.content
                } else {
                    null
                }
            }
            appUrl = apk ?: releasePage
        }
        for ((gameId, prefix) in ModPrefixes) {
            if (gameId in mods) continue
            for (a in assets) {
                val ao = runCatching { a.jsonObject }.getOrNull() ?: continue
                val name = ao["name"]?.jsonPrimitive?.content ?: continue
                val url = ao["browser_download_url"]?.jsonPrimitive?.content ?: continue
                if (name.startsWith(prefix, ignoreCase = true) && name.endsWith(".zip", ignoreCase = true)) {
                    mods[gameId] = ReleaseAsset(name, url, tag)
                    break
                }
            }
        }
    }
    val tag = latestTag ?: return null
    return ReleaseSnapshot(tag, appUrl, mods, checkedAtMs)
}

private const val KEY_LATEST_RELEASE_JSON = "latestReleaseJson"

fun SharedPreferences.downloadedModName(gameId: String): String? = getString("modZipName.$gameId", null)
fun SharedPreferences.downloadedModTag(gameId: String): String? = getString("modZipTag.$gameId", null)

fun SharedPreferences.setDownloadedMod(gameId: String, fileName: String, versionTag: String) {
    edit()
        .putString("modZipName.$gameId", fileName)
        .putString("modZipTag.$gameId", versionTag)
        .apply()
}

internal val ReleaseClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
}

suspend fun fetchLatestReleases(nowMs: Long = System.currentTimeMillis()): ReleaseSnapshot? = withContext(Dispatchers.IO) {
    val req = Request.Builder()
        .url(GITHUB_RELEASES_API)
        .header("Accept", "application/vnd.github+json")
        .header("User-Agent", "Diptych-Android")
        .build()
    try {
        ReleaseClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext null
            val body = resp.body?.string() ?: return@withContext null
            parseReleasesJson(body, nowMs)
        }
    } catch (_: IOException) {
        null
    }
}

sealed interface DownloadResult {
    data class Ok(val fileName: String, val versionTag: String) : DownloadResult
    data class Failed(val reason: String) : DownloadResult
}

/**
 * Downloads [asset] from GitHub and saves it to public `Download/Diptych/<asset.name>` via [MediaStore.Downloads],
 * replacing any prior identically named Diptych download so GameNative's importer sees a clean zip.
 */
suspend fun downloadModZipToDownloads(context: Context, asset: ReleaseAsset): DownloadResult = withContext(Dispatchers.IO) {
    val req = Request.Builder().url(asset.downloadUrl).header("User-Agent", "Diptych-Android").build()
    try {
        ReleaseClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext DownloadResult.Failed("Download failed (HTTP ${resp.code})")
            val body = resp.body ?: return@withContext DownloadResult.Failed("Empty download response")
            val resolver = context.contentResolver
            val relPath = "${Environment.DIRECTORY_DOWNLOADS}/Diptych/"
            // Remove an older entry with the same name owned by Diptych so MediaStore doesn't suffix (1).
            resolver.delete(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
                arrayOf(asset.name, relPath),
            )
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, asset.name)
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.RELATIVE_PATH, relPath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return@withContext DownloadResult.Failed("Couldn't create file in Download/Diptych")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    body.byteStream().copyTo(out)
                } ?: return@withContext DownloadResult.Failed("Couldn't open output stream")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                DownloadResult.Ok(asset.name, asset.versionTag)
            } catch (e: IOException) {
                resolver.delete(uri, null, null)
                DownloadResult.Failed(e.message ?: "Write failed")
            }
        }
    } catch (e: IOException) {
        DownloadResult.Failed(e.message ?: "Network error")
    }
}
