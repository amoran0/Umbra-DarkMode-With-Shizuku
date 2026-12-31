package com.home.umbra

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import rikka.shizuku.Shizuku

sealed interface LinkState {
    data object NotInstalled : LinkState
    data object NotRunning : LinkState
    data object NoPermission : LinkState
    data object Connecting : LinkState
    data class Ready(val service: IDarkService) : LinkState
}

/** The connection to Shizuku and, through it, to [DarkService]. */
object Link {
    const val SHIZUKU = "moe.shizuku.privileged.api"

    private lateinit var context: Context
    private val mutable = MutableStateFlow<LinkState>(LinkState.Connecting)
    val state: StateFlow<LinkState> = mutable

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder?) {
            if (binder != null && binder.pingBinder()) mutable.value = LinkState.Ready(IDarkService.Stub.asInterface(binder))
        }

        override fun onServiceDisconnected(name: ComponentName) {
            mutable.value = LinkState.Connecting
            refresh()
        }
    }

    private val args by lazy {
        Shizuku.UserServiceArgs(ComponentName(context.packageName, DarkService::class.java.name))
            .processNameSuffix("dark")
            .debuggable(BuildConfig.DEBUG)
            .version(installedAt()) // Shizuku replaces a running service only when this changes, so every update does
            .daemon(true) // It has to keep watching which app opens after this app is closed
    }

    fun init(context: Context) {
        this.context = context.applicationContext
        Shizuku.addBinderReceivedListenerSticky { refresh() }
        Shizuku.addBinderDeadListener { refresh() }
        Shizuku.addRequestPermissionResultListener { _, _ -> refresh() }
        refresh()
    }

    fun refresh() {
        val current = mutable.value
        if (current is LinkState.Ready && current.service.asBinder().pingBinder() && Shizuku.pingBinder()) return
        mutable.value = if (!Shizuku.pingBinder()) stopped() else runCatching {
            when {
                Shizuku.isPreV11() -> LinkState.NotRunning
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> LinkState.NoPermission
                else -> LinkState.Connecting.also { Shizuku.bindUserService(args, connection) }
            }
        }.getOrElse { stopped() } // Shizuku can go away at any moment. A listener tells when it is back
    }

    private fun stopped() = if (installed()) LinkState.NotRunning else LinkState.NotInstalled

    fun requestPermission() {
        runCatching { Shizuku.requestPermission(1) }.onFailure { refresh() }
    }

    /** True when the user refused for good, so that only Shizuku's own screen can change it. */
    fun permissionBlocked() = runCatching { Shizuku.shouldShowRequestPermissionRationale() }.getOrDefault(false)

    private fun installedAt() = (context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime / 1000).toInt()

    private fun installed() = runCatching { context.packageManager.getPackageInfo(SHIZUKU, 0) }.isSuccess
}
