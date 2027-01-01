package com.dfdx047.dragonrage

import android.app.Application
import android.app.LocaleManager
import android.os.Build
import android.os.LocaleList
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dfdx047.dragonrage.data.ActivityLog
import com.dfdx047.dragonrage.data.AppUpdates
import com.dfdx047.dragonrage.data.CatalogState
import com.dfdx047.dragonrage.data.EngineSettings
import com.dfdx047.dragonrage.data.Renderer
import com.dfdx047.dragonrage.data.Net
import com.dfdx047.dragonrage.data.TextureCatalog
import com.dfdx047.dragonrage.data.UpdateState
import com.dfdx047.dragonrage.data.formatBytes
import com.dfdx047.dragonrage.data.zipUnpackedSize
import com.dfdx047.dragonrage.data.ExtraItem
import com.dfdx047.dragonrage.data.ExtraKind
import com.dfdx047.dragonrage.data.FileMod
import com.dfdx047.dragonrage.data.Bt4Installer
import com.dfdx047.dragonrage.data.Game
import com.dfdx047.dragonrage.data.GameDataInstaller
import com.dfdx047.dragonrage.data.TagTeamImport
import com.dfdx047.dragonrage.data.GamePaths
import com.dfdx047.dragonrage.data.GpuDriver
import com.dfdx047.dragonrage.data.GpuDrivers
import com.dfdx047.dragonrage.data.GpuProfiles
import com.dfdx047.dragonrage.data.DriverAsset
import com.dfdx047.dragonrage.data.DriverRelease
import com.dfdx047.dragonrage.data.DriverSource
import com.dfdx047.dragonrage.data.DriverSources
import com.dfdx047.dragonrage.data.PerfReport
import com.dfdx047.dragonrage.data.LastRun
import com.dfdx047.dragonrage.data.OnlineState
import com.dfdx047.dragonrage.data.OnlineStatus
import com.dfdx047.dragonrage.data.LogExport
import com.dfdx047.dragonrage.data.ImportResult
import com.dfdx047.dragonrage.data.InstallState
import com.dfdx047.dragonrage.data.Mods
import com.dfdx047.dragonrage.data.TexturePack
import com.dfdx047.dragonrage.data.TexturePacks
import com.dfdx047.dragonrage.data.UiPrefs
import com.dfdx047.dragonrage.engine.EngineBridge
import com.dfdx047.dragonrage.touch.TouchConfig
import com.dfdx047.dragonrage.touch.TouchStore
import com.dfdx047.dragonrage.ui.theme.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/** A long operation in progress (shown as a bar with its text). */
data class Busy(val title: String, val detail: String = "")

class AppViewModel @JvmOverloads constructor(app: Application, val game: Game = Game.BT3) : AndroidViewModel(app) {
    val paths = GamePaths(app, game).also {
        it.ensure()
        ActivityLog.init(it)
        ActivityLog.info("app", "opened (${game.id}): ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), PC release ${BuildConfig.PORT_RELEASE}, Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}")
    }
    private val resolver = app.contentResolver
    private val installer = GameDataInstaller(app, paths, resolver)
    /** The Tag Team / Power Scale import (the PC v0.4.1 recipe applied to the player's BETA 8 image). */
    val tagTeam = TagTeamImport(paths, resolver, app.assets)
    /** The PC v0.5 game data over that import (the PC's own update package). */
    val tagTeamV05 = com.dfdx047.dragonrage.data.TagTeamV05Update(paths)
    /** Budokai Tenkaichi 4's set-up (its own: the image is checked and read in place); null for Budokai Tenkaichi 3. */
    private val bt4 = if (game == Game.BT4) Bt4Installer(app, paths, resolver) else null
    private val packs = TexturePacks(app, paths, resolver)
    private val mods = Mods(app, paths, resolver)
    private val settings = EngineSettings(paths.settings).also {
        // 4:3 unless the player chose a shape: the engine's own default on Android is the screen's shape (gs_draw.c),
        // which widens the fights and stretches the menus on a phone
        if (game == Game.BT3 && it.get(EngineSettings.ASPECT, -1) == -1) it.set(EngineSettings.ASPECT, EngineSettings.ASPECT_DEFAULT)
        // 1x unless the player chose a resolution (the engine's own default is 2x)
        if (game == Game.BT3 && it.get(EngineSettings.SCALE4, -1) == -1 && it.get(EngineSettings.SCALE, -1) == -1) {
            it.set(EngineSettings.SCALE4, 4)
            it.set(EngineSettings.SCALE, 1)
        }
    }
    private val ui = UiPrefs.get(app)

    val uiState = ui.state
    val engineAvailable = EngineBridge.isAvailable(app, game.engine)

    private val _install = MutableStateFlow(bt4?.currentState() ?: installer.currentState())
    val install: StateFlow<InstallState> = _install.asStateFlow()

    private val _packs = MutableStateFlow<List<TexturePack>>(emptyList())
    val texturePacks: StateFlow<List<TexturePack>> = _packs.asStateFlow()

    private val _mods = MutableStateFlow<List<FileMod>>(emptyList())
    val fileMods: StateFlow<List<FileMod>> = _mods.asStateFlow()

    private val _stages = MutableStateFlow<List<ExtraItem>>(emptyList())
    val stages: StateFlow<List<ExtraItem>> = _stages.asStateFlow()

    private val _songs = MutableStateFlow<List<ExtraItem>>(emptyList())
    val songs: StateFlow<List<ExtraItem>> = _songs.asStateFlow()

    private val _settings = MutableStateFlow(settings.snapshot())
    val engineSettings: StateFlow<Map<String, Int>> = _settings.asStateFlow()

    private val touchStore = TouchStore(paths.root)
    private val _touch = MutableStateFlow(touchStore.load())
    /** The on-screen controller (touch_controls.json, read by the game's process at start). */
    val touch: StateFlow<TouchConfig> = _touch.asStateFlow()

    fun updateTouch(c: TouchConfig) {
        _touch.value = c
        viewModelScope.launch(Dispatchers.IO) { touchStore.save(c) }
    }

    // ---- GPU drivers (adrenotools) and bug reports

