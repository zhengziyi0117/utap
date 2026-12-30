package dev.utap

import android.app.Activity
import android.app.Application
import android.content.Intent
import androidx.annotation.StringRes
import androidx.annotation.WorkerThread
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import dev.utap.data.*
import dev.utap.ui.ThemeMode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class UiState(
    val mode: CaptureMode = CaptureMode.ECAPTURE,
    val status: CaptureState = CaptureState.IDLE,
    val packets: List<Packet> = emptyList(),
    val elapsed: Int = 0,
    val rates: List<Long> = List(40) { 0L },
    val message: String = "",
    val diagnostic: String = "",
    val config: CaptureConfig = CaptureConfig(),
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val appLanguage: AppLanguage = AppLanguage.SYSTEM,
    val dynamicColor: Boolean = true,
    val logTail: String = "",
    val testResult: String = "",
    val attachedLibs: List<String> = emptyList(),
    val autoPipWhileCapturing: Boolean = false,
    val autoLaunchTarget: Boolean = false,
    val webInspectorRunning: Boolean = false,
    val webInspectorPort: Int = 0,
    val webInspectorToken: String = "",
    val webInspectorHosts: List<String> = emptyList(),
    val amoledBlack: Boolean = false,
    val historyRetention: HistoryRetention = HistoryRetention.MANUAL,
    val historySessions: List<CaptureSessionMeta> = emptyList(),
    val activeHistorySession: CaptureSessionMeta? = null,
    val historyPackets: List<Packet> = emptyList(),
    val favorites: List<FavoriteItem> = emptyList(),
    val highlightRules: List<HighlightRule> = emptyList(),
    val manualHighlights: Map<Long, HighlightColor> = emptyMap(),
    val autoMarkRead: Boolean = false,
    val readPacketIds: Set<Long> = emptySet(),
    val cryptoRules: List<CryptoRule> = emptyList(),
    val blockRules: List<BlockRule> = emptyList(),
    val blockEnabled: Boolean = false,
    val blockBusy: Boolean = false,
    val blockStatus: String = "",
    val targetUid: Int? = null,
) {
    fun activePackets(): List<Packet> = if (activeHistorySession != null) historyPackets else packets

    fun packetsForTarget(source: List<Packet> = packets): List<Packet> =
        if (config.targetPackage.isBlank()) source
        else source.filter {
            it.packageName == config.targetPackage || (targetUid != null && it.uid == targetUid)
        }
}

class CaptureController(private val app: Application) {
    private val viewModelScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val nativeBinary = File(app.applicationInfo.nativeLibraryDir, "libecapture.so").absolutePath
    private val prefs = app.getSharedPreferences("utap", 0)
    private val initialTargetPackage = prefs.getString("targetPackage", "") ?: ""
    private val _state = MutableStateFlow(UiState(
        config = CaptureConfig(
            prefs.getString("binary", null)?.takeUnless { it == "/data/local/tmp/ecapture" || it == "bundled" || (it.startsWith("/data/app/") && it.endsWith("/libecapture.so")) } ?: nativeBinary,
            RootCapture.resolveLibraryPath(
                prefs.getString("library", null) ?: RootCapture.defaultTlsLibrary(android.os.Build.VERSION.SDK_INT),
                android.os.Build.VERSION.SDK_INT,
            ),
            prefs.getString("sslVersion", null)?.takeUnless { it == "boringssl 1.1.1" } ?: "",
            prefs.getString("pid", "") ?: "",
            initialTargetPackage,
            prefs.getString("targetLabel", "") ?: "",
        ),
        targetUid = lookupTargetUid(initialTargetPackage),
        amoledBlack = prefs.getBoolean("amoledBlack", false),
        autoMarkRead = prefs.getBoolean("autoMarkRead", false),
        historyRetention = HistoryRetention.entries.find { it.name == prefs.getString("historyRetention", null) } ?: HistoryRetention.MANUAL,
        blockRules = runCatching {
            BlockRuleCodec.deserialize(prefs.getString("blockRules", null) ?: "[]")
        }.getOrDefault(emptyList()),
        cryptoRules = runCatching {
            RequestCryptoEngine.deserializeRules(prefs.getString("cryptoRules", null) ?: "[]")
        }.getOrDefault(emptyList()),
        highlightRules = HighlightEngine.deserializeRules(prefs.getString("highlightRules", null) ?: "[]"),
        themeMode = loadThemeMode(),
        appLanguage = AppLocaleManager.currentLanguage(app),
        dynamicColor = prefs.getBoolean("dynamicColor", true),
        autoPipWhileCapturing = prefs.getBoolean("autoPipWhileCapturing", false),
        autoLaunchTarget = prefs.getBoolean("autoLaunchTarget", false),
    ))
    val state = _state.asStateFlow()

    private fun s(@StringRes id: Int, vararg args: Any): String =
        AppLocaleManager.localizedContext(app).getString(id, *args)

    private val domainBlocker = DomainBlockManager()
    private val blockLock = Mutex()
    private var blockRequested = false
    private var blockRevision = 0L

