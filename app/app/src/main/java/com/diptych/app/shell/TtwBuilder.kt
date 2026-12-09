package com.diptych.app.shell

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.PowerManager
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream

data class TtwBuildProgress(
    val running: Boolean = false,
    val fraction: Float? = null,
    val status: String = "",
    val logTail: List<String> = emptyList(),
    val finishedOk: Boolean = false,
    val error: String? = null,
)

object TtwBuilder {
    private val lenientJson = Json { ignoreUnknownKeys = true }

    /**
     * Converts an Android SAF `ExternalStorageProvider` document/tree ID (e.g. `primary:Games/FO3`
     * or `12AB-34CD:TTW`) into a real filesystem path that native `libttwright.so` can read/write.
     */
    fun resolveDocumentIdToPath(
        docId: String,
        primaryRoot: String = Environment.getExternalStorageDirectory().absolutePath,
    ): String? {
        if (docId.startsWith("raw:")) {
            return docId.removePrefix("raw:")
        }
        val colon = docId.indexOf(':')
        if (colon < 0) return null
        val volume = docId.substring(0, colon)
        val rel = docId.substring(colon + 1).trimStart('/')
        val base = when {
            volume.equals("primary", ignoreCase = true) -> primaryRoot.trimEnd('/')
            volume.matches(Regex("""[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}""")) -> "/storage/$volume"
            else -> return null
        }
        return if (rel.isEmpty()) base else "$base/$rel"
    }

    fun resolveTreeUri(uri: Uri): String? {
        val docId = DocumentsContract.getTreeDocumentId(uri) ?: return null
        return resolveDocumentIdToPath(docId)
    }

    fun resolveFileUri(uri: Uri): String? {
        if (uri.scheme == "file") return uri.path
        val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
        return resolveDocumentIdToPath(docId)
    }

    /** Parses one `ttwright --json` stdout line into `(progress 0..1?, human message)`. */
    fun parseProgressLine(line: String): Pair<Float?, String> {
        val trimmed = line.trim()
        if (!trimmed.startsWith("{")) return null to trimmed
        return runCatching {
            val obj = lenientJson.parseToJsonElement(trimmed).jsonObject
            val pct = obj["percent"]?.jsonPrimitive?.floatOrNull?.let { (it / 100f).coerceIn(0f, 1f) }
                ?: obj["progress"]?.jsonPrimitive?.floatOrNull?.let { if (it > 1f) (it / 100f) else it }?.coerceIn(0f, 1f)
                ?: run {
                    val cur = obj["completed"]?.jsonPrimitive?.floatOrNull ?: obj["current"]?.jsonPrimitive?.floatOrNull
                    val tot = obj["total"]?.jsonPrimitive?.floatOrNull
                    if (cur != null && tot != null && tot > 0f) (cur / tot).coerceIn(0f, 1f) else null
                }
            val stage = obj["stage"]?.jsonPrimitive?.contentOrNull
                ?: obj["phase"]?.jsonPrimitive?.contentOrNull
                ?: obj["event"]?.jsonPrimitive?.contentOrNull
            val msg = obj["message"]?.jsonPrimitive?.contentOrNull
                ?: obj["status"]?.jsonPrimitive?.contentOrNull
                ?: obj["file"]?.jsonPrimitive?.contentOrNull
                ?: obj["error"]?.jsonPrimitive?.contentOrNull
                ?: stage
                ?: trimmed
            val label = if (stage != null && msg != stage) "$stage: $msg" else msg
            pct to label
        }.getOrElse { null to trimmed }
    }

    fun applyThorTuningToDir(
        destDir: File,
        pluginDll: ByteArray? = null,
        pluginIni: ByteArray? = null,
    ) {
        fun mergeFile(file: File, overrides: Map<String, Map<String, String>>, createIfMissing: Boolean) {
            if (!file.exists() && !createIfMissing) return
            file.parentFile?.mkdirs()
            val existing = if (file.exists()) {
                val bak = File(file.parentFile, "${file.name}.bak")
                if (!bak.exists()) file.copyTo(bak, overwrite = false)
                file.readText(Charsets.UTF_8)
            } else null
            file.writeText(TtwTuning.mergeIni(existing, overrides), Charsets.UTF_8)
        }

        val configDir = File(destDir, "config")
        mergeFile(File(configDir, "FalloutPrefs.ini"), TtwTuning.PREFS_OVERRIDES, createIfMissing = true)
        mergeFile(File(configDir, "FalloutCustom.ini"), TtwTuning.CUSTOM_OVERRIDES, createIfMissing = true)

        val pluginsDir = File(destDir, "Data/NVSE/Plugins")
        pluginsDir.mkdirs()
        mergeFile(File(pluginsDir, "NVTF.ini"), TtwTuning.NVTF_OVERRIDES, createIfMissing = false)
        mergeFile(File(pluginsDir, "nvse_stewie_tweaks.ini"), TtwTuning.STEWIE_OVERRIDES, createIfMissing = false)
        mergeFile(File(destDir, "Data/NVSE/nvse_config.ini"), TtwTuning.NVSE_CONFIG_OVERRIDES, createIfMissing = false)

        if (pluginDll != null) {
            File(pluginsDir, "ttw_dualscreen.dll").writeBytes(pluginDll)
        }
        if (pluginIni != null) {
            File(pluginsDir, "ttw_dualscreen.ini").writeBytes(pluginIni)
        }
        mergeFile(File(pluginsDir, "ttw_dualscreen.ini"), TtwTuning.TTW_PLUGIN_OVERRIDES, createIfMissing = false)

        File(destDir, "dxvk.conf").writeText(TtwTuning.DXVK_CONF_TEXT, Charsets.UTF_8)
        File(destDir, "ttw_thor_setup.bat").writeText(TtwTuning.THOR_SETUP_BAT, Charsets.UTF_8)
    }

