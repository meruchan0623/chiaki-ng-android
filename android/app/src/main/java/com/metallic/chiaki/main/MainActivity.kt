// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.main

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModelProvider
import com.metallic.chiaki.common.DisplayHost
import com.metallic.chiaki.common.ManualDisplayHost
import com.metallic.chiaki.common.Preferences
import com.metallic.chiaki.common.ext.viewModelFactory
import com.metallic.chiaki.common.getDatabase
import com.metallic.chiaki.lib.ConnectInfo
import com.metallic.chiaki.manualconsole.EditManualConsoleActivity
import com.metallic.chiaki.regist.RegistActivity
import com.metallic.chiaki.runtime.RuntimeControlServer
import com.metallic.chiaki.settings.SettingsActivity
import com.metallic.chiaki.stream.StreamActivity
import com.metallic.chiaki.ui.main.MainScreen
import com.metallic.chiaki.ui.theme.ChiakiTheme

class MainActivity : AppCompatActivity() {

    private lateinit var viewModel: MainViewModel
    private var hostsState by mutableStateOf<List<DisplayHost>>(emptyList())
    private var discoveryActiveState by mutableStateOf(false)
    private var controlServer: RuntimeControlServer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        viewModel = ViewModelProvider(
            this,
            viewModelFactory { MainViewModel(getDatabase(this), Preferences(this)) }
        )[MainViewModel::class.java]

        viewModel.displayHosts.observe(this) { hosts ->
            hostsState = hosts ?: emptyList()
        }
        viewModel.discoveryActive.observe(this) { active ->
            discoveryActiveState = active ?: false
        }

        setContent {
            ChiakiTheme {
                MainScreen(
                    hosts = hostsState,
                    discoveryActive = discoveryActiveState,
                    onToggleDiscovery = {
                        viewModel.discoveryManager.active = !viewModel.discoveryManager.active
                    },
                    onOpenSettings = {
                        startActivity(Intent(this, SettingsActivity::class.java))
                    },
                    onAddManual = {
                        startActivity(Intent(this, EditManualConsoleActivity::class.java))
                    },
                    onRegisterConsole = {
                        startActivity(Intent(this, RegistActivity::class.java))
                    },
                    onConnectHost = { host -> hostTriggered(host) },
                    onWakeHost = { host -> wakeupHost(host) },
                    onEditHost = { host -> editHost(host) },
                    onDeleteHost = { host -> viewModel.deleteManualHost(host.manualHost) }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.discoveryManager.resume()
        if (controlServer == null) {
            controlServer = RuntimeControlServer { req ->
                when (req["action"] as? String) {
                    "ping" -> RuntimeControlServer.success(mapOf("pong" to true))
                    "list_hosts" -> RuntimeControlServer.success(
                        mapOf("hosts" to hostsState.map { it.host })
                    )
                    "toggle_discovery" -> {
                        val next = !viewModel.discoveryManager.active
                        viewModel.discoveryManager.active = next
                        RuntimeControlServer.success(mapOf("discovery_active" to next))
                    }
                    else -> RuntimeControlServer.failure("unknown action")
                }
            }.also { server ->
                runCatching { server.start("chiaki_runtime_control") }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        viewModel.discoveryManager.pause()
        controlServer?.close()
        controlServer = null
    }

    override fun onDestroy() {
        super.onDestroy()
        controlServer?.close()
        controlServer = null
    }

    private fun hostTriggered(host: DisplayHost) {
        val registeredHost = host.registeredHost
        if (registeredHost == null) {
            Intent(this, RegistActivity::class.java).also {
                it.putExtra(RegistActivity.EXTRA_HOST, host.host)
                if (host is ManualDisplayHost) {
                    it.putExtra(RegistActivity.EXTRA_ASSIGN_MANUAL_HOST_ID, host.manualHost.id)
                }
                startActivity(it)
            }
            return
        }

        val preferences = viewModel.preferences
        val connectInfo = ConnectInfo(
            ps5 = host.isPS5,
            host = host.host,
            registKey = registeredHost.rpRegistKey,
            morning = registeredHost.rpKey,
            videoProfile = preferences.videoProfile
        )
        Intent(this, StreamActivity::class.java).also {
            it.putExtra(StreamActivity.EXTRA_CONNECT_INFO, connectInfo)
            startActivity(it)
        }
    }

    private fun wakeupHost(host: DisplayHost) {
        val registeredHost = host.registeredHost ?: return
        viewModel.discoveryManager.sendWakeup(host.host, registeredHost.rpRegistKey, host.isPS5)
    }

    private fun editHost(host: ManualDisplayHost) {
        Intent(this, EditManualConsoleActivity::class.java).also {
            it.putExtra(EditManualConsoleActivity.EXTRA_MANUAL_HOST_ID, host.manualHost.id)
            startActivity(it)
        }
    }
}