    private val root = RootCapture(app)
    private val identities = AppIdentityResolver(app)
    private val packetStore = linkedMapOf<Long, Packet>()
    private val storeLock = Any()
    // The stream parser can publish later revisions of a packet while capture is running.
    private val deletedThisRun = mutableSetOf<Long>()
    private val packetsDirty = AtomicBoolean(false)
    private val attachedSet = linkedSetOf<String>()
    private var autoLaunchedThisRun = false

    @Volatile private var probeReady = false
    @Volatile private var channelReady = false
    @Volatile private var apkReady = false
    private val logFile = File(app.filesDir, "capture-log.txt")
    private var job: Job? = null
    private var clock: Job? = null
    private var lastNotifiedCount = -1
    private var lastNotifiedBytes = -1L
    private val bytesSinceTick = AtomicLong(0)
    private var stopping = false

    private val historyStore = CaptureHistoryStore(File(app.filesDir, "history"))
    private val favoritesStore = FavoritesStore(File(app.filesDir, "favorites.json"))
    private val historyLock = Any()
    private val favoritesLock = Any()

    private val webInspector = WebInspectorServer(
        statusProvider = {
            val s = _state.value
            JSONObject().apply {
                put("status", s.status.name)
                put("elapsed", s.elapsed)
                put("targetPackage", s.config.targetPackage)
                put("targetLabel", s.config.targetLabel)
                put("packetCount", s.packets.size)
                put("totalBytes", s.packets.sumOf { it.bytes })
                put("attachedLibs", JSONArray(s.attachedLibs))
            }
        },
        packetsProvider = { _state.value.packets },
        onClear = { clear() },
        onExportJson = { encodeSessionJson(it, _state.value, history = null) },
    )

