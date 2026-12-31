package com.home.umbra

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.provider.MediaStore
import java.util.zip.ZipFile

/** Finds the apps that have no dark theme, by reading each app's own theme as if the phone were in dark mode. */
object AppScanner {

    fun scan(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val cameras = pm.queryIntentActivities(Intent(MediaStore.ACTION_IMAGE_CAPTURE), 0).map { it.activityInfo.packageName }
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0)
            .map { it.activityInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != context.packageName }
            .map {
                AppEntry(
                    it.packageName, it.applicationInfo.loadLabel(pm).toString(), darkSupport(context, it.packageName),
                    usesCompose(it.applicationInfo), it.packageName in cameras || showsPictures(it.applicationInfo),
                )
            }
            .sortedBy { it.label.lowercase() }
    }

    private fun darkSupport(context: Context, pkg: String): DarkSupport = runCatching {
        if (Build.VERSION.SDK_INT < 29) return DarkSupport.NONE // Dark themes came with Android 10
        val pm = context.packageManager
        val app = context.createPackageContext(pkg, 0)
        val night = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        })
        val own = pm.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES).activities.orEmpty().filter { it.isOwn(pkg) }
        // Splash screens often have a theme of their own, so the theme that most screens use decides
        val themes = own.map(ActivityInfo::getThemeResource).filter { it != 0 }.groupingBy { it }.eachCount()
        if (themes.isEmpty()) return DarkSupport.UNKNOWN
        val light = themes.entries.sumOf { (theme, count) -> if (night.isLight(theme)) count else 0 }
        if (light * 2 > themes.values.sum()) DarkSupport.NONE else DarkSupport.OWN
    }.getOrDefault(DarkSupport.UNKNOWN)

    /** Jetpack Compose switches forced dark mode off for everything it draws. */
    private fun usesCompose(app: ApplicationInfo) = runCatching {
        ZipFile(app.sourceDir).use { it.getEntry("META-INF/androidx.compose.ui_ui.version") != null }
    }.getOrDefault(false)

    private fun showsPictures(app: ApplicationInfo) = Build.VERSION.SDK_INT >= 26 &&
        app.category in listOf(ApplicationInfo.CATEGORY_GAME, ApplicationInfo.CATEGORY_VIDEO, ApplicationInfo.CATEGORY_IMAGE, ApplicationInfo.CATEGORY_MAPS)

    /** Ads, payment and sign-in libraries bring activities that say nothing about the app itself. */
    private fun ActivityInfo.isOwn(pkg: String) = libraries.none { name.startsWith(it) && !pkg.startsWith(it) }

    private val libraries = listOf("com.google.", "com.facebook.", "com.android.billingclient.", "androidx.", "com.braze.", "com.stripe.")

    private fun Context.isLight(theme: Int): Boolean {
        val values = resources.newTheme().apply { applyStyle(theme, true) }.obtainStyledAttributes(intArrayOf(android.R.attr.isLightTheme))
        return try {
            values.getBoolean(0, true) // The framework also takes a missing value as light
        } finally {
            values.recycle()
        }
    }
}
