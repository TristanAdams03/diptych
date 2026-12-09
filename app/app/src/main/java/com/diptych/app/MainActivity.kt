package com.diptych.app

import android.Manifest
import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import com.diptych.app.display.FocusMode
import com.diptych.app.display.pickCompanionDisplay
import com.diptych.app.display.relocationTarget
import com.diptych.app.display.snapshot
import com.diptych.app.kh1.ui.MapScreen
import com.diptych.app.kh2.KH2_ID
import com.diptych.app.kh2.Kh2Diagnostics
import com.diptych.app.kh2.Kh2Screen
import com.diptych.app.kh2.Kh2Ui
import com.diptych.app.kh2.buildKh2Report
import com.diptych.app.notes.FieldNotesStore
import com.diptych.app.service.ConnectionService
import com.diptych.app.service.ConnectionSnapshot
import com.diptych.app.service.shouldAskNotifications
import com.diptych.app.service.shouldStartService
import com.diptych.app.shell.CATALOG
import com.diptych.app.shell.DownloadResult
import com.diptych.app.shell.GameEntry
import com.diptych.app.shell.GITHUB_RELEASES_PAGE
import com.diptych.app.shell.ReleaseSnapshot
import com.diptych.app.shell.SEEN_PREFS
import com.diptych.app.shell.SeenRecord
import com.diptych.app.shell.SHELL_PREFS
import com.diptych.app.shell.SeenStore
import com.diptych.app.shell.artworkEnabled
import com.diptych.app.shell.companionDisplayOverride
import com.diptych.app.shell.InstallResult
import com.diptych.app.shell.TtwBuildProgress
import com.diptych.app.shell.TtwBuilder
import com.diptych.app.shell.TtwBuilderPaths
import com.diptych.app.shell.downloadModZipToDownloads
import com.diptych.app.shell.installModToGameFolder
import com.diptych.app.shell.downloadedModName
import com.diptych.app.shell.downloadedModTag
import com.diptych.app.shell.fetchLatestReleases
import com.diptych.app.shell.kh1SpoilersEnabled
import com.diptych.app.shell.releaseChecksEnabled
import com.diptych.app.shell.setArtworkEnabled
import com.diptych.app.shell.setCompanionDisplayOverride
import com.diptych.app.shell.setDownloadedMod
import com.diptych.app.shell.setKh1SpoilersEnabled
import com.diptych.app.shell.setReleaseChecksEnabled
import com.diptych.app.shell.ShellActions
import com.diptych.app.shell.ShellEnv
import com.diptych.app.shell.ShellRoot
import com.diptych.app.shell.companionLabel
import com.diptych.app.ttw.TTW_ID
import com.diptych.app.ttw.TtwDiagnostics
import com.diptych.app.ttw.TtwScreen
import com.diptych.app.ttw.buildTtwReport
import com.diptych.app.ttw.diagnosticsGame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {
    private var focusMode: FocusMode? = null
    private val focusOn = mutableStateOf(true)
    private val showDiagnostics = mutableStateOf(false)
    /** The last mod handshake per game id; the service writes it, a listener keeps this current. */
    private val seen = mutableStateOf<Map<String, SeenRecord>>(emptyMap())
    private val gameNative = mutableStateOf<String?>(null)
    private val batteryExempt = mutableStateOf<Boolean?>(null)
    private val artwork = mutableStateOf(true)
    private val releaseChecks = mutableStateOf(true)
    private val kh1Spoilers = mutableStateOf(true)
    private val release = mutableStateOf<ReleaseSnapshot?>(null)
    private val downloadedMods = mutableStateOf<Map<String, String>>(emptyMap())
    private val downloadedModTags = mutableStateOf<Map<String, String>>(emptyMap())
    private val downloadingModId = mutableStateOf<String?>(null)
    private val installingModId = mutableStateOf<String?>(null)
    private val hasAllFilesAccess = mutableStateOf(false)
    private val ttwBuilderPaths = mutableStateOf(
        TtwBuilderPaths(
            destPath = File(Environment.getExternalStorageDirectory(), "Games/TTW").absolutePath,
        ),
    )
    private val ttwBuildProgress = mutableStateOf(TtwBuildProgress())
    private var pendingTtwPickTarget: String? = null
    private val pickTtwFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val target = pendingTtwPickTarget
        pendingTtwPickTarget = null
        if (uri != null && target != null) {
            val resolved = TtwBuilder.resolveTreeUri(uri)
            if (resolved == null) {
                Toast.makeText(this, "Pick a folder on internal storage or SD card", Toast.LENGTH_LONG).show()
            } else {
                val cur = ttwBuilderPaths.value
                ttwBuilderPaths.value = when (target) {
                    "fo3" -> cur.copy(fo3Path = resolved)
                    "fnv" -> cur.copy(fnvPath = resolved)
                    "dest" -> cur.copy(destPath = resolved)
                    else -> cur
                }
            }
        }
    }
    private val pickTtwMpiFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val resolved = TtwBuilder.resolveFileUri(uri)
            if (resolved == null) {
                Toast.makeText(this, "Pick the .mpi file from internal storage or Downloads", Toast.LENGTH_LONG).show()
            } else {
                ttwBuilderPaths.value = ttwBuilderPaths.value.copy(mpiPath = resolved)
            }
        }
    }
    private var pendingInstallEntry: GameEntry? = null
    private val pickGameFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val entry = pendingInstallEntry
        pendingInstallEntry = null
        if (uri != null && entry != null) {
            runOneTapInstall(entry, uri)
        }
    }
    private val displayOverride = mutableStateOf<Int?>(null)
    private val availableDisplays = mutableStateOf<List<Int>>(emptyList())
    // Held here: SharedPreferences keeps only a weak reference to its listeners.
    private val seenListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> readSeen() }

    /** The connection service's binder once connected. The service owns the socket; this activity only reads it. */
    private val service = mutableStateOf<ConnectionService.LocalBinder?>(null)
    private var bindRequested = false
    /** Lines logged before the service connects; flushed into the client's log when it does. */
    private val pendingLog = mutableListOf<String>()

    private val displayManager get() = getSystemService(DisplayManager::class.java)
    private val deviceLine get() = "${Build.MANUFACTURER} ${Build.MODEL} Android ${Build.VERSION.RELEASE}"

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val b = binder as ConnectionService.LocalBinder
            pendingLog.forEach(b.client::log)
            pendingLog.clear()
            service.value = b
            ensureStarted(bound = true, running = b.running) // a start that failed in onCreate is retried here
        }

        // Only when the service's process dies, which is ours too. Android reconnects when the service comes back.
        override fun onServiceDisconnected(name: ComponentName) {
            service.value = null
        }
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        log(if (granted) "notifications allowed" else "notifications denied: the service runs, its notification hidden")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (maybeRelocate()) return

        log("device $deviceLine, on display ${currentDisplayId()}")
        focusMode = FocusMode(this, ::log)
        ensureStarted(bound = false, running = ConnectionService.running)
        bindService(Intent(this, ConnectionService::class.java), connection, Context.BIND_AUTO_CREATE)
        bindRequested = true
        maybeAskNotifications()

        val seenPrefs = getSharedPreferences(SEEN_PREFS, Context.MODE_PRIVATE)
        seenPrefs.registerOnSharedPreferenceChangeListener(seenListener)
        readSeen()

        val shellPrefs = getSharedPreferences(SHELL_PREFS, Context.MODE_PRIVATE)
        artwork.value = shellPrefs.artworkEnabled()
        releaseChecks.value = shellPrefs.releaseChecksEnabled()
        kh1Spoilers.value = shellPrefs.kh1SpoilersEnabled()
        displayOverride.value = shellPrefs.companionDisplayOverride()
        readDownloadedMods(shellPrefs)
        refreshDevice()
        if (releaseChecks.value) refreshReleases()
        @Suppress("DEPRECATION")
        val ownVersion = packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        val actions = ShellActions(
            setArtwork = { on ->
                shellPrefs.setArtworkEnabled(on)
                artwork.value = on
            },
            setReleaseChecks = { on ->
                shellPrefs.setReleaseChecksEnabled(on)
                releaseChecks.value = on
                if (on) refreshReleases()
            },
            checkUpdates = { refreshReleases(notify = true) },
            downloadMod = { entry -> downloadMod(entry, shellPrefs) },
            installMod = { entry -> startOneTapInstall(entry) },
            grantFilesAccess = { openAllFilesAccessSettings() },
            pickTtwFo3 = { pendingTtwPickTarget = "fo3"; pickTtwFolder.launch(null) },
            pickTtwFnv = { pendingTtwPickTarget = "fnv"; pickTtwFolder.launch(null) },
            pickTtwMpi = { pickTtwMpiFile.launch(arrayOf("*/*")) },
            pickTtwDest = { pendingTtwPickTarget = "dest"; pickTtwFolder.launch(null) },
            startTtwBuild = { startTtwOnDeviceBuild(shellPrefs) },
            selectDisplayOverride = { id ->
                shellPrefs.setCompanionDisplayOverride(id)
                displayOverride.value = id
                if (id != null && id != currentDisplayId()) {
                    getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_LAST_RELOCATE, 0L).apply()
                    maybeRelocate(force = true)
                }
            },
            openGameNativeSettings = ::openGameNativeSettings,
            play = { playGameNative() },
            openUrl = ::openUrl,
            toggleDiagnostics = { showDiagnostics.value = !showDiagnostics.value },
        )
        val ttwNotesStore = FieldNotesStore(File(filesDir, "notes_ttw.json"))
        val kh1NotesStore = FieldNotesStore(File(filesDir, "notes_kh1.json"))
        val kh2NotesStore = FieldNotesStore(File(filesDir, "notes_kh2.json"))

        setContent {
            val b = service.value
            // A StateFlow hands over its current value on collect, so a rebind shows the true state at once.
            val snap by (b?.state ?: UNBOUND).collectAsState()
            val toggleFocus = {
                focusMode?.toggle()
                focusOn.value = focusMode?.enabled ?: false
            }
            ShellRoot(
                snapshot = snap,
                env = ShellEnv(
                    seen = seen.value,
                    gameNativeVersion = gameNative.value,
                    artworkEnabled = artwork.value,
                    batteryExempt = batteryExempt.value,
                    companionDisplayId = currentDisplayId(),
                    companionSize = displaySize(),
                    appVersion = ownVersion,
                    releaseChecksEnabled = releaseChecks.value,
                    release = release.value,
                    downloadedMods = downloadedMods.value,
                    downloadedModTags = downloadedModTags.value,
                    downloadingModId = downloadingModId.value,
                    installingModId = installingModId.value,
                    hasAllFilesAccess = hasAllFilesAccess.value,
                    ttwBuilderPaths = ttwBuilderPaths.value,
                    ttwBuildProgress = ttwBuildProgress.value,
                    displayOverride = displayOverride.value,
                    availableDisplays = availableDisplays.value,
                ),
                actions = actions,
                showDiagnostics = showDiagnostics.value,
                diagnostics = {
                    // One diagnostics screen per link; the game that is (or was last) talking gets it.
                    when (diagnosticsGame(snap)) {
                        TTW_ID -> {
                            val liveTtw by (b?.ttw?.ui ?: NO_TTW).collectAsState()
                            val ttwLog by (b?.ttw?.log ?: NO_LOG).collectAsState()
                            TtwDiagnostics(
                                ui = if (b != null) liveTtw else snap.ttw,
                                log = ttwLog,
                                focusOn = focusOn.value,
                                onEquip = { b?.ttw?.equipFirstWeapon() },
                                onDumpWorld = { b?.ttw?.dumpWorld() },
                                onToggleFocus = toggleFocus,
                                onCopyReport = { copyTtwReport() },
                            )
                        }
                        KH2_ID -> {
                            val liveKh2 by (b?.kh2?.ui ?: NO_KH2).collectAsState()
                            val kh2Log by (b?.kh2?.log ?: NO_LOG).collectAsState()
                            Kh2Diagnostics(
                                ui = if (b != null) liveKh2 else snap.kh2,
                                log = kh2Log,
                                focusOn = focusOn.value,
                                onFetchModLog = { b?.kh2?.fetchModLog() },
                                onToggleFocus = toggleFocus,
                                onCopyReport = { copyKh2Report() },
                            )
                        }
                        else -> {
                            val liveKh1 by (b?.client?.ui ?: NO_KH1).collectAsState()
                            val log by (b?.client?.log ?: NO_LOG).collectAsState()
                            SpikeScreen(
                                ui = if (b != null) liveKh1 else snap.ui,
                                log = log,
                                focusOn = focusOn.value,
                                onFetchModLog = { b?.client?.fetchModLog() },
                                onTestJump = { b?.client?.testPress(0x20, 150) },
                                onTestCast = { b?.client?.testPress(0x14, 300) },
                                onToggleFocus = toggleFocus,
                                onCopyReport = { copyReport() },
                            )
                        }
                    }
                },
                companion = { gameId ->
                    when (gameId) {
                        TTW_ID -> {
                            val ttwNotes by ttwNotesStore.notes.collectAsState()
                            TtwScreen(
                                ui = snap.ttw,
                                connection = companionLabel(snap),
                                onEquip = { b?.ttw?.equipFirstWeapon() },
                                onDumpWorld = { b?.ttw?.dumpWorld() },
                                onRefreshInventory = { b?.ttw?.fetchInventory() },
                                onEquipItem = { formId -> b?.ttw?.equipItem(formId) },
                                onRefreshCharacter = { b?.ttw?.fetchCharacter() },
                                onRefreshQuests = { b?.ttw?.fetchQuests() },
                                onSetActiveQuest = { formId -> b?.ttw?.setActiveQuest(formId) },
                                onQuickSave = { b?.ttw?.quickSave() },
                                notes = ttwNotes,
                                onAddNote = { text, tag -> ttwNotesStore.add(text, tag) },
                                onToggleNote = { id -> ttwNotesStore.toggle(id) },
                                onDeleteNote = { id -> ttwNotesStore.remove(id) },
                                onClearDoneNotes = { ttwNotesStore.clearCompleted() },
                                liveUiFlow = b?.ttw?.ui,
                            )
                        }
                        KH2_ID -> {
                            val kh2Notes by kh2NotesStore.notes.collectAsState()
                            Kh2Screen(
                                view = snap.kh2View,
                                connection = companionLabel(snap),
                                notes = kh2Notes,
                                onAddNote = { text, tag -> kh2NotesStore.add(text, tag) },
                                onToggleNote = { id -> kh2NotesStore.toggle(id) },
                                onDeleteNote = { id -> kh2NotesStore.remove(id) },
                                onClearDoneNotes = { kh2NotesStore.clearCompleted() },
                            )
                        }
                        else -> {
                            val kh1Notes by kh1NotesStore.notes.collectAsState()
                            MapScreen(
                                view = snap.view,
                                connection = companionLabel(snap),
                                onReport = ::reportWrong,
                                pendingSpellBit = snap.pendingSpellBit,
                                pendingItemId = snap.pendingItemId,
                                actionNote = snap.actionNote,
                                onCastShortcut = { spellBit, targetIdx -> b?.castShortcut(spellBit, targetIdx) },
                                onUseItem = { itemId, targetIdx -> b?.useItem(itemId, targetIdx) },
                                showSpoilers = kh1Spoilers.value,
                                onToggleSpoilers = {
                                    val next = !kh1Spoilers.value
                                    shellPrefs.setKh1SpoilersEnabled(next)
                                    kh1Spoilers.value = next
                                },
                                notes = kh1Notes,
                                onAddNote = { text, tag -> kh1NotesStore.add(text, tag) },
                                onToggleNote = { id -> kh1NotesStore.toggle(id) },
                                onDeleteNote = { id -> kh1NotesStore.remove(id) },
                                onClearDoneNotes = { kh1NotesStore.clearCompleted() },
                                worldGuide = { id -> b?.worldDef(id) },
                            )
                        }
                    }
                },
                clock = SystemClock::elapsedRealtime, // monotonic: the 10 s grace and the idle dim
            )
        }
    }

    override fun onResume() {
        super.onResume()
        refreshDevice() // installed or updated while we were away
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        focusMode?.onWindowFocusChanged(hasFocus)
        // Diptych stays resumed on the bottom screen while GameNative is installed or updated on top; a touch back
        // here re-reads the version, so the status line can't go stale.
        if (hasFocus) refreshDevice()
    }

    override fun onDestroy() {
        getSharedPreferences(SEEN_PREFS, Context.MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(seenListener)
        focusMode?.onDestroy()
        // Unbind only: the service keeps the link (and keeps reconnecting) after this activity is gone.
        if (bindRequested) runCatching { unbindService(connection) }
        bindRequested = false
        service.value = null
        super.onDestroy()
    }

    private fun currentDisplayId(): Int = display?.displayId ?: 0

    private fun log(line: String) {
        val client = service.value?.client
        if (client != null) client.log(line) else pendingLog += line
    }

    private fun ensureStarted(bound: Boolean, running: Boolean) {
        if (!shouldStartService(bound, running)) return
        try {
            startForegroundService(Intent(this, ConnectionService::class.java))
        } catch (e: RuntimeException) { // e.g. ForegroundServiceStartNotAllowedException; the bind still connects
            log("service start failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** API 33+: ask for POST_NOTIFICATIONS once, on first launch. Denied is fine: the service runs regardless. */
    private fun maybeAskNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return // granted at install; nothing to ask
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val granted = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!shouldAskNotifications(Build.VERSION.SDK_INT, prefs.getBoolean(KEY_ASKED_NOTIFICATIONS, false), granted)) return
        prefs.edit().putBoolean(KEY_ASKED_NOTIFICATIONS, true).apply()
        askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /**
     * If we're not on the companion display, relaunch there once (10 s cooldown) and finish.
     * Only ever relaunches *to* the picked companion display, never to display 0.
     */
    private fun maybeRelocate(force: Boolean = false): Boolean {
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val shellPrefs = getSharedPreferences(SHELL_PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val target = relocationTarget(
            current = currentDisplayId(),
            picked = pickCompanionDisplay(displayManager.snapshot(), overrideId = shellPrefs.companionDisplayOverride()),
            relocated = if (force) false else intent.getBooleanExtra(EXTRA_RELOCATED, false),
            lastRelocateMs = prefs.getLong(KEY_LAST_RELOCATE, 0L),
            nowMs = now,
        ) ?: return false
        prefs.edit().putLong(KEY_LAST_RELOCATE, now).apply()
        val relaunch = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            .putExtra(EXTRA_RELOCATED, true)
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(target)
        return try {
            startActivity(relaunch, options.toBundle())
            finishAndRemoveTask()
            true
        } catch (e: RuntimeException) { // SecurityException etc.: stay where we are
            Toast.makeText(this, "relocate to display $target failed: ${e.message}", Toast.LENGTH_LONG).show()
            false
        }
    }

    private fun readSeen() {
        val store = SeenStore(getSharedPreferences(SEEN_PREFS, Context.MODE_PRIVATE))
        seen.value = CATALOG.mapNotNull { e -> store.get(e.id)?.let { e.id to it } }.toMap()
    }

    private fun refreshDevice() {
        gameNative.value = gameNativeVersion()
        batteryExempt.value = getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(GAMENATIVE)
        hasAllFilesAccess.value = Environment.isExternalStorageManager()
        availableDisplays.value = displayManager.snapshot().filter { it.isOn && !it.isPrivate }.map { it.id }
    }

    private fun readDownloadedMods(shellPrefs: SharedPreferences) {
        downloadedMods.value = CATALOG.mapNotNull { e -> shellPrefs.downloadedModName(e.id)?.let { e.id to it } }.toMap()
        downloadedModTags.value = CATALOG.mapNotNull { e -> shellPrefs.downloadedModTag(e.id)?.let { e.id to it } }.toMap()
    }

    private fun refreshReleases(notify: Boolean = false) {
        lifecycleScope.launch {
            val snap = fetchLatestReleases()
            if (snap != null) {
                release.value = snap
                if (notify) Toast.makeText(this@MainActivity, "Checked GitHub: latest ${snap.latestTag}", Toast.LENGTH_SHORT).show()
            } else if (notify) {
                Toast.makeText(this@MainActivity, "Couldn't reach GitHub Releases", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun downloadMod(entry: GameEntry, shellPrefs: SharedPreferences) {
        val asset = release.value?.mods?.get(entry.id)
        if (asset == null) {
            openUrl(entry.modAsset ?: GITHUB_RELEASES_PAGE)
            return
        }
        downloadingModId.value = entry.id
        lifecycleScope.launch {
            val res = downloadModZipToDownloads(this@MainActivity, asset)
            downloadingModId.value = null
            when (res) {
                is DownloadResult.Ok -> {
                    shellPrefs.setDownloadedMod(entry.id, res.fileName, res.versionTag)
                    readDownloadedMods(shellPrefs)
                    Toast.makeText(this@MainActivity, "Saved Download/Diptych/${res.fileName}", Toast.LENGTH_LONG).show()
                }
                is DownloadResult.Failed -> {
                    Toast.makeText(this@MainActivity, res.reason, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun startOneTapInstall(entry: GameEntry) {
        if (release.value?.mods?.get(entry.id) == null) {
            openUrl(entry.modAsset ?: GITHUB_RELEASES_PAGE)
            return
        }
        pendingInstallEntry = entry
        val hint = if (entry.id == "ttw") {
            "Select your Fallout New Vegas folder"
        } else {
            "Select your KINGDOM HEARTS 1.5+2.5 folder"
        }
        Toast.makeText(this, hint, Toast.LENGTH_SHORT).show()
        pickGameFolder.launch(null)
    }

    private fun runOneTapInstall(entry: GameEntry, treeUri: Uri) {
        val asset = release.value?.mods?.get(entry.id)
        val shellPrefs = getSharedPreferences("diptych_shell", Context.MODE_PRIVATE)
        installingModId.value = entry.id
        lifecycleScope.launch {
            val res = installModToGameFolder(this@MainActivity, entry, treeUri, asset)
            installingModId.value = null
            when (res) {
                is InstallResult.Ok -> {
                    shellPrefs.setDownloadedMod(entry.id, asset?.name ?: "${entry.id}.zip", res.versionTag)
                    readDownloadedMods(shellPrefs)
                    Toast.makeText(this@MainActivity, res.summary, Toast.LENGTH_LONG).show()
                }
                is InstallResult.Failed -> {
                    Toast.makeText(this@MainActivity, res.reason, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun openAllFilesAccessSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:$packageName"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun startTtwOnDeviceBuild(shellPrefs: SharedPreferences) {
        if (ttwBuildProgress.value.running) return
        val p = ttwBuilderPaths.value
        val asset = release.value?.mods?.get("ttw")
        lifecycleScope.launch {
            TtwBuilder.runBuild(
                context = this@MainActivity,
                fo3Path = p.fo3Path,
                fnvPath = p.fnvPath,
                mpiPath = p.mpiPath,
                destPath = p.destPath,
                ttwAsset = asset,
            ) { prog ->
                ttwBuildProgress.value = prog
                if (prog.finishedOk && asset != null) {
                    shellPrefs.setDownloadedMod("ttw", asset.name, asset.versionTag)
                    readDownloadedMods(shellPrefs)
                }
            }
        }
    }

    private fun openGameNativeSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$GAMENATIVE"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Couldn't open GameNative app settings", Toast.LENGTH_SHORT).show()
        }
    }

    /** "1240 x 1080" for the display this activity is on; empty when unknown. */
    private fun displaySize(): String {
        val m = display?.mode ?: return ""
        return "${m.physicalWidth} x ${m.physicalHeight}"
    }

    private fun gameNativeVersion(): String? = try {
        @Suppress("DEPRECATION") // the PackageInfoFlags overload is API 33+; minSdk is 30
        packageManager.getPackageInfo(GAMENATIVE, 0).versionName
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    /**
     * Play: GameNative's own launch intent, on the game display (0). Started from here without a display, Android
     * would open it on this (the companion) display. Only GameNative ever goes to display 0, never this activity.
     */
    private fun playGameNative() {
        val launch = packageManager.getLaunchIntentForPackage(GAMENATIVE)
        if (launch == null) {
            Toast.makeText(this, "GameNative not found", Toast.LENGTH_SHORT).show()
            return
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(launch, ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle())
        } catch (e: RuntimeException) { // SecurityException etc. No retry without a display: it would land down here.
            log("play on display 0 failed: ${e.javaClass.simpleName}: ${e.message}")
            Toast.makeText(this, "Couldn't open GameNative on the top screen", Toast.LENGTH_LONG).show()
        }
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "No browser to open $url", Toast.LENGTH_LONG).show()
        }
    }

    /** Copies the diagnostics report; false before the service has connected. */
    private fun copyReport(): Boolean {
        val client = service.value?.client ?: return false
        val report = buildReport(client.ui.value, client.log.value, deviceLine, displayManager.snapshot())
        getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("Diptych spike report", report))
        client.log("report copied (${report.length} chars)")
        return true
    }

    private fun copyTtwReport() {
        val client = service.value?.ttw ?: return
        val report = buildTtwReport(client.ui.value, client.log.value, deviceLine, displayManager.snapshot())
        getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("Diptych TTW report", report))
        client.log("report copied (${report.length} chars)")
    }

    private fun copyKh2Report() {
        val client = service.value?.kh2 ?: return
        val report = buildKh2Report(client.ui.value, client.log.value, deviceLine, displayManager.snapshot())
        getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("Diptych KH2 report", report))
        client.log("report copied (${report.length} chars)")
    }

    private fun reportWrong() {
        val copied = copyReport()
        Toast.makeText(this, if (copied) "Copied: paste it to Claude" else "Not connected yet", Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val EXTRA_RELOCATED = "relocated"
        private const val PREFS = "spike"
        private const val KEY_LAST_RELOCATE = "lastRelocateMs"
        private const val KEY_ASKED_NOTIFICATIONS = "askedNotifications"
        private const val GAMENATIVE = "app.gamenative"
    }
}

/** What the screens show in the moment before the service connects. */
private val UNBOUND: StateFlow<ConnectionSnapshot> = MutableStateFlow(ConnectionSnapshot()).asStateFlow()
private val NO_LOG: StateFlow<List<String>> = MutableStateFlow(emptyList<String>()).asStateFlow()
private val NO_KH1: StateFlow<SpikeUi> = MutableStateFlow(SpikeUi()).asStateFlow()
private val NO_TTW: StateFlow<com.diptych.app.ttw.TtwUi> = MutableStateFlow(com.diptych.app.ttw.TtwUi()).asStateFlow()
private val NO_KH2: StateFlow<Kh2Ui> = MutableStateFlow(Kh2Ui()).asStateFlow()