    private var liveMarks = Marks()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            refreshRetention()
            synchronized(favoritesLock) { runCatching { refreshFavorites() }.onFailure(::storageError) }
        }
    }

    private fun log(line: String) {
        _state.update { it.copy(logTail = (it.logTail + "\n" + line).takeLast(16000)) }
        synchronized(logFile) {
            if (logFile.exists() && logFile.length() > 64000) logFile.writeText(logFile.readText().takeLast(32000))
            logFile.appendText(line + "\n")
        }
    }

    private fun packetMemorySize(p: Packet): Int =
        p.request.length + p.response.length + p.payloadBase64.length + p.requestBodyBase64.length + p.responseBodyBase64.length

    private fun add(p: Packet) {
        val snap = _state.value
        val identified = identities.identify(p, snap.config.targetPackage, snap.targetUid, snap.config.targetLabel)
        val shouldFlushNow: Boolean
        synchronized(storeLock) {
            if (identified.id in deletedThisRun) return
            val old = packetStore[identified.id]
            bytesSinceTick.addAndGet((identified.bytes - (old?.bytes ?: 0L)).coerceAtLeast(0L))
            packetStore[identified.id] = identified
            while (packetStore.size > MAX_PACKETS) {
                packetStore.remove(packetStore.keys.first())
            }
            var totalMem = 0
            val iter = packetStore.entries.toList().asReversed()
            val keepIds = HashSet<Long>(iter.size)
            for ((id, pkt) in iter) {
                totalMem += packetMemorySize(pkt)
                if (totalMem > MAX_MEMORY_BYTES && keepIds.isNotEmpty()) break
                keepIds.add(id)
            }
            if (keepIds.size < packetStore.size) {
                packetStore.keys.retainAll(keepIds)
            }
            shouldFlushNow = packetStore.size <= 24
        }
        if (shouldFlushNow) flushPacketsToUi() else packetsDirty.set(true)
    }

    private fun flushPacketsToUi() {
        packetsDirty.set(false)
        synchronized(storeLock) {
            val snapshot = packetStore.values.toList().asReversed()
            _state.update { it.copy(packets = snapshot) }
        }
    }

    private fun recordAttachedLib(line: String) {
        // Format: "APK TLS: ATTACHED <path> <name> <key> <offset> cpus <count>"
        val rest = line.removePrefix("APK TLS: ATTACHED ").trim()
        val parts = rest.split(' ').filter { it.isNotBlank() }
        if (parts.isEmpty()) return
        val path = parts[0]
        val maybeEntry = parts.getOrNull(1).orEmpty()
        val label = when {
            path.endsWith(".apk") && (maybeEntry.endsWith(".so") || maybeEntry.contains(".so.")) -> "${path.substringAfterLast('/')}!/${maybeEntry.substringAfterLast('/')}"
            else -> path.substringAfterLast('/')
        }
        val changed = synchronized(attachedSet) { attachedSet.add(label) }
        if (changed) {
            val list = synchronized(attachedSet) { attachedSet.toList() }
            _state.update { it.copy(attachedLibs = list) }
        }
    }

    fun selectApp(packageName: String, label: String) {
        if (_state.value.status in listOf(CaptureState.RUNNING, CaptureState.STARTING)) return
        saveConfig(_state.value.config.copy(targetPackage = packageName, targetLabel = label, pid = ""))
    }

    fun saveConfig(config: CaptureConfig) {
        prefs.edit {
            putString("binary", if (config.binary == nativeBinary) "bundled" else config.binary)
            putString("library", config.library)
            putString("sslVersion", config.sslVersion)
            putString("pid", config.pid)
            putString("targetPackage", config.targetPackage)
            putString("targetLabel", config.targetLabel)
        }
        val targetChanged = config.targetPackage != _state.value.config.targetPackage
        _state.update { it.copy(config = config, targetUid = lookupTargetUid(config.targetPackage)) }
        if (targetChanged && blockRequested) clearBlockRules()
    }

    private fun loadThemeMode(): ThemeMode {
        val stored = prefs.getString("themeMode", null)
        if (stored != null) return ThemeMode.entries.firstOrNull { it.name == stored } ?: ThemeMode.SYSTEM
        val mode = if (prefs.getBoolean("dark", false)) ThemeMode.DARK else ThemeMode.SYSTEM
        prefs.edit {
            putString("themeMode", mode.name)
            remove("dark")
        }
        return mode
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit { putString("themeMode", mode.name) }
        _state.update { it.copy(themeMode = mode) }
    }

    fun refreshAppLanguage() {
        val current = AppLocaleManager.currentLanguage(app)
        AppLocaleManager.syncProcessLocale(app)
        _state.update { it.copy(appLanguage = current) }
    }

    fun setAppLanguage(language: AppLanguage, activity: Activity?) {
        AppLocaleManager.setLanguage(app, language, activity)
        _state.update { it.copy(appLanguage = language) }
        val snap = _state.value
        if (!stopping && (snap.status == CaptureState.RUNNING || snap.status == CaptureState.STARTING)) {
            val target = snap.config.targetLabel.ifBlank { snap.config.targetPackage }
            CaptureService.updateNotification(app, snap.packets.size, snap.packets.sumOf { it.bytes }, target)
        }
    }

    fun setDynamicColor(enabled: Boolean) {
        prefs.edit { putBoolean("dynamicColor", enabled) }
        _state.update { it.copy(dynamicColor = enabled) }
    }

    fun setAutoPipWhileCapturing(enabled: Boolean) {
        prefs.edit { putBoolean("autoPipWhileCapturing", enabled) }
        _state.update { it.copy(autoPipWhileCapturing = enabled) }
    }

    fun setAutoLaunchTarget(enabled: Boolean) {
        prefs.edit { putBoolean("autoLaunchTarget", enabled) }
        _state.update { it.copy(autoLaunchTarget = enabled) }
    }

    fun setAmoledBlack(enabled: Boolean) {
        prefs.edit { putBoolean("amoledBlack", enabled) }
        _state.update { it.copy(amoledBlack = enabled) }
    }

    fun setAutoMarkRead(enabled: Boolean) {
        prefs.edit { putBoolean("autoMarkRead", enabled) }
        _state.update { it.copy(autoMarkRead = enabled) }
    }

    private fun lookupTargetUid(pkg: String): Int? =
        pkg.takeIf { it.isNotBlank() }?.let { runCatching { app.packageManager.getApplicationInfo(it, 0).uid }.getOrNull() }

    private fun resolveTargetUid(): Int? {
        val pkg = _state.value.config.targetPackage
        if (pkg.isBlank()) return null
        return runCatching { app.packageManager.getApplicationInfo(pkg, 0).uid }
            .getOrElse { throw IllegalStateException(s(R.string.vm_err_get_uid, pkg), it) }
    }

    fun saveBlockRules(rules: List<BlockRule>) {
        val copy = rules.toList()
        prefs.edit { putString("blockRules", BlockRuleCodec.serialize(copy)) }
        _state.update { it.copy(blockRules = copy) }
        if (blockRequested) applyBlockRules()
    }

    fun addBlockDomain(rawDomain: String): Result<String> = runCatching {
        require(BlockRuleCodec.isValidDomain(rawDomain)) { s(R.string.vm_err_invalid_domain) }
        val domain = BlockRuleCodec.normalizeDomain(rawDomain)
        val rules = _state.value.blockRules
        val existing = rules.firstOrNull { BlockRuleCodec.normalizeDomain(it.domain) == domain }
        if (existing == null) {
            saveBlockRules(rules + BlockRule(id = java.util.UUID.randomUUID().toString(), domain = domain))
        } else if (!existing.enabled) {
            saveBlockRules(rules.map { if (it.id == existing.id) it.copy(enabled = true) else it })
        }
        domain
    }

    fun setBlockEnabled(enabled: Boolean) {
        if (enabled) applyBlockRules() else clearBlockRules()
    }

    fun applyBlockRules() = updateFirewall(enable = true)

    fun clearBlockRules() = updateFirewall(enable = false)

    private fun updateFirewall(enable: Boolean, clearMessage: String = s(R.string.vm_block_cleared)) {
        blockRequested = enable
        val revision = ++blockRevision
        _state.update { it.copy(blockBusy = true) }
        viewModelScope.launch {
            blockLock.withLock {
                // DNS resolution can outlast a rule edit or a stop request.
                if (enable && revision != blockRevision) return@withLock
                var active = false
                val status = if (enable) {
                    runCatching { domainBlocker.apply(_state.value.blockRules, resolveTargetUid()).getOrThrow() }
                        .fold({ report ->
                            active = report.activeRules > 0
                            report.summary
                        }, { s(R.string.vm_block_apply_failed, it.message.orEmpty()) })
                } else {
                    runCatching { domainBlocker.clear().getOrThrow() }
                        .fold({ clearMessage }, { s(R.string.vm_block_clear_failed, it.message.orEmpty()) })
                }
                if (revision == blockRevision) {
                    blockRequested = active
                    _state.update { it.copy(blockBusy = false, blockEnabled = active, blockStatus = status) }
                }
            }
        }
    }

    fun saveCryptoRules(rules: List<CryptoRule>) {
        val copy = rules.toList()
        prefs.edit { putString("cryptoRules", RequestCryptoEngine.serializeRules(copy)) }
        _state.update { it.copy(cryptoRules = copy) }
    }

    fun saveHighlightRules(rules: List<HighlightRule>) {
        val copy = rules.toList()
        prefs.edit { putString("highlightRules", HighlightEngine.serializeRules(copy)) }
        _state.update { it.copy(highlightRules = copy) }
    }

    // The live capture is process-local. History marks are scoped by session because
    // independent imports may legitimately contain the same native packet IDs.
    private data class Marks(val colors: Map<Long, HighlightColor> = emptyMap(), val read: Set<Long> = emptySet()) {
        fun retain(ids: Set<Long>) = Marks(colors.filterKeys(ids::contains), read.intersect(ids))
    }
    private fun UiState.marks() = Marks(manualHighlights, readPacketIds)

    private fun historyMarks(id: String): Marks {
        val colors = prefs.getStringSet("colors.$id", emptySet()).orEmpty().associate {
            it.substringBefore('=').toLong() to HighlightColor.valueOf(it.substringAfter('='))
        }
        return Marks(colors, prefs.getStringSet("read.$id", emptySet()).orEmpty().map(String::toLong).toSet())
    }

    private fun saveMarks(id: String?, marks: Marks) {
        if (id == null) liveMarks = marks else prefs.edit {
            putStringSet("colors.$id", marks.colors.map { "${it.key}=${it.value.name}" }.toSet())
            putStringSet("read.$id", marks.read.map(Long::toString).toSet())
        }
    }

    private fun changeMarks(change: (Marks) -> Marks) = synchronized(historyLock) {
        val s = _state.value
        val marks = change(s.marks())
        saveMarks(s.activeHistorySession?.id, marks)
        _state.update { it.copy(manualHighlights = marks.colors, readPacketIds = marks.read) }
    }

    fun setManualHighlight(packetId: Long, color: HighlightColor?) = changeMarks {
        it.copy(colors = if (color == null) it.colors - packetId else it.colors + (packetId to color))
    }

    fun markPacketRead(packetId: Long) = changeMarks { it.copy(read = it.read + packetId) }

    fun setHistoryRetention(retention: HistoryRetention) {
        prefs.edit { putString("historyRetention", retention.name) }
        _state.update { it.copy(historyRetention = retention) }
        viewModelScope.launch(Dispatchers.IO) { refreshRetention() }
    }

    private fun refreshRetention() = synchronized(historyLock) {
        runCatching {
            historyStore.pruneExpired(_state.value.historyRetention)
            refreshHistory()
        }.onFailure(::storageError)
        Unit
    }

    // The history lock covers disk mutation AND publishing its matching UI snapshot.
    private fun refreshHistory() {
        val sessions = historyStore.listSessions()
        val remaining = sessions.map { it.id }.toSet()
        val removed = _state.value.historySessions.filterNot { it.id in remaining }
        if (removed.isNotEmpty()) prefs.edit {
            removed.forEach { remove("colors.${it.id}"); remove("read.${it.id}") }
        }
        _state.update { s ->
            val active = sessions.find { it.id == s.activeHistorySession?.id }
            if (active == null && s.activeHistorySession != null)
                s.copy(historySessions = sessions, activeHistorySession = null, historyPackets = emptyList(),
                    manualHighlights = liveMarks.colors, readPacketIds = liveMarks.read)
            else s.copy(historySessions = sessions, activeHistorySession = active)
        }
    }

    private fun storageError(e: Throwable) {
        _state.update { it.copy(message = s(R.string.vm_storage_error, e.message.orEmpty())) }
    }

    private fun snapshotLive() = synchronized(storeLock) { packetStore.values.toList().asReversed() }

    private fun saveSnapshot(
        name: String?, targetLabel: String, targetPackage: String, packets: List<Packet>, autoSaved: Boolean, marks: Marks,
    ): CaptureSessionMeta {
        require(packets.isNotEmpty()) { s(R.string.vm_no_packets_to_save) }
        val title = name?.takeIf(String::isNotBlank) ?: "${targetLabel.ifBlank { targetPackage.ifBlank { s(R.string.vm_default_session_name) } }} · ${java.time.LocalDateTime.now().withNano(0)}"
        val meta = historyStore.saveSession(title, targetLabel, targetPackage, packets, autoSaved)
        saveMarks(meta.id, marks.retain(packets.map { it.id }.toSet()))
        refreshHistory()
        return meta
    }

    @WorkerThread
    fun saveCurrentSession(name: String? = null, packets: List<Packet>? = null): Result<CaptureSessionMeta> = runCatching {
        synchronized(historyLock) {
            val s = _state.value
            val active = s.activeHistorySession
            saveSnapshot(name, active?.targetLabel ?: s.config.targetLabel, active?.targetPackage ?: s.config.targetPackage,
                packets ?: if (active != null) s.historyPackets else snapshotLive(), false, s.marks())
        }
    }

    private fun showHistory(meta: CaptureSessionMeta, packets: List<Packet>) {
        val marks = historyMarks(meta.id)
        _state.update { it.copy(activeHistorySession = meta, historyPackets = packets,
            manualHighlights = marks.colors, readPacketIds = marks.read) }
    }

    @WorkerThread
    fun openHistorySession(id: String): Result<Unit> = runCatching {
        synchronized(historyLock) {
            val meta = historyStore.listSessions().find { it.id == id } ?: error(s(R.string.vm_history_not_found))
            showHistory(meta, historyStore.loadSessionPackets(id).getOrThrow())
        }
    }

    fun exitHistorySession() = synchronized(historyLock) {
        _state.update { it.copy(activeHistorySession = null, historyPackets = emptyList(),
            manualHighlights = liveMarks.colors, readPacketIds = liveMarks.read) }
    }

    @WorkerThread
    fun exportHistorySessionHar(id: String): Result<String> = synchronized(historyLock) {
        historyStore.loadSessionPackets(id).map { HarExporter.export(it, BuildConfig.VERSION_NAME) }
    }

    @WorkerThread
    fun renameHistorySession(id: String, newName: String) = synchronized(historyLock) {
        if (historyStore.renameSession(id, newName)) refreshHistory()
    }

    @WorkerThread
    fun deleteHistorySession(id: String) = synchronized(historyLock) {
        if (historyStore.deleteSession(id)) refreshHistory()
    }

    @WorkerThread
    fun importPacketsFromText(rawText: String, sourceName: String): Result<CaptureSessionMeta> = runCatching {
        synchronized(historyLock) {
            // HAR has no native packet ID. Reserve a separate ID range across imports/restarts.
            val start = prefs.getLong("nextHarId", Long.MIN_VALUE)
            val packets = HarImporter.import(rawText, start).getOrThrow().sortedByDescending { it.timestamp }
            prefs.edit { putLong("nextHarId", Math.addExact(start, packets.size.toLong())) }
            val pkg = packets.first().packageName.takeIf { p -> packets.all { it.packageName == p } }.orEmpty()
            val label = packets.first().app.takeIf { a -> packets.all { it.app == a } }.orEmpty()
            val meta = saveSnapshot(sourceName, label, pkg, packets, false, Marks())
            showHistory(meta, packets)
            meta
        }
    }

    @WorkerThread
    fun deletePackets(ids: Set<Long>) = synchronized(historyLock) {
        if (ids.isEmpty()) return
        val s = _state.value
        val meta = s.activeHistorySession
        if (meta == null) {
            synchronized(storeLock) {
                if (s.status == CaptureState.STARTING || s.status == CaptureState.RUNNING) {
                    deletedThisRun.addAll(ids.filter(packetStore::containsKey))
                }
                packetStore.keys.removeAll(ids)
            }
            flushPacketsToUi()
        } else {
            val keep = s.historyPackets.filterNot { it.id in ids }
            val updated = historyStore.saveSession(meta.name, meta.targetLabel, meta.targetPackage, keep, meta.autoSaved, meta.id)
            _state.update { it.copy(activeHistorySession = updated, historyPackets = keep) }
            refreshHistory()
        }
        changeMarks { Marks(it.colors - ids, it.read - ids) }
    }

    private fun refreshFavorites() {
        val items = favoritesStore.list()
        _state.update { it.copy(favorites = items) }
    }

    @WorkerThread
    fun toggleFavorite(packet: Packet): Boolean = synchronized(favoritesLock) {
        val removed = favoritesStore.removeByPacket(packet)
        if (!removed) favoritesStore.addOrUpdate(packet)
        refreshFavorites()
        !removed
    }

    @WorkerThread
    fun updateFavoriteMeta(id: String, name: String, note: String) = synchronized(favoritesLock) {
        if (favoritesStore.updateMeta(id, name, note)) refreshFavorites()
    }

    @WorkerThread
    fun deleteFavorite(id: String) = synchronized(favoritesLock) {
        if (favoritesStore.removeById(id)) refreshFavorites()
    }

    @WorkerThread
    fun exportFavoritesJson(): String = favoritesStore.exportJson()

    @WorkerThread
    fun importFavoritesJson(raw: String): Result<Int> = synchronized(favoritesLock) {
        favoritesStore.importJson(raw).mapCatching { count -> refreshFavorites(); count }
    }

    fun dismissMessage() { _state.update { it.copy(message = "") } }

    fun clear() {
        synchronized(historyLock) {
            synchronized(storeLock) {
                packetStore.clear()
                packetsDirty.set(false)
                bytesSinceTick.set(0)
                liveMarks = Marks()
                _state.update {
                    val cleared = it.copy(packets = emptyList(), rates = List(40) { 0L })
                    if (it.activeHistorySession == null) cleared.copy(manualHighlights = emptyMap(), readPacketIds = emptySet()) else cleared
                }
            }
        }
        viewModelScope.launch { updateNotificationIfChanged() }
    }

    fun inspect() = viewModelScope.launch {
        _state.update { it.copy(diagnostic = s(R.string.vm_inspecting)) }
        val result = runCatching { root.inspect(_state.value.config) }
        _state.update { it.copy(diagnostic = result.getOrElse { e -> e.message ?: s(R.string.vm_inspect_failed) }) }
    }

    fun relaunchTarget(onResult: (Result<Unit>) -> Unit = {}) {
        val pkg = _state.value.config.targetPackage
        if (pkg.isBlank()) {
            onResult(Result.failure(IllegalStateException(s(R.string.vm_select_target_first))))
            return
        }
        viewModelScope.launch {
            val res = root.relaunchApp(pkg)
            res.onFailure { e -> log(s(R.string.vm_log_relaunch_failed, e.message.orEmpty())) }
            res.onSuccess { log(s(R.string.vm_log_relaunch_ok, pkg)) }
            onResult(res)
        }
    }

    fun toggleWebInspector(): Result<String> {
        return if (webInspector.running) {
            webInspector.stop()
            _state.update { it.copy(webInspectorRunning = false, webInspectorPort = 0, webInspectorToken = "", webInspectorHosts = emptyList()) }
            Result.success(s(R.string.vm_web_stopped))
        } else {
            runCatching {
                val (port, token) = webInspector.start()
                val hosts = WebInspectorServer.localIpv4Addresses()
                _state.update { it.copy(webInspectorRunning = true, webInspectorPort = port, webInspectorToken = token, webInspectorHosts = hosts) }
                val primaryHost = hosts.firstOrNull() ?: "127.0.0.1"
                "http://$primaryHost:$port/?token=$token"
            }.onFailure { e ->
                _state.update { it.copy(message = s(R.string.vm_web_start_failed, e.message.orEmpty())) }
            }
        }
    }

    fun toggle() {
        if (_state.value.status in listOf(CaptureState.RUNNING, CaptureState.STARTING)) stop() else start()
    }

    private fun start() {
        if (job?.isActive == true) return
        stopping = false
        synchronized(storeLock) { deletedThisRun.clear() }
        probeReady = false; channelReady = false; apkReady = false
        autoLaunchedThisRun = false
        synchronized(attachedSet) { attachedSet.clear() }
        try { ContextCompat.startForegroundService(app, Intent(app, CaptureService::class.java)) }
        catch (e: Exception) {
            _state.update { it.copy(status = CaptureState.ERROR, message = s(R.string.vm_fgs_start_failed, e.message.orEmpty())) }
            return
        }
        _state.update { it.copy(status = CaptureState.STARTING, message = "", logTail = "", attachedLibs = emptyList(), elapsed = 0, targetUid = lookupTargetUid(it.config.targetPackage)) }
        job = viewModelScope.launch {
            val parser = TlsStreamParser(::add)
            val flush = launch {
                while (isActive) {
                    delay(100)
                    parser.flush()
                    if (packetsDirty.get()) flushPacketsToUi()
                }
            }
            val logs = ArrayDeque<String>()
            val refreshIdentities = launch {
                while (isActive) {
                    runCatching { identities.refresh() }
                    val snap = _state.value
                    synchronized(storeLock) {
                        for ((id, pkt) in packetStore.entries.toList()) {
                            packetStore[id] = identities.identify(pkt, snap.config.targetPackage, snap.targetUid, snap.config.targetLabel)
                        }
                    }
                    flushPacketsToUi()
                    delay(3000)
                }
            }
            val startupTimeout = launch {
                delay(30000)
                if (_state.value.status == CaptureState.STARTING) {
                    stopping = true
                    root.stop()
                    _state.update { it.copy(status = CaptureState.ERROR, message = s(R.string.vm_start_timeout)) }
                    job?.cancel()
                }
            }
            try {
                val diagnostics = root.inspect(_state.value.config)
                log(diagnostics)
                _state.update { it.copy(diagnostic = diagnostics) }
                val code = root.run(_state.value.config, parser::accept) { line ->
                    if (line.startsWith("CAPTURE_GAP")) parser.gap()
                    if (line.startsWith("APK TLS: ATTACHED ")) recordAttachedLib(line)
                    log(line)
                    synchronized(logs) { logs.addLast(line.take(1000)); if (logs.size > 15) logs.removeFirst() }
                    if (line.contains("probe started successfully")) probeReady = true
                    if (line == "ECAPTURE_CHANNEL_READY") channelReady = true
                    if (line.startsWith("APK TLS: APK_PROBES_READY")) apkReady = true
                    if (probeReady && channelReady && apkReady) {
                        val wasStarting = _state.value.status == CaptureState.STARTING
                        _state.update { it.copy(status = CaptureState.RUNNING) }
                        viewModelScope.launch { if (clock?.isActive != true) startClock() }
                        if (wasStarting && !autoLaunchedThisRun && _state.value.autoLaunchTarget && _state.value.config.targetPackage.isNotBlank()) {
                            autoLaunchedThisRun = true
                            relaunchTarget()
                        }
                    }
                }
                if (!stopping) error(s(R.string.vm_exited, code, synchronized(logs) { logs.joinToString("\n") }))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!stopping) _state.update { it.copy(status = CaptureState.ERROR, message = (e.message ?: s(R.string.vm_start_failed)) + "\n" + it.logTail.takeLast(3000)) }
            } finally {
                flush.cancel()
                parser.flush()
                flushPacketsToUi()
                refreshIdentities.cancel()
                startupTimeout.cancel()
                clock?.cancel()
                app.stopService(Intent(app, CaptureService::class.java))
            }
        }
    }

    private fun startClock() {
        clock?.cancel()
        bytesSinceTick.set(0)
        lastNotifiedCount = -1
        lastNotifiedBytes = -1L
        clock = viewModelScope.launch {
            while (isActive) {
                delay(1000)
                val delta = bytesSinceTick.getAndSet(0)
                _state.update { it.copy(elapsed = it.elapsed + 1, rates = (it.rates.drop(1) + delta)) }
                updateNotificationIfChanged()
            }
        }
    }

    private fun updateNotificationIfChanged() {
        val snap = _state.value
        if (stopping || snap.status != CaptureState.RUNNING) return
        val count = snap.packets.size
        val totalBytes = snap.packets.sumOf { it.bytes }
        if (count == lastNotifiedCount && totalBytes == lastNotifiedBytes) return
        val target = snap.config.targetLabel.ifBlank { snap.config.targetPackage }
        if (CaptureService.updateNotification(app, count, totalBytes, target)) {
            lastNotifiedCount = count
            lastNotifiedBytes = totalBytes
        }
    }

    fun stop() {
        if (blockRequested) updateFirewall(enable = false, clearMessage = s(R.string.vm_block_auto_cleared))
        if (stopping) return
        if (_state.value.status !in listOf(CaptureState.RUNNING, CaptureState.STARTING)) return
        stopping = true
        clock?.cancel()
        viewModelScope.launch {
            try { root.stop() } catch (e: Exception) { log(s(R.string.vm_stop_error, e.message.orEmpty())) }
            job?.cancelAndJoin()
            app.stopService(Intent(app, CaptureService::class.java))
            val s = _state.value
            val snapshot = if (s.historyRetention == HistoryRetention.MANUAL) emptyList() else snapshotLive()
            val marks = synchronized(historyLock) { liveMarks }
            _state.update { it.copy(status = CaptureState.IDLE) }
            if (snapshot.isNotEmpty()) withContext(Dispatchers.IO) {
                synchronized(historyLock) {
                    runCatching {
                        val retention = _state.value.historyRetention
                        if (retention != HistoryRetention.MANUAL) {
                            historyStore.pruneExpired(retention)
                            saveSnapshot(null, s.config.targetLabel, s.config.targetPackage, snapshot, true, marks)
                        }
                    }.onFailure(::storageError)
                }
            }
        }
    }

    fun testRequest() = viewModelScope.launch {
        if (_state.value.status != CaptureState.RUNNING) {
            _state.update { it.copy(testResult = s(R.string.vm_test_not_running)) }
            return@launch
        }
        val marker = "utap-" + java.util.UUID.randomUUID().toString()
        _state.update { it.copy(testResult = s(R.string.vm_test_sending, marker)) }
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val c = java.net.URL("https://example.com/?$marker").openConnection() as javax.net.ssl.HttpsURLConnection
                c.connectTimeout = 12000; c.readTimeout = 12000
                c.setRequestProperty("User-Agent", "uTap/${BuildConfig.VERSION_NAME}")
                c.setRequestProperty("Accept-Encoding", "identity")
                try { val code = c.responseCode; c.inputStream.use { it.readBytes() }; code } finally { c.disconnect() }
            }
        }
        _state.update { it.copy(testResult = result.fold({ code -> s(R.string.vm_test_returned, code, marker) }, { e -> s(R.string.vm_test_failed, e.message.orEmpty()) })) }
        delay(1500)
        val matched = _state.value.packets.any { it.request.contains(marker) }
        if (matched) _state.update { it.copy(testResult = s(R.string.vm_test_captured, marker)) }
    }

    fun exportHar(packets: List<Packet> = _state.value.activePackets()): String = HarExporter.export(packets, BuildConfig.VERSION_NAME)

    fun exportJson(packets: List<Packet>? = null): String {
        val s = _state.value
        return encodeSessionJson(packets ?: s.activePackets(), s, s.activeHistorySession)
    }

    private fun encodeSessionJson(packets: List<Packet>, state: UiState, history: CaptureSessionMeta?): String = JSONObject().apply {
        put("app", "uTap")
        put("version", BuildConfig.VERSION_NAME)
        put("targetPackage", history?.targetPackage ?: state.config.targetPackage)
        put("targetLabel", history?.targetLabel ?: state.config.targetLabel)
        put("mode", state.mode.name)
        put("exportedAt", System.currentTimeMillis())
        put("events", PacketJsonCodec.encodeAll(packets.asReversed()))
    }.toString(2)

    companion object {
        private const val MAX_PACKETS = 2000
        private const val MAX_MEMORY_BYTES = 48 * 1024 * 1024
    }
}