    private val drivers = GpuDrivers(app, resolver)
    private val _drivers = MutableStateFlow(drivers.list())
    val gpuDrivers: StateFlow<List<GpuDriver>> = _drivers.asStateFlow()
    private val _driver = MutableStateFlow(drivers.selected()?.id)
    /** The chosen driver's id; null = the system's. */
    val gpuDriver: StateFlow<String?> = _driver.asStateFlow()

    fun importDriver(uri: Uri) = viewModelScope.launch(Dispatchers.IO) {
        ActivityLog.info("driver", "import: ${ActivityLog.describe(resolver, uri)}")
        val r = runCatching { drivers.import(uri) }
        val d = r.getOrNull()
        _drivers.value = drivers.list()
        if (d == null) {
            ActivityLog.fail("driver", "import failed (not a driver .zip?)", r.exceptionOrNull())
            failed(R.string.fail_driver_title, str(R.string.driver_bad_zip))
        } else {
            ActivityLog.info("driver", "imported: ${d.name} (${d.id})")
            drivers.select(d.id)
            _driver.value = d.id
            say(str(R.string.driver_imported, d.name))
        }
    }

    fun selectDriver(id: String?) = viewModelScope.launch(Dispatchers.IO) {
        ActivityLog.info("driver", "chosen: ${id ?: "the system's"}")
        drivers.select(id)
        _driver.value = drivers.selected()?.id
    }

    fun deleteDriver(d: GpuDriver) = viewModelScope.launch(Dispatchers.IO) {
        ActivityLog.info("driver", "removed: ${d.name}")
        drivers.delete(d)
        _drivers.value = drivers.list()
        _driver.value = drivers.selected()?.id
    }

    private val _logShare = MutableSharedFlow<Uri>(extraBufferCapacity = 1)
    /** A report saved in Downloads, to offer for sharing. */
    val logShare: SharedFlow<Uri> = _logShare.asSharedFlow()

    fun exportLog() = viewModelScope.launch(Dispatchers.IO) {
        runCatching { LogExport(getApplication(), paths).saveToDownloads() }
            .onSuccess { (uri, name) ->
                say(str(R.string.log_saved, name))
                _logShare.tryEmit(uri)
            }
            .onFailure {
                ActivityLog.fail("log", "export failed", it)
                say(str(R.string.log_failed, it.message ?: ""))
            }
    }

    /** Saves a report and opens the share sheet at once (pages without the Debug page's log card, Textures). */
    fun exportLogAndShare() = viewModelScope.launch(Dispatchers.IO) {
        val log = autoLog()
        if (log == null) say(str(R.string.log_auto_failed)) else _texFail.value = TexFail("", log)
    }

    private val _busy = MutableStateFlow<Busy?>(null)
    val busy: StateFlow<Busy?> = _busy.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var installJob: Job? = null

    init {
        refreshAll()
        // an earlier version's update file left beside data that is already current (hundreds of MB of nothing)
        viewModelScope.launch(Dispatchers.IO) { runCatching { tagTeamV05.dropOldZips() } }
    }

    // ---- renderer: Vulkan, or OpenGL ES (chosen by itself for Mali GPUs)

    private val _gpuName = MutableStateFlow("")
    /** The GPU's name as its OpenGL ES driver gives it ("" until known). */
    val gpuName: StateFlow<String> = _gpuName.asStateFlow()

    // ---- the GPU's tier and its settings (offered once; again from the Debug page)

    private val _gpuOffer = MutableStateFlow<GpuProfiles.Profile?>(null)
    /** Recommended settings for this GPU waiting for the player's yes or no (a dialog). */
    val gpuOffer: StateFlow<GpuProfiles.Profile?> = _gpuOffer.asStateFlow()

    fun gpuProfile(): GpuProfiles.Profile? = GpuProfiles.profile(_gpuName.value)

    fun offerGpuProfile() {
        val p = gpuProfile()
        if (p == null) say(str(R.string.gpu_unknown_tier, _gpuName.value.ifEmpty { "?" })) else _gpuOffer.value = p
    }

    fun acceptGpuOffer() = viewModelScope.launch(Dispatchers.IO) {
        val p = _gpuOffer.value ?: return@launch
        _gpuOffer.value = null
        GpuProfiles.apply(p, settings)
        _settings.value = settings.snapshot()
        say(str(R.string.gpu_applied))
    }

    fun declineGpuOffer() = viewModelScope.launch(Dispatchers.IO) {
        val p = _gpuOffer.value ?: return@launch
        _gpuOffer.value = null
        if (settings.get(EngineSettings.GPU_TIER, -1) == -1) settings.set(EngineSettings.GPU_TIER, -2 - p.tier) // (asked: not again)
        _settings.value = settings.snapshot()
    }

    // ---- the last run's numbers (Debug page)

    private val _perf = MutableStateFlow<PerfReport?>(null)
    val perf: StateFlow<PerfReport?> = _perf.asStateFlow()

    private val _online = MutableStateFlow<OnlineState>(OnlineState.Checking)
    /** How online play stands for this build (the matchmaking service's answer), for the banner on Home. */
    val online: StateFlow<OnlineState> = _online.asStateFlow()

    private val _matchServer = MutableStateFlow(OnlineStatus.current(paths))
    /** The matchmaking service the game uses (official unless the player chose another, Settings). */
    val matchServer: StateFlow<String> = _matchServer.asStateFlow()

    init {
        // (the Community server of the 0.7.3 test builds is Dragon Net's own now: against PC, the PC port's service)
        runCatching {
            val f = File(paths.root, "match_url.txt")
            if (f.exists() && f.readText().contains("mitigo-rooms")) {
                f.delete()
                ActivityLog.info("online", "match_url.txt (mitigo-rooms) removed: that server is Dragon Net's now")
            }
        }
    }

    fun setMatchServer(url: String) {
        ActivityLog.info("online", "PC server: $url")
        OnlineStatus.choose(paths, url)
        _matchServer.value = OnlineStatus.current(paths)
        checkOnline()
    }

    fun checkOnline() {
        _online.value = OnlineState.Checking
        val mode = _settings.value[OnlineStatus.MODE] ?: 0
        viewModelScope.launch {
            val r = runCatching { OnlineStatus.check(paths, BuildConfig.PORT_RELEASE, mode) }
            _online.value = r.getOrDefault(OnlineState.Unreachable)
            ActivityLog.info("online", "${if (mode == 0) "Dragon Net" else "PC"}: ${_online.value}" + (r.exceptionOrNull()?.let { " (${it.javaClass.simpleName}: ${it.message})" }
                ?: OnlineStatus.lastFailure?.takeIf { _online.value == OnlineState.Unreachable }?.let { " ($it)" } ?: ""))
        }
    }

    /** Whom online plays against: 0 Dragon Net (Android + Switch), 1 the PC (also chosen in the game's online screen). */
    fun setNetMode(mode: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            ActivityLog.info("online", "play against: ${if (mode == 0) "Android + Switch (Dragon Net)" else "PC"}")
            settings.set(OnlineStatus.MODE, mode)
            _settings.value = settings.snapshot()
            withContext(Dispatchers.Main) { checkOnline() }
        }
    }

