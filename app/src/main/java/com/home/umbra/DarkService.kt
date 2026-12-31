package com.home.umbra

import android.app.ActivityManager
import android.app.IActivityController
import android.app.TaskStackListener
import android.content.Intent
import android.content.res.Configuration
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * The privileged half of the app. Shizuku runs it as the shell user, which may write the system settings
 * and properties that a normal app cannot. It only offers the few operations below, never a general shell.
 */
class DarkService : IDarkService.Stub() {

    private var watcher: Watcher? = null

    init {
        // Drawing has a few milliseconds for each frame. As machine code it takes less of them, from the next start on
        if (REDRAWS) thread(name = "umbra-compile") { runCatching { run("cmd", "package", "compile", "-m", "speed", BuildConfig.APPLICATION_ID) } }
    }

    override fun destroy() {
        watcher?.stop()
        exitProcess(0)
    }

    @Synchronized
    override fun status(userId: Int) = Bundle().apply {
        putStringArrayList(KEY_LIGHT, ArrayList(watcher?.learned(light = true).orEmpty()))
        putStringArrayList(KEY_OWN, ArrayList(watcher?.learned(light = false).orEmpty()))
        val backend = detectBackend()
        putInt(KEY_BACKEND, backend)
        if (backend == Backend.PER_APP) {
            putBoolean(KEY_MASTER, getSetting(userId, "secure", FORCE_INVERT) == "1")
            putStringArrayList(KEY_ALWAYS, ArrayList(PackageCsv.parse(getSetting(userId, "system", LIST_ENABLE))))
            putStringArrayList(KEY_NEVER, ArrayList(PackageCsv.parse(getSetting(userId, "system", LIST_DISABLE))))
        }
    }

    /** Someone who has dark mode on a schedule keeps it: this then only counts until the next switch. */
    override fun setNight(on: Boolean) {
        if (!switchWithinSchedule(on)) run("cmd", "uimode", "night", if (on) "yes" else "no")
    }

    private fun switchWithinSchedule(on: Boolean): Boolean = Build.VERSION.SDK_INT >= 30 && runCatching {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "uimode")
        val service = Class.forName("android.app.IUiModeManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        val type = Class.forName("android.app.IUiModeManager")
        val mode = run("cmd", "uimode", "night") // "Night mode: custom_schedule"
        ("auto" in mode || "custom" in mode) &&
            type.getMethod("setNightModeActivated", Boolean::class.java).invoke(service, on) as Boolean
    }.getOrDefault(false)

    override fun setMaster(userId: Int, on: Boolean) = putSetting(userId, "secure", FORCE_INVERT, if (on) "1" else "0")

    /** Edits the lists as they are now, so choices made in the system's own screen are kept. */
    @Synchronized
    override fun setOverride(userId: Int, pkg: String, mode: Int) {
        require(PackageCsv.isPackage(pkg)) { "Not a package name" }
        edit(userId, LIST_ENABLE, pkg, mode == Mode.ALWAYS.id)
        edit(userId, LIST_DISABLE, pkg, mode == Mode.NEVER.id)
    }

    private fun edit(userId: Int, list: String, pkg: String, present: Boolean) {
        val now = PackageCsv.parse(getSetting(userId, "system", list))
        val next = if (present) now + pkg else now - pkg
        if (next != now) putSetting(userId, "system", list, PackageCsv.format(next))
    }

    @Synchronized
    override fun setFrontRules(userId: Int, legacy: Boolean, leave: List<String>, chosen: List<String>, light: List<String>, watch: List<String>, start: List<String>, unsure: List<String>) {
        val rules = FrontRules(legacy, leave.toSet(), chosen.toSet(), light.toSet(), watch.toSet(), start.toSet(), unsure.toSet())
        if (rules.needsWatcher) {
            val current = watcher ?: Watcher(userId) { bar.setLight(userId, it) }.also { watcher = it }
            current.rules = rules
            current.start() // Every time: there is one such place in the system, and test tools like monkey take it over
        } else {
            watcher?.stop()
            watcher = null
        }
        if (Build.VERSION.SDK_INT >= 29) setProp(PROP_FORCE_DARK, legacy.toString())
    }

    override fun forceStop(userId: Int, pkg: String) {
        require(PackageCsv.isPackage(pkg)) { "Not a package name" }
        run("am", "force-stop", "--user", userId.toString(), pkg)
    }

    @Synchronized
    override fun setBarIcons(userId: Int, icons: IBarIcons) {
        run("cmd", "appops", "set", "--user", userId.toString(), BuildConfig.APPLICATION_ID, "SYSTEM_ALERT_WINDOW", "allow")
        bar.icons = icons
    }