internal data class PendingBinaryExport(val label: String, val bytes: ByteArray)
internal data class PendingExport(val label: String, val contents: String)

class CaptureViewModel(app: Application) : AndroidViewModel(app) {
    // The document picker may outlive the Activity. Keep large exports out of saved instance state.
    internal var pendingBinaryExport: PendingBinaryExport? = null
    internal var pendingExport: PendingExport? = null
    private val controller = (app as UTapApplication).capture
    val state = controller.state
    fun saveConfig(config: CaptureConfig) = controller.saveConfig(config)
    fun selectApp(packageName: String, label: String) = controller.selectApp(packageName, label)
    fun setThemeMode(mode: ThemeMode) = controller.setThemeMode(mode)
    fun refreshAppLanguage() = controller.refreshAppLanguage()
    fun setAppLanguage(language: AppLanguage, activity: Activity?) = controller.setAppLanguage(language, activity)
    fun setDynamicColor(enabled: Boolean) = controller.setDynamicColor(enabled)
    fun setAutoPipWhileCapturing(enabled: Boolean) = controller.setAutoPipWhileCapturing(enabled)
    fun setAutoLaunchTarget(enabled: Boolean) = controller.setAutoLaunchTarget(enabled)
    fun setAmoledBlack(enabled: Boolean) = controller.setAmoledBlack(enabled)
    fun setHistoryRetention(retention: HistoryRetention) = controller.setHistoryRetention(retention)
    @WorkerThread fun saveCurrentSession(name: String? = null, packets: List<Packet>? = null) = controller.saveCurrentSession(name, packets)
    @WorkerThread fun openHistorySession(id: String) = controller.openHistorySession(id)
    fun exitHistorySession() = controller.exitHistorySession()
    @WorkerThread fun exportHistorySessionHar(id: String) = controller.exportHistorySessionHar(id)
    @WorkerThread fun renameHistorySession(id: String, newName: String) = controller.renameHistorySession(id, newName)
    @WorkerThread fun deleteHistorySession(id: String) = controller.deleteHistorySession(id)
    @WorkerThread fun importPacketsFromText(rawText: String, sourceName: String) = controller.importPacketsFromText(rawText, sourceName)
    @WorkerThread fun toggleFavorite(packet: Packet) = controller.toggleFavorite(packet)
    @WorkerThread fun updateFavoriteMeta(id: String, name: String, note: String) = controller.updateFavoriteMeta(id, name, note)
    @WorkerThread fun deleteFavorite(id: String) = controller.deleteFavorite(id)
    @WorkerThread fun exportFavoritesJson() = controller.exportFavoritesJson()
    @WorkerThread fun importFavoritesJson(raw: String) = controller.importFavoritesJson(raw)
    fun saveBlockRules(rules: List<BlockRule>) = controller.saveBlockRules(rules)
    fun addBlockDomain(rawDomain: String) = controller.addBlockDomain(rawDomain)
    fun setBlockEnabled(enabled: Boolean) = controller.setBlockEnabled(enabled)
    fun applyBlockRules() = controller.applyBlockRules()
    fun clearBlockRules() = controller.clearBlockRules()
    fun saveCryptoRules(rules: List<CryptoRule>) = controller.saveCryptoRules(rules)
    fun saveHighlightRules(rules: List<HighlightRule>) = controller.saveHighlightRules(rules)
    fun setManualHighlight(packetId: Long, color: HighlightColor?) = controller.setManualHighlight(packetId, color)
    fun setAutoMarkRead(enabled: Boolean) = controller.setAutoMarkRead(enabled)
    fun markPacketRead(packetId: Long) = controller.markPacketRead(packetId)
    @WorkerThread fun deletePackets(ids: Set<Long>) = controller.deletePackets(ids)
    fun dismissMessage() = controller.dismissMessage()
    fun clear() = controller.clear()
    fun inspect() { controller.inspect() }
    fun relaunchTarget(onResult: (Result<Unit>) -> Unit = {}) = controller.relaunchTarget(onResult)
    fun toggleWebInspector(): Result<String> = controller.toggleWebInspector()
    fun toggle() = controller.toggle()
    fun stop() = controller.stop()
    fun testRequest() { controller.testRequest() }
    fun exportJson(packets: List<Packet>? = null) = controller.exportJson(packets)
    fun exportHar(packets: List<Packet>? = null) = if (packets == null) controller.exportHar() else controller.exportHar(packets)
}
