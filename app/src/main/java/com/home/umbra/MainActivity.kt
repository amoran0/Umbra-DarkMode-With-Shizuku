package com.home.umbra

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val state by umbra.state.collectAsState()
            UmbraTheme {
                HomeScreen(
                    state = state,
                    actions = Actions(
                        setMaster = { umbra.setMaster(it) },
                        setMode = { pkg, mode -> umbra.setMode(pkg, mode) },
                        setNight = { umbra.setNight(true) },
                        open = { umbra.open(it) },
                        restart = { umbra.restart(it) },
                        fixShizuku = ::fixShizuku,
                        clearError = { umbra.clearError() },
                    ),
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        Link.refresh()
        umbra.sync() // The system's own screen may have changed something
        umbra.rescan()
    }

    private fun fixShizuku(link: LinkState) {
        val app = packageManager.getLaunchIntentForPackage(Link.SHIZUKU)
        when {
            link == LinkState.NotInstalled -> startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")))
            link == LinkState.NoPermission && !Link.permissionBlocked() -> Link.requestPermission()
            app != null -> startActivity(app)
        }
    }
}
