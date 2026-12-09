package com.diptych.app.shell

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.core.content.getSystemService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

sealed interface InstallResult {
    data class Ok(val summary: String, val versionTag: String) : InstallResult
    data class Failed(val reason: String) : InstallResult
}

private data class TreeNode(val docId: String, val name: String, val isDir: Boolean)

private fun listChildren(resolver: ContentResolver, treeUri: Uri, parentDocId: String): List<TreeNode> {
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
    val out = ArrayList<TreeNode>()
    val cols = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
    )
    resolver.query(childrenUri, cols, null, null, null)?.use { c ->
        val idIdx = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        val nameIdx = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val mimeIdx = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
        while (c.moveToNext()) {
            val id = c.getString(idIdx)
            val name = c.getString(nameIdx) ?: continue
            val mime = c.getString(mimeIdx)
            out.add(TreeNode(id, name, mime == DocumentsContract.Document.MIME_TYPE_DIR))
        }
    }
    return out
}

private fun findChild(children: List<TreeNode>, name: String, wantDir: Boolean? = null): TreeNode? =
    children.firstOrNull {
        it.name.equals(name, ignoreCase = true) && (wantDir == null || it.isDir == wantDir)
    }

private fun ensureDir(resolver: ContentResolver, treeUri: Uri, parentDocId: String, name: String): String {
    val existing = findChild(listChildren(resolver, treeUri, parentDocId), name, wantDir = true)
    if (existing != null) return existing.docId
    val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
    val created = DocumentsContract.createDocument(
        resolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, name,
    ) ?: throw IOException("Couldn't create folder $name")
    return DocumentsContract.getDocumentId(created)
}

private fun writeTreeFile(
    resolver: ContentResolver,
    treeUri: Uri,
    parentDocId: String,
    fileName: String,
    mimeType: String,
    bytes: ByteArray,
) {
    val existing = findChild(listChildren(resolver, treeUri, parentDocId), fileName, wantDir = false)
    val docUri = if (existing != null) {
        DocumentsContract.buildDocumentUriUsingTree(treeUri, existing.docId)
    } else {
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        DocumentsContract.createDocument(resolver, parentUri, mimeType, fileName)
            ?: throw IOException("Couldn't create $fileName")
    }
    resolver.openOutputStream(docUri, "wt")?.use { out ->
        out.write(bytes)
    } ?: throw IOException("Couldn't write $fileName")
}

private fun readTreeFile(resolver: ContentResolver, treeUri: Uri, docId: String): ByteArray {
    val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
    return resolver.openInputStream(uri)?.use { it.readBytes() }
        ?: throw IOException("Couldn't read existing file")
}

private fun downloadZipBytes(asset: ReleaseAsset): ByteArray {
    val req = Request.Builder().url(asset.downloadUrl).header("User-Agent", "Diptych-Android").build()
    ReleaseClient.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) throw IOException("Download failed (HTTP ${resp.code})")
        val body = resp.body ?: throw IOException("Empty download response")
        return body.bytes()
    }
}

private fun extractZipEntries(zipBytes: ByteArray): Map<String, ByteArray> {
    val files = LinkedHashMap<String, ByteArray>()
    ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
        while (true) {
            val entry = zis.nextEntry ?: break
            if (!entry.isDirectory) {
                val baseName = entry.name.substringAfterLast('/').substringAfterLast('\\')
                if (baseName.isNotEmpty()) {
                    files[baseName] = zis.readBytes()
                }
            }
            zis.closeEntry()
        }
    }
    return files
}

/**
 * Installs [entry]'s mod files straight into the user-picked game folder ([treeUri]) using Android SAF.
 * - For TTW: writes `ttw_dualscreen.dll` + `ttw_dualscreen.ini` into `Data/NVSE/Plugins/` (and adds a Thor-tuned
 *   `dxvk.conf` at game root if missing).
 * - For KH1/KH2: writes `dinput8.dll` into the ReMIX root, installs the lightweight launcher `.exe` if present
 *   in `Download/Diptych/` or the mod zip (backing up the original once as `.bak`), and copies `WINEDLLOVERRIDES`.
 */