    private val bar = Bar()

    /** Reaches [BarIcons] in the app, and wakes the app up for it if need be. */
    private class Bar {
        private val worker = Executors.newSingleThreadExecutor()
        private val token = Binder()
        private var wanted = false // Only touched by the worker, like the rest
        private var user = 0

        var icons: IBarIcons? = null
            set(value) { worker.execute { field = value; if (wanted) tell(true) } }

        fun setLight(userId: Int, on: Boolean) {
            worker.execute {
                if (on == wanted) return@execute
                wanted = on
                user = userId
                // Asking for something of the app starts it, and keeps it from being stopped until this is given back
                if (on) runCatching(::hold).onFailure { Log.w("Umbra", "app", it) }
                tell(on)
                if (!on) runCatching(::release).onFailure { Log.w("Umbra", "app", it) }
            }
        }

        private fun tell(on: Boolean) { runCatching { icons?.setLight(on) } } // An app that is gone registers again when it starts

        private fun hold() {
            type.getMethod("getContentProviderExternal", String::class.java, Int::class.java, IBinder::class.java, String::class.java)
                .invoke(activityManager(), PROVIDER, user, token, "umbra")
        }

        private fun release() {
            type.getMethod("removeContentProviderExternalAsUser", String::class.java, IBinder::class.java, Int::class.java)
                .invoke(activityManager(), PROVIDER, token, user)
        }

        private companion object {
            const val PROVIDER = BuildConfig.APPLICATION_ID + ".shizuku"
            val type: Class<*> by lazy { Class.forName("android.app.IActivityManager") }
        }
    }

    /**
     * Follows which app comes to the front. The system announces every activity here and waits for the answer, so
     * the force dark property, which each window reads when it is created, can be set for that app just in time.
     */
    private class Watcher(private val userId: Int, private val lightBar: (Boolean) -> Unit) : IActivityController.Stub() {
        @Volatile var rules = FrontRules()
        private val worker = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
        private var inverted = false // Only touched by the worker
        /** Photos keep their colours here. Null where the phone does not allow it: then the whole screen is inverted. */
        private val redraw: Redraw?
            get() {
                // The check can fail for a moment, as when the screen is off. That must not decide for good
                if (made == null && REDRAWS && attempts++ < 5) {
                    made = runCatching { LiveDark.start(::isSecure, ::onLearned, ::onBroken) }.onFailure { Log.w("Umbra", "Using plain inversion", it) }.getOrNull()
                }
                return made
            }
        private var made: Redraw? = null // Only touched by the worker
        private var attempts = 0
        @Volatile private var broken = false
        private val learned = ConcurrentHashMap<String, Boolean>()

        /** Apps that were seen to stay [light], or to have a dark mode of their own. */
        fun learned(light: Boolean) = learned.filterValues { it == light }.keys

        private fun onLearned(pkg: String, light: Boolean) { learned[pkg] = light }

        private fun onBroken(pkg: String?) {
            broken = true
            if (!worker.isShutdown) worker.execute { made?.hide(); change(pkg != null && rules.forApp(pkg).layer in listOf(Layer.CHOSEN, Layer.KNOWN)) }
        }

        private fun prepareFor(pkg: String?): Boolean {
            calledAt = SystemClock.uptimeMillis()
            val front = rules.forApp(pkg ?: return true)
            val light = learned[pkg]
            val layer = if (front.layer == Layer.CHOSEN || front.layer == Layer.NONE || light == null) front.layer else if (light) Layer.KNOWN else Layer.NONE
            if (Build.VERSION.SDK_INT >= 29 && rules.legacy) setProp(PROP_FORCE_DARK, (front.forceDark && light == null).toString())
            if (!worker.isShutdown) worker.execute { darken(pkg, layer) } // Slower, so the app need not wait
            return true
        }

        /**
         * The calls above come before an app is seen, but not for one that is opened from the recent apps. For those there are the
         * changes in the list of tasks, which can be about a moment that has passed. So this looks at what is in front now.
         */
        private val tasks = object : TaskStackListener() {
            override fun onTaskStackChanged() = checkFront()
            override fun onTaskMovedToFront(task: ActivityManager.RunningTaskInfo?) = checkFront()
        }
        private var hearsTasks = false
        @Volatile private var calledAt = 0L
        private var check: Future<*>? = null // Only touched by the worker

        private fun checkFront() { if (!worker.isShutdown) runCatching { worker.execute(::compareFront) } }