    /** A report the app saved in Downloads by itself (a problem it saw), to name and to share. */
    data class SavedLog(val uri: Uri, val name: String)

    private fun autoLog(): SavedLog? = runCatching { LogExport(getApplication(), paths).saveToDownloads() }
        .getOrNull()?.let { (uri, name) -> SavedLog(uri, name) }

    private val _lastRun = MutableStateFlow<LastRun.Report?>(null)
    /** Why the game's last run stopped, when its log says it did not end well (shown once, as a dialog). */
    val lastRun: StateFlow<LastRun.Report?> = _lastRun.asStateFlow()
    private val _lastRunLog = MutableStateFlow<SavedLog?>(null)
    /** The report saved for it in Downloads (made at once: players rarely export one themselves). */
    val lastRunLog: StateFlow<SavedLog?> = _lastRunLog.asStateFlow()

    fun checkLastRun() = viewModelScope.launch(Dispatchers.IO) {
        runCatching { LastRun.check(paths) }.getOrNull()?.let {
            ActivityLog.fail("game", "the last run ended badly: ${it.problem}: ${it.detail}")
            _lastRunLog.value = autoLog()
            _lastRun.value = it
        }
    }

    fun dismissLastRun() {
        _lastRun.value = null
    }

    /** A texture pack that could not be installed: why, and the report saved for it in Downloads. */
    data class TexFail(val reason: String, val log: SavedLog?, val title: Int = R.string.texfail_title)

    private val _texFail = MutableStateFlow<TexFail?>(null)
    val texFail: StateFlow<TexFail?> = _texFail.asStateFlow()

    fun dismissTexFail() {
        _texFail.value = null
    }

    private fun texFailed(e: Exception) {
        ActivityLog.fail("textures", "install failed", e)
        _texFail.value = TexFail(e.message ?: e.javaClass.simpleName, autoLog())
    }

    /** Anything else that failed (the ISO, a driver, a mod, an update): logged, the report saved in Downloads at once,
     *  and the dialog with "Send log". */
    private fun failed(title: Int, reason: String) {
        _texFail.value = TexFail(reason, autoLog(), title)
    }

    fun refreshPerf() = viewModelScope.launch(Dispatchers.IO) { _perf.value = runCatching { PerfReport.read(paths) }.getOrNull() }

    // ---- drivers from their authors' GitHub releases (Drivers page)

    sealed interface DriverList {
        data object Loading : DriverList
        data object Failed : DriverList
        data class Loaded(val releases: List<DriverRelease>) : DriverList
    }

    private val _driverLists = MutableStateFlow<Map<DriverSource, DriverList>>(emptyMap())
    val driverLists: StateFlow<Map<DriverSource, DriverList>> = _driverLists.asStateFlow()

    fun loadDrivers(source: DriverSource, again: Boolean = false) {
        val now = _driverLists.value[source]
        if (!again && (now is DriverList.Loaded || now is DriverList.Loading)) return
        _driverLists.value = _driverLists.value + (source to DriverList.Loading)
        viewModelScope.launch {
            val r = runCatching { DriverSources.releases(source) }
            _driverLists.value = _driverLists.value + (source to (r.getOrNull()?.let { DriverList.Loaded(it) } ?: DriverList.Failed))
        }
    }