suspend fun installModToGameFolder(
    context: Context,
    entry: GameEntry,
    treeUri: Uri,
    asset: ReleaseAsset?,
): InstallResult = withContext(Dispatchers.IO) {
    if (asset == null) {
        return@withContext InstallResult.Failed("Check for updates first so Diptych knows the mod release URL")
    }
    val resolver = context.contentResolver
    val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
    try {
        val zipBytes = downloadZipBytes(asset)
        val entries = extractZipEntries(zipBytes)
        if (entry.id == "ttw") {
            val rootChildren = listChildren(resolver, treeUri, rootDocId)
            val hasNvse = findChild(rootChildren, "Plugins", wantDir = true) != null
            val hasData = findChild(rootChildren, "Data", wantDir = true) != null
            val hasExe = findChild(rootChildren, "FalloutNV.exe", wantDir = false) != null
            val pluginsDocId = when {
                hasNvse -> ensureDir(resolver, treeUri, rootDocId, "Plugins")
                findChild(rootChildren, "NVSE", wantDir = true) != null -> {
                    val nvseId = ensureDir(resolver, treeUri, rootDocId, "NVSE")
                    ensureDir(resolver, treeUri, nvseId, "Plugins")
                }
                else -> {
                    val dataId = ensureDir(resolver, treeUri, rootDocId, "Data")
                    val nvseId = ensureDir(resolver, treeUri, dataId, "NVSE")
                    ensureDir(resolver, treeUri, nvseId, "Plugins")
                }
            }
            val dll = entries["ttw_dualscreen.dll"]
                ?: return@withContext InstallResult.Failed("ttw_dualscreen.dll missing from release zip")
            writeTreeFile(resolver, treeUri, pluginsDocId, "ttw_dualscreen.dll", "application/octet-stream", dll)
            entries["ttw_dualscreen.ini"]?.let { ini ->
                writeTreeFile(resolver, treeUri, pluginsDocId, "ttw_dualscreen.ini", "text/plain", ini)
            }

            fun tuneTreeIni(
                dirId: String,
                fileName: String,
                overrides: Map<String, Map<String, String>>,
                createIfMissing: Boolean,
            ): Boolean {
                val children = listChildren(resolver, treeUri, dirId)
                val existing = findChild(children, fileName, wantDir = false)
                if (existing == null && !createIfMissing) return false
                val existingText = existing?.let {
                    String(readTreeFile(resolver, treeUri, it.docId), Charsets.UTF_8)
                }
                if (existing != null && findChild(children, "$fileName.bak", wantDir = false) == null) {
                    writeTreeFile(
                        resolver, treeUri, dirId, "$fileName.bak", "application/octet-stream",
                        existingText!!.toByteArray(Charsets.UTF_8),
                    )
                }
                val merged = TtwTuning.mergeIni(existingText, overrides)
                writeTreeFile(resolver, treeUri, dirId, fileName, "text/plain", merged.toByteArray(Charsets.UTF_8))
                return true
            }

            tuneTreeIni(pluginsDocId, "NVTF.ini", TtwTuning.NVTF_OVERRIDES, createIfMissing = false)
            tuneTreeIni(pluginsDocId, "nvse_stewie_tweaks.ini", TtwTuning.STEWIE_OVERRIDES, createIfMissing = false)
            tuneTreeIni(pluginsDocId, "ttw_dualscreen.ini", TtwTuning.TTW_PLUGIN_OVERRIDES, createIfMissing = false)

            var extras = ""
            if (hasData || hasExe) {
                val nvseDirId = findChild(
                    listChildren(resolver, treeUri, findChild(rootChildren, "Data", wantDir = true)?.docId ?: rootDocId),
                    "NVSE",
                    wantDir = true,
                )?.docId
                if (nvseDirId != null) {
                    tuneTreeIni(nvseDirId, "nvse_config.ini", TtwTuning.NVSE_CONFIG_OVERRIDES, createIfMissing = false)
                }
                val configId = ensureDir(resolver, treeUri, rootDocId, "config")
                tuneTreeIni(configId, "FalloutCustom.ini", TtwTuning.CUSTOM_OVERRIDES, createIfMissing = true)
                tuneTreeIni(configId, "FalloutPrefs.ini", TtwTuning.PREFS_OVERRIDES, createIfMissing = true)
                writeTreeFile(
                    resolver, treeUri, rootDocId, "dxvk.conf", "text/plain",
                    TtwTuning.DXVK_CONF_TEXT.toByteArray(Charsets.UTF_8),
                )
                writeTreeFile(
                    resolver, treeUri, rootDocId, "ttw_thor_setup.bat", "text/plain",
                    TtwTuning.THOR_SETUP_BAT.toByteArray(Charsets.UTF_8),
                )
                extras = " + Thor 60 FPS INIs, dxvk.conf, and ttw_thor_setup.bat"
            }
            InstallResult.Ok("Installed TTW plugin into Data/NVSE/Plugins$extras", asset.versionTag)
        } else {
            val dll = entries["dinput8.dll"]
                ?: return@withContext InstallResult.Failed("dinput8.dll missing from release zip")
            writeTreeFile(resolver, treeUri, rootDocId, "dinput8.dll", "application/octet-stream", dll)

            // Install lightweight KH launcher if bundled in the release zip or staged in Download/Diptych/.
            val launcherName = "KINGDOM HEARTS HD 1.5+2.5 ReMIX.exe"
            val stagedLauncher = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "Diptych/$launcherName",
            )
            val launcherBytes = entries[launcherName]
                ?: stagedLauncher.takeIf { it.isFile && it.length() > 0L }?.readBytes()
            var launcherNote = ""
            if (launcherBytes != null) {
                val rootChildren = listChildren(resolver, treeUri, rootDocId)
                val existingExe = findChild(rootChildren, launcherName, wantDir = false)
                val existingBak = findChild(rootChildren, "$launcherName.bak", wantDir = false)
                if (existingExe != null && existingBak == null) {
                    val orig = readTreeFile(resolver, treeUri, existingExe.docId)
                    // Back up the original launcher once (skip if it's already our tiny <512KB lightweight launcher).
                    if (orig.size > 512 * 1024) {
                        writeTreeFile(resolver, treeUri, rootDocId, "$launcherName.bak", "application/octet-stream", orig)
                    }
                }
                writeTreeFile(resolver, treeUri, rootDocId, launcherName, "application/octet-stream", launcherBytes)
                launcherNote = " + lightweight launcher"
            }

            withContext(Dispatchers.Main) {
                context.getSystemService<ClipboardManager>()?.setPrimaryClip(
                    ClipData.newPlainText("WINEDLLOVERRIDES", "dinput8=n,b"),
                )
            }
            InstallResult.Ok(
                "Installed dinput8.dll$launcherNote (copied dinput8=n,b to clipboard)",
                asset.versionTag,
            )
        }
    } catch (e: Exception) {
        InstallResult.Failed(e.message ?: "Install failed")
    }
}