        private fun compareFront() {
            check?.cancel(false)
            val now = runCatching { frontApp() }.onFailure { Log.w("Umbra", "front", it) }.getOrNull() ?: return
            if (now == front) return
            val wait = calledAt + OPENING_MS - SystemClock.uptimeMillis()
            // The app that was announced may not be there yet
            if (wait > 0) check = worker.schedule(::compareFront, wait, TimeUnit.MILLISECONDS) else prepareFor(now)
        }

        private fun hearTasks(on: Boolean) {
            if (hearsTasks == on) return
            runCatching {
                Class.forName(if (Build.VERSION.SDK_INT >= 29) "android.app.IActivityTaskManager" else "android.app.IActivityManager")
                    .getMethod(if (on) "registerTaskStackListener" else "unregisterTaskStackListener", Class.forName("android.app.ITaskStackListener"))
                    .invoke(taskManager(), tasks)
                hearsTasks = on
            }.onFailure { Log.w("Umbra", "tasks", it) }
        }

        private fun darken(pkg: String, wanted: Layer) {
            front = pkg
            val layer = if (Build.VERSION.SDK_INT < 29 || isNight()) wanted else Layer.NONE // Someone may have it on a schedule
            if (Build.VERSION.SDK_INT >= 31) checkBar(pkg, layer)
            val redraw = if (broken || layer == Layer.NONE) null else redraw
            if (redraw != null) { change(false); shown = true; redraw.show(pkg, layer) } else {
                if (!broken) hideRedraw()
                change(layer == Layer.CHOSEN || layer == Layer.KNOWN)
            }
        }

        private var front: String? = null // Only touched by the worker
        private val darkBars = HashSet<String>()
        private val barChecks = ArrayList<Future<*>>()

        /** Where the system may have darkened the app, the icons above it can be black on black. That has to be measured. */
        private fun checkBar(pkg: String, layer: Layer) {
            val unsure = layer == Layer.NONE && pkg in rules.unsure && isNight()
            lightBar(layer == Layer.START || unsure && pkg in darkBars)
            barChecks.forEach { it.cancel(false) }
            barChecks.clear()
            if (unsure && pkg !in darkBars) BAR_CHECKS_MS.mapTo(barChecks) { worker.schedule({ runCatching { measureBar(pkg) } }, it, TimeUnit.MILLISECONDS) }
        }

        private fun measureBar(pkg: String) {
            if (front != pkg || pkg in darkBars) return
            val regions = run("dumpsys", "window", "displays").substringAfter("mLastStatusBarAppearanceRegions=", "").substringBefore("mLast")
            if ("LIGHT_STATUS_BARS" !in regions) return // It does not ask for black icons
            redraw?.peek { rows, density ->
                val dark = rows.darkness(Box(0, 0, rows.width, (24 * density).toInt())) > .95f
                if (dark && !worker.isShutdown) worker.execute { darkBars += pkg; if (front == pkg) lightBar(true) }
            }
        }

        private var shown = false
        private fun hideRedraw() { if (shown) made?.hide(); shown = false }

        /** Leaves the setting alone until a chosen app opens, as some people use inversion for accessibility. */
        private fun change(invert: Boolean) {
            if (invert == inverted) return
            runCatching { putSetting(userId, "secure", INVERSION, if (invert) "1" else "0") }.onSuccess { inverted = invert }
        }

        override fun activityStarting(intent: Intent?, pkg: String?) = prepareFor(pkg)
        override fun activityResuming(pkg: String?) = prepareFor(pkg)

        // Everything below is the system's normal behaviour
        override fun appCrashed(processName: String?, pid: Int, shortMsg: String?, longMsg: String?, timeMillis: Long, stackTrace: String?) = true
        override fun appEarlyNotResponding(processName: String?, pid: Int, annotation: String?) = 0
        override fun appNotResponding(processName: String?, pid: Int, processStats: String?) = 0
        override fun systemNotResponding(msg: String?) = -1

        fun start() {
            register(this)
            hearTasks(true)
            if (rules.run { chosen.isNotEmpty() || light.isNotEmpty() || watch.isNotEmpty() || start.isNotEmpty() || unsure.isNotEmpty() }) worker.execute { redraw } // Ready before the first app
            checkFront() // Something may be open already
        }

        fun stop() {
            register(null)
            hearTasks(false)
            lightBar(false)
            worker.execute { barChecks.forEach { it.cancel(false) }; made?.close(); change(false) }
            worker.shutdown()
            worker.awaitTermination(3, TimeUnit.SECONDS)
        }