    fun downloadDriver(asset: DriverAsset) = work(str(R.string.busy_driver_download), R.string.fail_driver_title) {
        ActivityLog.info("driver", "download: ${asset.url}")
        paths.temp.mkdirs()
        val file = java.io.File(paths.temp, "driver-${System.currentTimeMillis()}.zip")
        try {
            Net.download(asset.url, file) { done, total ->
                setDetail(str(R.string.progress_downloading, formatBytes(done)) + if (total > 0) " / ${formatBytes(total)}" else "")
            }
            if (!Net.looksLikeZip(file)) throw IOException(str(R.string.err_download_not_zip))
            val d = drivers.importFile(file) ?: throw IOException(str(R.string.driver_bad_zip))
            drivers.select(d.id)
            _drivers.value = drivers.list()
            _driver.value = d.id
            ActivityLog.info("driver", "downloaded and imported: ${d.name}")
            say(str(R.string.driver_imported, d.name))
        } finally {
            file.delete()
        }
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _gpuName.value = runCatching { Renderer.gpuName(paths) }.getOrDefault("")
            runCatching { Renderer.apply(settings, paths) }
            _settings.value = settings.snapshot()
            // the GPU's recommended settings, offered once (GpuProfiles)
            val p = GpuProfiles.profile(_gpuName.value)
            if (p != null && settings.get(EngineSettings.GPU_TIER, -1) == -1) _gpuOffer.value = p
            _perf.value = runCatching { PerfReport.read(paths) }.getOrNull()
        }
        checkOnline()
    }

    fun setRenderer(choice: Int) = viewModelScope.launch(Dispatchers.IO) {
        ActivityLog.info("settings", "renderer: $choice (0 automatic, 1 Vulkan, 2 OpenGL ES), GPU ${_gpuName.value}")
        settings.set(EngineSettings.RENDERER, choice)
        runCatching { Renderer.apply(settings, paths) }
        _settings.value = settings.snapshot()
    }

    fun refreshAll() {
        viewModelScope.launch(Dispatchers.IO) {
            _packs.value = packs.list()
            _mods.value = mods.listMods()
            _stages.value = mods.listExtras(ExtraKind.STAGE)
            _songs.value = mods.listExtras(ExtraKind.SONG)
            settings.load()
            _settings.value = settings.snapshot()
            _touch.value = touchStore.load() // (the game's own quick menu may have changed it)
        }
    }

    // ---- game data

    /**
     * The Tag Team import: the recipe (downloaded from the v0.4.1 release, or [recipeUri], a copy the player has),
     * then the image, then first-install settings and save. Cancelling or failing leaves the installed data as it was.
     */
    fun importTagTeam(uri: Uri, maps: TagTeamImport.Maps, recommended: Boolean, completedSave: Boolean, recipeUri: Uri? = null) {
        if (installJob?.isActive == true) return
        installJob = viewModelScope.launch {
            val started = System.currentTimeMillis()
            val before = installer.currentState()
            var step = ""
            val report: (InstallState.Working) -> Unit = {
                _install.value = it
                if (it.step != step) { step = it.step; ActivityLog.info("iso", "step: ${it.step} (${it.detail})") }
            }
            try {
                withContext(Dispatchers.IO) {
                    ActivityLog.info("iso", "Tag Team import from ${ActivityLog.describe(resolver, uri)}, maps ${maps.id}, recommended $recommended, completed save $completedSave")
                    ActivityLog.info("iso", "free space: ${paths.root.usableSpace / (1024 * 1024)} MB in ${paths.root}")
                }
                if (!tagTeam.recipeReady()) {
                    val tmp = java.io.File(paths.root, TagTeamImport.RECIPE_NAME + ".part")
                    if (recipeUri != null) {
                        report(InstallState.Working("Copying the import recipe", 0f, ""))
                        withContext(Dispatchers.IO) { resolver.openInputStream(recipeUri)?.use { i -> tmp.outputStream().use { i.copyTo(it, 1 shl 20) } } ?: throw TagTeamImport.Stop("The recipe file cannot be opened.") }
                    } else {
                        report(InstallState.Working("Downloading the import recipe", 0f, "429 MB from the v0.4.1 release"))
                        Net.download(TagTeamImport.RECIPE_URL, tmp) { got, total ->
                            report(InstallState.Working("Downloading the import recipe", if (total > 0) got.toFloat() / total else 0f, "${got shr 20} / ${maxOf(total, 0L) shr 20} MB"))
                        }
                    }
                    report(InstallState.Working("Checking the import recipe", 0f, ""))
                    tagTeam.adoptRecipe(tmp) { f -> report(InstallState.Working("Checking the import recipe", f, "")) }
                }
                val done = tagTeam.install(uri, maps, report)
                v05Step(report)
                withContext(Dispatchers.IO) {
                    if (recommended) TagTeamImport.applyRecommended(getApplication(), paths)
                    if (completedSave && TagTeamImport.applyCompletedSave(getApplication(), paths)) ActivityLog.info("iso", "completed save installed")
                }
                _install.value = done
                ActivityLog.info("iso", "installed: ${done.files} files, ${done.bytes} bytes, ${(System.currentTimeMillis() - started) / 1000} s")
                say(str(R.string.msg_data_ready))
            } catch (e: CancellationException) {
                ActivityLog.warn("iso", "cancelled at: $step")
                _install.value = before
                throw e
            } catch (e: TagTeamImport.Stop) {
                val why = e.message ?: str(R.string.msg_error)
                ActivityLog.fail("iso", "refused at \"$step\": $why")
                _install.value = InstallState.Failed(why)
                withContext(Dispatchers.IO) { failed(R.string.fail_iso_title, why) }
            } catch (e: Exception) {
                val why = str(R.string.msg_iso_read_error, e.message ?: e.javaClass.simpleName)
                ActivityLog.fail("iso", "failed at \"$step\"", e)
                _install.value = InstallState.Failed(why)
                withContext(Dispatchers.IO) { failed(R.string.fail_iso_title, why) }
            }
        }
    }

    /** The v0.5 game data: the PC's update package (downloaded from its release once, kept beside the game
     *  data), applied over the v0.4.1 import. */
    private suspend fun v05Step(report: (InstallState.Working) -> Unit) {
        if (!tagTeamV05.needed()) return
        if (!tagTeamV05.zipReady()) {
            val tmp = java.io.File(paths.root, com.dfdx047.dragonrage.data.TagTeamV05Update.ZIP_NAME + ".part")
            report(InstallState.Working("Downloading the v${com.dfdx047.dragonrage.data.TagTeamV05Update.VERSION} game data", 0f,
                "${com.dfdx047.dragonrage.data.TagTeamV05Update.ZIP_MB} MB from the PC v${com.dfdx047.dragonrage.data.TagTeamV05Update.VERSION} release"))
            Net.download(com.dfdx047.dragonrage.data.TagTeamV05Update.ZIP_URL, tmp) { got, total ->
                report(InstallState.Working("Downloading the v${com.dfdx047.dragonrage.data.TagTeamV05Update.VERSION} game data", if (total > 0) got.toFloat() / total else 0f, "${got shr 20} / ${maxOf(total, 0L) shr 20} MB"))
            }
            report(InstallState.Working("Checking the v${com.dfdx047.dragonrage.data.TagTeamV05Update.VERSION} game data", 0f, ""))
            tagTeamV05.adoptZip(tmp) { f -> report(InstallState.Working("Checking the v${com.dfdx047.dragonrage.data.TagTeamV05Update.VERSION} game data", f, "")) }
        }
        val n = tagTeamV05.apply { f, d -> report(InstallState.Working("Updating the game data to v${com.dfdx047.dragonrage.data.TagTeamV05Update.VERSION}", f, d)) }
        ActivityLog.info("iso", "v${com.dfdx047.dragonrage.data.TagTeamV05Update.VERSION} game data: $n files updated")
    }

    /** The Home page's button: an existing import brought to the current v0.5 game data. */
    fun updateTagTeamData() = runDataUpdate(null)

    /** The data update is running (not an import): a Play pressed meanwhile starts the game when it is done. */
    @Volatile private var dataUpdating = false
    @Volatile private var playAfterUpdate = false
    /** The automatic update was tried in this run of the app (once: a failed download is not retried in a loop; Play
     *  and Home's button still can). */
    private var autoTried = false

    /** The app opened on game data older than the app's (an app update over older data): the data update starts by
     *  itself, with its progress on Home, so nobody plays new code on old data for not seeing the button. */
    fun autoUpdateData() {
        if (autoTried || game != Game.BT3 || installJob?.isActive == true || _install.value !is InstallState.Installed ||
            !engineAvailable || !tagTeamV05.needed()) return
        autoTried = true
        ActivityLog.info("iso", "the game data is v${tagTeamV05.dataVersion()}: updating it to v${com.dfdx047.dragonrage.data.TagTeamV05Update.VERSION} by itself")
        runDataUpdate(null, auto = true)
    }

    /** "The game data could not be updated" before a Play: why, with "Play anyway" (null: no such question). */
    private val _playAnyway = MutableStateFlow<String?>(null)
    val playAnyway: StateFlow<String?> = _playAnyway.asStateFlow()

    fun dismissPlayAnyway() { _playAnyway.value = null }

    fun playAnywayNow() {
        _playAnyway.value = null
        ActivityLog.warn("game", "Play anyway on v${tagTeamV05.dataVersion()} data (the v${com.dfdx047.dragonrage.data.TagTeamV05Update.VERSION} update failed)")
        launchGame()
    }

    /** The data update (Home's button, or Play when the data is older than the app: `then` starts the game after it).
     *  From Play, a failure asks "Play anyway" instead of the error dialog, so nobody is locked out by a download. */
    private fun runDataUpdate(then: (() -> Unit)?, auto: Boolean = false) {
        if (installJob?.isActive == true) return
        dataUpdating = true
        playAfterUpdate = false
        installJob = viewModelScope.launch {
            val before = installer.currentState()
            var step = ""
            val report: (InstallState.Working) -> Unit = {
                _install.value = it
                if (it.step != step) { step = it.step; ActivityLog.info("iso", "step: ${it.step} (${it.detail})") }
            }
            try {
                v05Step(report)
                _install.value = installer.currentState()
                dataUpdating = false
                when {
                    then != null -> then()
                    playAfterUpdate -> { playAfterUpdate = false; launchGame() }
                    else -> say(str(R.string.msg_data_ready))
                }
            } catch (e: CancellationException) {
                dataUpdating = false
                ActivityLog.warn("iso", "v${com.dfdx047.dragonrage.data.TagTeamV05Update.VERSION} update cancelled at: $step")
                _install.value = before
                throw e
            } catch (e: TagTeamImport.Stop) {
                val why = e.message ?: str(R.string.msg_error)
                ActivityLog.fail("iso", "v${com.dfdx047.dragonrage.data.TagTeamV05Update.VERSION} update refused at \"$step\": $why")
                dataUpdating = false
                if (then != null || playAfterUpdate) {
                    // from Play: why, with "Play anyway" (nobody locked out by a download)
                    playAfterUpdate = false
                    _install.value = before
                    _playAnyway.value = why
                } else if (auto) {
                    // by itself: no error dialog over Home; Play (which tries again, or plays anyway) and the button stay
                    _install.value = before
                    say("The game data could not be updated to v${com.dfdx047.dragonrage.data.TagTeamV05Update.VERSION}: $why")
                } else {
                    _install.value = InstallState.Failed(why)
                    withContext(Dispatchers.IO) { failed(R.string.fail_iso_title, why) }
                }
            } catch (e: Exception) {
                val why = str(R.string.msg_iso_read_error, e.message ?: e.javaClass.simpleName)
                ActivityLog.fail("iso", "v${com.dfdx047.dragonrage.data.TagTeamV05Update.VERSION} update failed at \"$step\"", e)
                dataUpdating = false
                if (then != null || playAfterUpdate) {
                    // from Play: why, with "Play anyway" (nobody locked out by a download)
                    playAfterUpdate = false
                    _install.value = before
                    _playAnyway.value = why
                } else if (auto) {
                    // by itself: no error dialog over Home; Play (which tries again, or plays anyway) and the button stay
                    _install.value = before
                    say("The game data could not be updated to v${com.dfdx047.dragonrage.data.TagTeamV05Update.VERSION}: $why")
                } else {
                    _install.value = InstallState.Failed(why)
                    withContext(Dispatchers.IO) { failed(R.string.fail_iso_title, why) }
                }
            }
        }
    }

    /** Whether there is game data an earlier import replaced (gamedata.previous). (Not its size: walking tens of
     *  thousands of files on every state change ran the app out of memory during an import.) */
    fun hasPreviousData(): Boolean = tagTeam.previous.isDirectory

    /** "2x" / "normal" and the image ("original", "r4-2x", "r4-normal") of a Tag Team import; null for other data. */
    fun importedAs(): Pair<String, String>? {
        val lines = runCatching { paths.installedMarker.readLines() }.getOrNull() ?: return null
        val maps = lines.firstOrNull { it.startsWith("maps=") }?.substringAfter('=') ?: return null
        return maps to (lines.firstOrNull { it.startsWith("source=") }?.substringAfter('=') ?: "")
    }

    /** The Settings page's reset: the mod's settings to the PC's tested values (controls, screen and volume kept). */
    fun applyRecommendedSettings() = viewModelScope.launch(Dispatchers.IO) {
        val n = TagTeamImport.applyRecommended(getApplication(), paths, overwrite = true)
        ActivityLog.info("settings", "recommended (PC) settings applied: $n")
        say("Recommended settings applied ($n). They are used the next time the game starts.")
    }

    fun removePreviousData() = viewModelScope.launch(Dispatchers.IO) {
        ActivityLog.info("iso", "previous game data removed by the player")
        tagTeam.previous.deleteRecursively()
    }

    fun installFromIso(uri: Uri) {
        if (installJob?.isActive == true) return
        installJob = viewModelScope.launch {
            val started = System.currentTimeMillis()
            withContext(Dispatchers.IO) {
                ActivityLog.info("iso", "install from ${ActivityLog.describe(resolver, uri)}")
                ActivityLog.info("iso", "free space: ${paths.root.usableSpace / (1024 * 1024)} MB in ${paths.root}")
            }
            var step = ""
            try {
                val report: (InstallState.Working) -> Unit = {
                    _install.value = it
                    if (it.step != step) {
                        step = it.step
                        ActivityLog.info("iso", "step: ${it.step} (${it.detail})")
                    }
                }
                val done = if (bt4 != null) bt4.install(uri, report) else installer.install(uri, report)
                _install.value = done
                ActivityLog.info("iso", "installed: ${done.files} files, ${done.bytes} bytes, modified image: ${done.modified}, " +
                    "${(System.currentTimeMillis() - started) / 1000} s")
                say(str(R.string.msg_data_ready))
            } catch (e: CancellationException) {
                ActivityLog.warn("iso", "cancelled at: $step")
                withContext(Dispatchers.IO) { if (bt4 != null) bt4.uninstall() else installer.uninstall() }
                _install.value = InstallState.NotInstalled
                throw e
            } catch (e: GameDataInstaller.Stop) {
                val why = e.message ?: str(R.string.msg_error)
                ActivityLog.fail("iso", "refused at \"$step\": $why")
                _install.value = InstallState.Failed(why)
                withContext(Dispatchers.IO) { failed(R.string.fail_iso_title, why) }
            } catch (e: Exception) {
                val why = str(R.string.msg_iso_read_error, e.message ?: e.javaClass.simpleName)
                ActivityLog.fail("iso", "failed at \"$step\"", e)
                _install.value = InstallState.Failed(why)
                withContext(Dispatchers.IO) { failed(R.string.fail_iso_title, why) }
            }
        }
    }

    fun cancelInstall() {
        installJob?.cancel()
    }

    fun removeGameData() = viewModelScope.launch(Dispatchers.IO) {
        ActivityLog.info("iso", "game data removed by the player")
        if (bt4 != null) bt4.uninstall() else installer.uninstall()
        _install.value = InstallState.NotInstalled
    }

    fun dismissInstallError() {
        if (_install.value is InstallState.Failed) _install.value = bt4?.currentState() ?: installer.currentState()
    }

    // ---- texture packs

    fun importTexturePack(uri: Uri) = work(str(R.string.busy_import_pack)) {
        try {
            ActivityLog.info("textures", "import: ${ActivityLog.describe(resolver, uri)}")
            val p = packs.import(uri) { setDetail(it) }
            _packs.value = packs.list()
            ActivityLog.info("textures", "installed: ${p.name}, ${p.textures} textures")
            say(str(R.string.msg_pack_installed, p.name, p.textures))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            texFailed(e)
        }
    }

    fun setPackEnabled(pack: TexturePack, on: Boolean) = work(str(if (on) R.string.busy_pack_on else R.string.busy_pack_off)) {
        ActivityLog.info("textures", "${pack.name}: ${if (on) "on" else "off"}")
        packs.setEnabled(pack, on)
        _packs.value = packs.list()
    }

    fun deletePack(pack: TexturePack) = work(str(R.string.busy_pack_remove)) {
        ActivityLog.info("textures", "removed: ${pack.name}")
        packs.delete(pack)
        _packs.value = packs.list()
        say(str(R.string.msg_pack_removed, pack.name))
    }

    private val _catalog = MutableStateFlow<CatalogState>(CatalogState.Loading)
    val catalog: StateFlow<CatalogState> = _catalog.asStateFlow()

    fun loadCatalog() {
        _catalog.value = CatalogState.Loading
        viewModelScope.launch {
            _catalog.value = runCatching { CatalogState.Loaded(TextureCatalog.load()) }.getOrDefault(CatalogState.Failed)
        }
    }

    /** Downloads a texture pack (.zip, https) and installs it like one picked from the files. */
    fun downloadTexturePack(url: String, name: String?) {
        val u = url.trim()
        if (!u.startsWith("https://")) {
            say(str(R.string.err_https_only))
            return
        }
        work(str(R.string.busy_download_pack)) {
            paths.temp.mkdirs()
            val file = File(paths.temp, "download-${System.currentTimeMillis()}.zip")
            try {
              try {
                Net.download(u, file) { done, total ->
                    setDetail(str(R.string.progress_downloading, formatBytes(done)) + if (total > 0) " / ${formatBytes(total)}" else "")
                }
                ActivityLog.info("textures", "downloaded ${file.length()} bytes from $u")
                if (!Net.looksLikeZip(file)) throw IOException(str(R.string.err_download_not_zip))
                val label = name ?: u.substringBefore('?').substringAfterLast('/').removeSuffix(".zip").ifBlank { "Texture pack" }
                packs.checkRoom(zipUnpackedSize { java.io.RandomAccessFile(file, "r").channel })
                val p = packs.importFrom(label, { file.inputStream() }) { d -> setDetail(d) }
                _packs.value = packs.list()
                ActivityLog.info("textures", "installed: ${p.name}, ${p.textures} textures")
                say(str(R.string.msg_pack_installed, p.name, p.textures))
              } catch (e: CancellationException) {
                throw e
              } catch (e: Exception) {
                texFailed(e)
              }
            } finally {
                file.delete()
            }
        }
    }

    // ---- app updates (GitHub releases)

    private val _update = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val update: StateFlow<UpdateState> = _update.asStateFlow()
    private var updateFile: File? = null
    private var updateJob: Job? = null

    val updatePrefs = com.dfdx047.dragonrage.data.UpdatePrefs(getApplication())

    // (after the state above: properties are set up in order, and this reads _update)
    init {
        if (com.dfdx047.dragonrage.data.MOD_BUILD && BuildConfig.VERSION_NAME.startsWith("0.5-alpha-nightly.")) {
            if (updatePrefs.enrollNightlyOnce()) {
                ActivityLog.info("update", "channel=${updatePrefs.channel} onLaunch=${updatePrefs.checkOnLaunch}")
            } else {
                ActivityLog.warn("update", "Nightly enrollment could not be persisted")
            }
        }
        // The mod asks first (as its PC installer does): nothing is looked up until the player chose.
        if (com.dfdx047.dragonrage.data.MOD_BUILD && !updatePrefs.asked) _update.value = UpdateState.Ask
        else if (!com.dfdx047.dragonrage.data.MOD_BUILD || updatePrefs.checkOnLaunch) checkForUpdate(manual = false)
    }

    /** The first-start answer: [channel] null = do not check when the app starts (Stable stays for manual checks). */
    fun answerUpdateQuestion(channel: com.dfdx047.dragonrage.data.UpdateChannel?) {
        updatePrefs.set(channel ?: com.dfdx047.dragonrage.data.UpdateChannel.STABLE, checkOnLaunch = channel != null)
        _update.value = UpdateState.Idle
        if (channel != null) checkForUpdate(manual = false)
    }

    fun setUpdateChannel(channel: com.dfdx047.dragonrage.data.UpdateChannel) = updatePrefs.set(channel = channel)
    fun setUpdateOnLaunch(on: Boolean) = updatePrefs.set(checkOnLaunch = on)

    /** Looks for a newer version. At start it only speaks up when there is one; from About it also says "up to date". */
    fun checkForUpdate(manual: Boolean) {
        if (_update.value !is UpdateState.Idle) return
        _update.value = UpdateState.Checking
        viewModelScope.launch {
            val r = runCatching { AppUpdates.check(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, updatePrefs.channel) }
            val info = r.getOrNull()
            r.exceptionOrNull()?.let { ActivityLog.warn("update", "check failed: ${it.javaClass.simpleName}: ${it.message}") }
            if (info != null) ActivityLog.info("update", "available: ${info}")
            _update.value = if (info != null) UpdateState.Available(info) else UpdateState.Idle
            if (manual && info == null) say(str(if (r.isSuccess) R.string.update_none else R.string.update_check_failed))
        }
    }

    fun dismissUpdate() {
        if (_update.value is UpdateState.Available || _update.value is UpdateState.NeedPermission) _update.value = UpdateState.Idle
    }

    fun cancelUpdate() {
        updateJob?.cancel()
        _update.value = UpdateState.Idle
    }

    fun startUpdate() {
        val info = (_update.value as? UpdateState.Available)?.info ?: return
        val app = getApplication<Application>()
        updateJob = viewModelScope.launch {
            _update.value = UpdateState.Downloading(info, 0, info.size)
            ActivityLog.info("update", "download: ${info.apkUrl}")
            try {
                val dir = File(app.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
                val f = File(dir, "DragonRage-update.apk")
                Net.download(info.apkUrl, f) { d, t -> _update.value = UpdateState.Downloading(info, d, if (t > 0) t else info.size) }
                val pkg = app.packageManager.getPackageArchiveInfo(f.path, 0)?.packageName
                if (pkg != app.packageName) throw IOException(str(R.string.update_bad_apk))
                // The mod's releases: exactly the file GitHub lists (size and SHA-256), signed with this app's key.
                if (info.sha256.isNotEmpty()) withContext(Dispatchers.IO) {
                    if (info.size > 0 && f.length() != info.size) throw IOException(str(R.string.update_bad_apk))
                    val md = java.security.MessageDigest.getInstance("SHA-256")
                    f.inputStream().use { input -> val buf = ByteArray(1 shl 16); while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
                    if (md.digest().joinToString("") { "%02x".format(it) } != info.sha256) throw IOException(str(R.string.update_bad_apk))
                    if (!sameSigner(f)) throw IOException(str(R.string.update_bad_apk))
                }
                updateFile = f
                ActivityLog.info("update", "downloaded ${f.length()} bytes")
                installUpdate(info)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _update.value = UpdateState.Idle
                ActivityLog.fail("update", "failed", e)
                withContext(Dispatchers.IO) { failed(R.string.fail_update_title, str(R.string.update_failed, e.message ?: e.javaClass.simpleName)) }
            }
        }
    }

    /** Whether the APK at [f] is signed with exactly this app's certificates (Android would refuse it anyway). */
    private fun sameSigner(f: File): Boolean {
        val pm = getApplication<Application>().packageManager
        val flag = android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
        fun certs(info: android.content.pm.PackageInfo?) =
            info?.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
                ?.map { java.security.MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }?.toSet()
        val mine = certs(pm.getPackageInfo(getApplication<Application>().packageName, flag)) ?: return false
        val theirs = certs(pm.getPackageArchiveInfo(f.path, flag)) ?: return false
        return mine.isNotEmpty() && theirs.any { it in mine }
    }

    /** Hands the APK to the system installer, or asks first for the "install unknown apps" permission. */
    private fun installUpdate(info: com.dfdx047.dragonrage.data.UpdateInfo) {
        val app = getApplication<Application>()
        val f = updateFile ?: return
        if (!app.packageManager.canRequestPackageInstalls()) {
            _update.value = UpdateState.NeedPermission(info)
            return
        }
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", f)
        app.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        _update.value = UpdateState.Idle
    }

    fun openInstallPermission() {
        val app = getApplication<Application>()
        app.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Back from the settings screen: if the permission is on now, the install goes ahead. */
    fun resumeUpdate() {
        val s = _update.value
        if (s is UpdateState.NeedPermission && getApplication<Application>().packageManager.canRequestPackageInstalls()) installUpdate(s.info)
    }

    // ---- mods, stages, songs

    fun importMod(uris: List<Uri>) = work(str(R.string.busy_import_mods), R.string.fail_mod_title) {
        var mods0 = 0
        var stages0 = 0
        var songs0 = 0
        for (uri in uris) {
            ActivityLog.info("mods", "import: ${ActivityLog.describe(resolver, uri)}")
            when (val r = mods.import(uri) { setDetail(it) }) {
                is ImportResult.Mod -> mods0++
                is ImportResult.Extras -> if (r.kind == ExtraKind.STAGE) stages0 += r.count else songs0 += r.count
            }
        }
        refreshMods()
        ActivityLog.info("mods", "added: $mods0 mods, $stages0 stages, $songs0 songs")
        say(str(R.string.msg_added, listOfNotNull(
            mods0.takeIf { it > 0 }?.let { str(R.string.count_mods, it) },
            stages0.takeIf { it > 0 }?.let { str(R.string.count_stages, it) },
            songs0.takeIf { it > 0 }?.let { str(R.string.count_songs, it) },
        ).joinToString(", ")))
    }

    fun setModEnabled(mod: FileMod, on: Boolean) = work(str(R.string.busy_apply_mods), R.string.fail_mod_title) {
        ActivityLog.info("mods", "${mod.name}: ${if (on) "on" else "off"}")
        mods.setEnabled(mod, on) { setDetail(it) }
        refreshMods()
    }

    fun moveMod(mod: FileMod, delta: Int) = work(str(R.string.busy_reorder_mods)) {
        mods.move(mod, delta) { setDetail(it) }
        refreshMods()
    }

    fun deleteMod(mod: FileMod) = work(str(R.string.busy_remove_mod)) {
        ActivityLog.info("mods", "removed: ${mod.name}")
        mods.delete(mod) { setDetail(it) }
        refreshMods()
        say(str(R.string.msg_mod_removed, mod.name))
    }

    fun renameExtra(kind: ExtraKind, item: ExtraItem, name: String) = work(str(R.string.busy_rename)) {
        mods.rename(kind, item, name)
        refreshMods()
    }

    fun deleteExtra(kind: ExtraKind, item: ExtraItem) = work(str(R.string.busy_remove)) {
        mods.deleteExtra(kind, item)
        refreshMods()
    }

    private fun refreshMods() {
        _mods.value = mods.listMods()
        _stages.value = mods.listExtras(ExtraKind.STAGE)
        _songs.value = mods.listExtras(ExtraKind.SONG)
    }

    // ---- settings

    /** Lite mode: on, it also sets the glow and the glare to 0 (the chains at 0 are left out); off, it leaves them. */
    fun setLite(on: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        settings.set(EngineSettings.LITE, if (on) 1 else 0)
        if (on) {
            settings.set(EngineSettings.GLOW, 0)
            settings.set(EngineSettings.GLARE, 0)
        }
        _settings.value = settings.snapshot()
    }

    fun setting(name: String, value: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            settings.set(name, value)
            _settings.value = settings.snapshot()
        }
    }

    fun setTheme(mode: ThemeMode) = ui.setTheme(mode)

    /** The app's language ("" = the system's), through Android's per-app language (13 and newer). */
    val canPickLanguage = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun language(): String =
        if (canPickLanguage) getApplication<Application>().getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags()
        else ""

    fun setLanguage(tag: String) {
        if (canPickLanguage) {
            getApplication<Application>().getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
        }
    }
    fun setDynamicColor(on: Boolean) = ui.setDynamic(on)

    /** The game's language, English or Spanish as on PC (-1: the system's): the mod's menus and features, the in-game
     *  menu and, where Android allows it (13 and newer), the app. Applied when the game starts (GameActivity). */
    fun langChoice(): Int = settings.get(EngineSettings.LANG_CHOICE, -1)

    fun setLangChoice(choice: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            settings.set(EngineSettings.LANG_CHOICE, choice)
            _settings.value = settings.snapshot()
        }
        setLanguage(when (choice) { 0 -> "en"; 1 -> "es"; else -> "" })
    }

    // ---- launch

    fun play() {
        if (installJob?.isActive == true) { // an import or the data update is running: its progress is on screen
            if (dataUpdating) playAfterUpdate = true // (the game starts when the data is ready)
            return
        }
        // The app is newer than the game data (an app update over older data): bring the data up first, then play, so
        // nobody plays new code on old data (fighters without chips, missing stages) for not seeing Home's button.
        if (game == Game.BT3 && _install.value is InstallState.Installed && engineAvailable && tagTeamV05.needed()) {
            ActivityLog.info("game", "Play: the game data is v${tagTeamV05.dataVersion()}, updating it to v${com.dfdx047.dragonrage.data.TagTeamV05Update.VERSION} first")
            runDataUpdate(then = { launchGame() })
            return
        }
        launchGame()
    }

    private fun launchGame() {
        if (game == Game.BT4 && _install.value is InstallState.Installed && GpuProfiles.weakChip(_gpuName.value)) {
            android.widget.Toast.makeText(getApplication(), str(R.string.bt4_weak_cpu), android.widget.Toast.LENGTH_LONG).show()
        }
        when {
            _install.value !is InstallState.Installed -> say(str(R.string.msg_install_first))
            !engineAvailable -> say(str(R.string.msg_no_engine))
            else -> ActivityLog.info("game", "started (renderer ${_settings.value[EngineSettings.RENDERER] ?: 0}" + (if (game == Game.BT4) ", BT4 renderer ${if ((_settings.value[EngineSettings.BT4_RENDERER] ?: 1) == 1) "ARMSX2" else "Dragon Rage"}" else "") + ", online ${if ((_settings.value[OnlineStatus.MODE] ?: 0) == 0) "Dragon Net" else "PC"})").let { getApplication<android.app.Application>().startActivity(
                android.content.Intent(getApplication(), if (game == Game.BT4) com.dfdx047.dragonrage.engine.Bt4Activity::class.java else com.dfdx047.dragonrage.engine.GameActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            ) }
        }
    }

    /** A "Play" icon for the home screen: it starts the game without opening the launcher (PlayShortcutActivity). */
    fun createPlayShortcut() {
        val app = getApplication<Application>()
        if (!androidx.core.content.pm.ShortcutManagerCompat.isRequestPinShortcutSupported(app)) {
            say(str(R.string.shortcut_unsupported))
            return
        }
        val info = androidx.core.content.pm.ShortcutInfoCompat.Builder(app, "play-pinned")
            .setShortLabel(str(R.string.app_name))
            .setLongLabel(str(R.string.shortcut_play_long))
            .setIcon(androidx.core.graphics.drawable.IconCompat.createWithResource(app, R.mipmap.ic_launcher))
            .setIntent(
                android.content.Intent(app, com.dfdx047.dragonrage.PlayShortcutActivity::class.java)
                    .setAction(android.content.Intent.ACTION_VIEW),
            )
            .build()
        if (androidx.core.content.pm.ShortcutManagerCompat.requestPinShortcut(app, info, null)) say(str(R.string.shortcut_asked))
    }

    // ---- helpers

    private fun str(id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    private fun say(text: String) {
        _messages.tryEmit(text)
    }

    private fun setDetail(text: String) {
        _busy.value = _busy.value?.copy(detail = text)
    }

    private fun work(title: String, failTitle: Int = 0, block: suspend () -> Unit) {
        if (_busy.value != null) {
            say(str(R.string.msg_wait))
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            _busy.value = Busy(title)
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ActivityLog.fail("work", "\"$title\" failed", e)
                val why = e.message ?: "${str(R.string.msg_error)}: ${e.javaClass.simpleName}"
                if (failTitle != 0) failed(failTitle, why) else say(why)
            } finally {
                _busy.value = null
            }
        }
    }

    companion object {
        /** The view model of one game (MainActivity keeps one per game: switching does not mix their folders). */
        fun factory(app: Application, game: Game) = object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = AppViewModel(app, game) as T
        }
    }
}
