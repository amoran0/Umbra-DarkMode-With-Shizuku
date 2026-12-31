package com.home.umbra

import android.os.Build

/** How this Android version can force dark mode. */
object Backend {
    const val INVERT_ONLY = 0 // Android 7 to 9: nothing but inverting the screen
    const val LEGACY = 1 // Android 10 and later: one device-wide property, switched as apps come to the front
    const val PER_APP = 2 // Android 17: the system's expanded dark theme, with a list of apps for each choice
}

enum class Mode(val id: Int) {
    AUTO(0), // Darken the app if it has no dark theme
    ALWAYS(1), // Darken it even if it refuses. Only the system's own lists can do this
    NEVER(2),
    INVERT(3); // Change the colours while the app is in front, whatever the app wants. See [REDRAWS]

    companion object {
        fun availableOn(backend: Int) = when (backend) {
            Backend.INVERT_ONLY -> listOf(AUTO, INVERT)
            Backend.LEGACY -> listOf(AUTO, NEVER, INVERT)
            else -> listOf(AUTO, ALWAYS, NEVER, INVERT)
        }
    }
}

/** From Android 10 an inverted app is drawn again with its photos as they are. Before, the whole screen is inverted. */
val REDRAWS = Build.VERSION.SDK_INT >= 29

/** What the app's own resources say about dark mode. */
enum class DarkSupport { NONE, OWN, UNKNOWN }

/**
 * @property refuses the app is built with a toolkit that tells the system not to darken it. Only Android 17 can overrule that
 * @property pictures games, players, cameras and the like, where light is not a missing dark theme
 */
data class AppEntry(val pkg: String, val label: String, val support: DarkSupport, val refuses: Boolean, val pictures: Boolean = false)

/** The comma-separated package lists that the system keeps in its settings. */
object PackageCsv {
    private val name = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)*")

    fun isPackage(text: String) = name.matches(text)
    fun parse(csv: String?): Set<String> = csv.orEmpty().split(',').map(String::trim).filter(::isPackage).toSet()
    fun format(packages: Set<String>) = packages.sorted().joinToString(",")
}

/** What the phone should do while one app is in front. */
data class Front(val forceDark: Boolean, val layer: Layer)

enum class Layer {
    NONE,
    START, // The system darkens it, but not the plain screen that it starts with
    WATCH, // Look whether the app stays light, and darken it if so
    KNOWN, // It stays light, unless it turns out to have a dark mode of its own
    CHOSEN, // By the user, whatever the app looks like
}

/**
 * @property leave apps that have a dark mode of their own, or that the user wants to keep as they are
 * @property light apps that are known to stay light
 * @property unsure apps where only the system knows whether it darkens them
 */
data class FrontRules(
    val legacy: Boolean = false, val leave: Set<String> = emptySet(), val chosen: Set<String> = emptySet(),
    val light: Set<String> = emptySet(), val watch: Set<String> = emptySet(), val start: Set<String> = emptySet(),
    val unsure: Set<String> = emptySet(),
) {
    /** The front app only has to be followed when it makes a difference. */
    val needsWatcher get() = chosen.isNotEmpty() || light.isNotEmpty() || watch.isNotEmpty() || start.isNotEmpty() || unsure.isNotEmpty() || legacy && leave.isNotEmpty()

    fun forApp(pkg: String): Front {
        val layer = when (pkg) {
            in chosen -> Layer.CHOSEN
            in leave -> Layer.NONE
            in light -> Layer.KNOWN
            in watch -> Layer.WATCH
            in start -> Layer.START
            else -> Layer.NONE
        }
        return Front(legacy && pkg !in leave && layer != Layer.KNOWN && layer != Layer.CHOSEN, layer)
    }
}