        private fun register(controller: IActivityController?) {
            val manager = activityManager()
            Class.forName("android.app.IActivityManager")
                .getMethod("setActivityController", IActivityController::class.java, Boolean::class.javaPrimitiveType)
                .invoke(manager, controller, false)
        }
    }

    companion object {
        const val KEY_BACKEND = "backend"
        const val KEY_MASTER = "master"
        const val KEY_ALWAYS = "always"
        const val KEY_NEVER = "never"
        const val KEY_LIGHT = "light"
        const val KEY_OWN = "own"

        private val BAR_CHECKS_MS = longArrayOf(1200, 3000, 7000) // Many apps show a start screen first
        private const val OPENING_MS = 400L
        private const val PROP_FORCE_DARK = "debug.hwui.force_dark"
        private const val INVERSION = "accessibility_display_inversion_enabled"
        private const val FORCE_INVERT = "accessibility_force_invert_color_enabled"
        private const val LIST_ENABLE = "accessibility_force_invert_color_override_packages_to_enable"
        private const val LIST_DISABLE = "accessibility_force_invert_color_override_packages_to_disable"

        private fun activityManager(): Any =
            if (Build.VERSION.SDK_INT >= 26) Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!
            else Class.forName("android.app.ActivityManagerNative").getMethod("getDefault").invoke(null)!!

        private fun taskManager(): Any = if (Build.VERSION.SDK_INT >= 29) Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!! else activityManager()

        private fun frontApp(): String? {
            val type = Class.forName(if (Build.VERSION.SDK_INT >= 29) "android.app.IActivityTaskManager" else "android.app.IActivityManager")
            val get = type.methods.first { it.name == "getTasks" }
            // How many, and then, depending on the version: flags, a filter, whether to add more, any display
            val more = get.parameterTypes.drop(1).map<Class<*>, Any> { if (it == Boolean::class.javaPrimitiveType) false else if (Build.VERSION.SDK_INT >= 29) -1 else 0 }
            return ((get.invoke(taskManager(), 1, *more.toTypedArray()) as List<*>).firstOrNull() as? ActivityManager.RunningTaskInfo)?.topActivity?.packageName
        }

        private fun isNight() = runCatching {
            val now = Class.forName("android.app.IActivityManager").getMethod("getConfiguration").invoke(activityManager()) as Configuration
            now.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }.onFailure { Log.w("Umbra", "night", it) }.getOrDefault(true)

        private fun detectBackend(): Int {
            val manager = Class.forName("android.app.UiModeManager")
            fun has(name: String) = manager.declaredMethods.any { it.name == name }
            return when {
                Build.VERSION.SDK_INT < 29 -> Backend.INVERT_ONLY
                has("getForceInvertOverrideState") && forceInvertFlag() -> Backend.PER_APP
                else -> Backend.LEGACY
            }
        }

        /** The framework carries the code before the feature is switched on, so its flag decides. */
        private fun forceInvertFlag() = listOf(
            "com.android.internal.hidden_from_bootclasspath.android.view.accessibility.Flags",
            "android.view.accessibility.Flags",
        ).any { name ->
            runCatching { Class.forName(name).getMethod("forceInvertColor").invoke(null) as Boolean }.getOrDefault(false)
        }

        private val props by lazy { Class.forName("android.os.SystemProperties") }
        private fun setProp(key: String, value: String) {
            props.getMethod("set", String::class.java, String::class.java).invoke(null, key, value)
        }

        private fun getSetting(userId: Int, table: String, key: String) =
            run("settings", "--user", userId.toString(), "get", table, key).takeUnless { it == "null" }

        private fun putSetting(userId: Int, table: String, key: String, value: String) {
            run("settings", "--user", userId.toString(), "put", table, key, value)
        }

        /** Whether the app has a window that may not be copied. */
        private fun isSecure(pkg: String) = run("dumpsys", "window", "windows").split("\n  Window #")
            .any { window -> window.substringBefore('\n').contains(" $pkg/") && window.lineSequence().any { it.trim().startsWith("fl=") && " SECURE" in it.replace('=', ' ') } }

        /** Arguments go to the program as they are: no shell reads them. */
        private fun run(vararg command: String): String {
            val process = ProcessBuilder(*command).redirectErrorStream(true).start()
            process.outputStream.close()
            val output = process.inputStream.bufferedReader().readText().trim()
            val code = process.waitFor()
            check(code == 0) { "${command.first()} failed ($code): ${output.take(300)}" }
            return output
        }
    }
}
