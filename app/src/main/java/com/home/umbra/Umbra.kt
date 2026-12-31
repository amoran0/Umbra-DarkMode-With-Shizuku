package com.home.umbra

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Process
import android.service.quicksettings.TileService
import android.content.ComponentName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class UiState(
    val link: LinkState = LinkState.Connecting,
    val loaded: Boolean = false, // The switch and lists below are the phone's real ones
    val backend: Int = Backend.LEGACY,
    val master: Boolean = false,
    val modes: Map<String, Mode> = emptyMap(),
    val layered: Set<String> = emptySet(), // Darkened by the layer without being asked to
    val ownSeen: Set<String> = emptySet(), // Have a dark mode, although their theme does not say so
    val apps: List<AppEntry>? = null,
    val error: String? = null,
) {
    fun mode(pkg: String) = modes[pkg] ?: Mode.AUTO
    fun support(app: AppEntry) = if (app.pkg in ownSeen) DarkSupport.OWN else app.support
}

/** Application-wide state. Everything that changes the phone goes through here, one step at a time. */
class Umbra : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock = Mutex()
    private val barIcons by lazy { if (Build.VERSION.SDK_INT >= 31) BarIcons(this) else null }
    private val userId = Process.myUid() / 100_000
    private val prefs by lazy { getSharedPreferences("umbra", MODE_PRIVATE) }

    private val mutable = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = mutable

    override fun onCreate() {
        super.onCreate()
        Link.init(this)
        scope.launch {
            Link.state.collect { link ->
                mutable.update { it.copy(link = link, loaded = it.loaded && link is LinkState.Ready) }
                if (link is LinkState.Ready) sync()
                refreshTile()
            }
        }
    }

    fun rescan() = scope.launch(Dispatchers.Default) {
        val apps = AppScanner.scan(this@Umbra)
        mutable.update { it.copy(apps = apps) }
        val undarkened = apps.filter { it.support != DarkSupport.OWN && !it.pictures }
        val refusing = undarkened.filter { it.refuses && it.support == DarkSupport.NONE }.mapTo(HashSet()) { it.pkg }
        val watch = undarkened.mapTo(HashSet()) { it.pkg } - refusing
        val own = apps.filter { it.support == DarkSupport.OWN }.mapTo(HashSet()) { it.pkg }
        val none = undarkened.filter { it.support == DarkSupport.NONE }.mapTo(HashSet()) { it.pkg }
        prefs.edit().putStringSet(PREF_NONE, none).putStringSet(PREF_OWN, own).putStringSet(PREF_REFUSING, refusing).putStringSet(PREF_WATCH, watch).apply()
        sync()
    }

    /**
     * Reads the phone's settings. What the system does not remember itself is kept here, and set again every time
     * Shizuku starts: the older property is lost with a restart, and nothing watches the front app until then.
     */
    fun sync() = act { service ->
        val status = service.status(userId)
        val backend = status.getInt(DarkService.KEY_BACKEND)
        val saved = Mode.entries.flatMap { mode -> prefs.getStringSet(mode.name, emptySet()).orEmpty().map { it to mode } }.toMap()
        val modes = if (backend == Backend.PER_APP) {
            val always = status.getStringArrayList(DarkService.KEY_ALWAYS).orEmpty()
            val never = status.getStringArrayList(DarkService.KEY_NEVER).orEmpty()
            always.associateWith { Mode.ALWAYS } + never.associateWith { Mode.NEVER } + saved.filterValues { it == Mode.INVERT }
        } else {
            saved.filterValues { it in Mode.availableOn(backend) }
        }
        val own = saved(PREF_OWN_SEEN) + status.getStringArrayList(DarkService.KEY_OWN).orEmpty()
        val light = saved(PREF_LIGHT_SEEN) + status.getStringArrayList(DarkService.KEY_LIGHT).orEmpty() - own
        prefs.edit().putStringSet(PREF_OWN_SEEN, own).putStringSet(PREF_LIGHT_SEEN, light).apply()
        val master = if (backend == Backend.PER_APP) status.getBoolean(DarkService.KEY_MASTER) else prefs.getBoolean(PREF_MASTER, false)
        apply(service, backend, master, modes)
    }

    fun setMaster(on: Boolean) = act { service ->
        val now = state.value
        if (now.backend == Backend.PER_APP) service.setMaster(userId, on)
        prefs.edit().putBoolean(PREF_MASTER, on).apply()
        apply(service, now.backend, on, now.modes)
    }

    fun setMode(pkg: String, mode: Mode) = act { service ->
        val now = state.value
        val modes = if (mode == Mode.AUTO) now.modes - pkg else now.modes + (pkg to mode)
        // An app that is inverted must not be darkened as well, or it would turn light again
        if (now.backend == Backend.PER_APP) service.setOverride(userId, pkg, if (mode == Mode.INVERT) Mode.NEVER.id else mode.id)
        prefs.edit().apply { Mode.entries.forEach { putStringSet(it.name, modes.packages(it)) } }.apply()
        apply(service, now.backend, now.master, modes)
    }

    private fun apply(service: IDarkService, backend: Int, master: Boolean, modes: Map<String, Mode>) {
        // Automatic has to work for apps that refuse as well
        val able = master && REDRAWS && backend == Backend.LEGACY
        val own = saved(PREF_OWN) + saved(PREF_OWN_SEEN) // These are never touched, unless the user says so
        val light = if (able) saved(PREF_REFUSING) + saved(PREF_LIGHT_SEEN) - own - modes.keys else emptySet()
        val watch = if (able) saved(PREF_WATCH) - light - own - modes.keys else emptySet()
        val start = if (master && REDRAWS && backend == Backend.PER_APP) saved(PREF_NONE) - own - modes.packages(Mode.NEVER) - modes.packages(Mode.INVERT) else emptySet()
        val unsure = if (start.isEmpty()) emptySet() else saved(PREF_WATCH) - saved(PREF_NONE) - own - modes.packages(Mode.NEVER) - modes.packages(Mode.INVERT)
        if (start.isNotEmpty() && Build.VERSION.SDK_INT >= 31) service.setBarIcons(userId, barIcons as IBarIcons)
        service.setFrontRules(
            userId, master && backend == Backend.LEGACY,
            (modes.packages(Mode.NEVER) + own - modes.packages(Mode.INVERT)).toList(),
            if (master) modes.packages(Mode.INVERT).toList() else emptyList(),
            light.toList(), watch.toList(), start.toList(), unsure.toList(),
        )
        mutable.update { it.copy(backend = backend, master = master, modes = modes, layered = light, ownSeen = saved(PREF_OWN_SEEN), loaded = true) }
        refreshTile()
    }

    private fun saved(key: String): Set<String> = prefs.getStringSet(key, null).orEmpty()
    private fun Map<String, Mode>.packages(mode: Mode) = filterValues { it == mode }.keys

    fun setNight(on: Boolean) = act { it.setNight(on) }

    /** Windows that are already open keep their colours in the older method, so the app has to start again. */
    fun restart(pkg: String) = act { service ->
        service.forceStop(userId, pkg)
        open(pkg)
    }

    fun open(pkg: String) {
        packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun clearError() = mutable.update { it.copy(error = null) }

    private fun act(block: suspend (IDarkService) -> Unit) = scope.launch(Dispatchers.IO) {
        lock.withLock {
            val service = (Link.state.value as? LinkState.Ready)?.service ?: return@withLock
            runCatching { block(service) }.onFailure { failure ->
                mutable.update { it.copy(error = failure.message ?: failure.javaClass.simpleName) }
                Link.refresh()
            }
        }
    }

    private fun refreshTile() = TileService.requestListeningState(this, ComponentName(this, DarkTile::class.java))

    private companion object {
        const val PREF_MASTER = "master"
        const val PREF_REFUSING = "refusing" // Known from the way they are built
        const val PREF_NONE = "none" // No dark theme
        const val PREF_OWN = "own"
        const val PREF_OWN_SEEN = "ownSeen" // Seen to be dark without help
        const val PREF_LIGHT_SEEN = "lightSeen" // Seen to stay light
        const val PREF_WATCH = "watch"
    }
}

val Context.umbra get() = applicationContext as Umbra