    private fun fetchTtwPluginPair(asset: ReleaseAsset?): Pair<ByteArray?, ByteArray?> {
        if (asset == null) return null to null
        val req = Request.Builder().url(asset.downloadUrl).header("User-Agent", "Diptych-Android").build()
        return runCatching {
            ReleaseClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null to null
                val bytes = resp.body?.bytes() ?: return null to null
                var dll: ByteArray? = null
                var ini: ByteArray? = null
                ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                    while (true) {
                        val e = zis.nextEntry ?: break
                        if (!e.isDirectory) {
                            when (e.name.substringAfterLast('/').substringAfterLast('\\')) {
                                "ttw_dualscreen.dll" -> dll = zis.readBytes()
                                "ttw_dualscreen.ini" -> ini = zis.readBytes()
                            }
                        }
                        zis.closeEntry()
                    }
                }
                dll to ini
            }
        }.getOrElse { null to null }
    }

    suspend fun runBuild(
        context: Context,
        fo3Path: String,
        fnvPath: String,
        mpiPath: String,
        destPath: String,
        ttwAsset: ReleaseAsset?,
        onProgress: (TtwBuildProgress) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val bin = File(context.applicationInfo.nativeLibraryDir, "libttwright.so")
        if (!bin.isFile) {
            onProgress(TtwBuildProgress(error = "Bundled libttwright.so not found on this ABI"))
            return@withContext
        }
        val destDir = File(destPath)
        destDir.mkdirs()

        val pm = context.getSystemService(PowerManager::class.java)
        val wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "diptych:ttw_build")?.apply {
            acquire(2 * 60 * 60 * 1000L)
        }
        val tail = ArrayDeque<String>()
        var lastFraction: Float? = null

        fun pushLog(line: String, pct: Float? = null) {
            if (pct != null) lastFraction = pct
            if (line.isNotBlank()) {
                if (tail.size >= 8) tail.removeFirst()
                tail.addLast(line)
            }
            onProgress(
                TtwBuildProgress(
                    running = true,
                    fraction = lastFraction,
                    status = line.ifBlank { "Building TTW…" },
                    logTail = tail.toList(),
                ),
            )
        }

        try {
            pushLog("Starting ttwright (resumable)…", 0.01f)
            val pb = ProcessBuilder(
                bin.absolutePath,
                "install",
                "--mpi", mpiPath,
                "--fo3", fo3Path,
                "--fnv", fnvPath,
                "--dest", destPath,
                "--resume",
                "--json",
            )
            pb.environment()["LD_LIBRARY_PATH"] = bin.parentFile?.absolutePath ?: ""
            pb.redirectErrorStream(true)
            val proc = pb.start()
            proc.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { raw ->
                    val (pct, msg) = parseProgressLine(raw)
                    pushLog(msg, pct)
                }
            }
            val code = proc.waitFor()
            if (code != 0) {
                onProgress(
                    TtwBuildProgress(
                        running = false,
                        fraction = lastFraction,
                        status = "Build failed (exit $code)",
                        logTail = tail.toList(),
                        error = tail.lastOrNull() ?: "ttwright exited with code $code",
                    ),
                )
                return@withContext
            }

            pushLog("Downloading Diptych plugin & applying Thor 60 FPS tuning…", 0.98f)
            val (dll, ini) = fetchTtwPluginPair(ttwAsset)
            applyThorTuningToDir(destDir, dll, ini)

            // With the plugin in Data/NVSE/Plugins, its container doctor copies config/*.ini and appdata/ into
            // place (and fixes the registry) on every launch, so the setup .bat is only a fallback.
            val pluginWarning = if (dll == null) {
                val why = if (ttwAsset == null) "no plugin release found" else "plugin download failed"
                "Warning: ttw_dualscreen.dll not installed ($why). Use One-tap install to add it, " +
                    "or run ttw_thor_setup.bat once in GameNative after every INI update."
            } else {
                null
            }
            if (pluginWarning != null) pushLog(pluginWarning)
            val status = if (dll != null) {
                "TTW built & Thor-optimized + ttw_dualscreen.dll! Launch via nvse_loader.exe: the plugin " +
                    "auto-syncs INIs on start (ttw_thor_setup.bat is only a fallback)."
            } else {
                "TTW built & Thor-optimized, without ttw_dualscreen.dll."
            }
            onProgress(
                TtwBuildProgress(
                    running = false,
                    fraction = 1f,
                    status = status,
                    logTail = tail.toList(),
                    finishedOk = true,
                    // Shown in amber instead of the status line; the build itself still succeeded.
                    error = pluginWarning,
                ),
            )
        } catch (e: Exception) {
            onProgress(
                TtwBuildProgress(
                    running = false,
                    fraction = lastFraction,
                    status = "Build failed",
                    logTail = tail.toList(),
                    error = e.message ?: "Unknown error",
                ),
            )
        } finally {
            if (wakeLock?.isHeld == true) wakeLock.release()
        }
    }
}
