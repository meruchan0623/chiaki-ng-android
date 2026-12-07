// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.manualconsole

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import com.metallic.chiaki.common.RegisteredHost
import com.metallic.chiaki.common.ext.viewModelFactory
import com.metallic.chiaki.common.getDatabase
import com.metallic.chiaki.ui.components.PsIconAction
import com.metallic.chiaki.ui.components.PsPrimaryButton
import com.metallic.chiaki.ui.icons.PsIcons
import com.metallic.chiaki.ui.theme.ChiakiTheme
import com.metallic.chiaki.ui.theme.ObsidianColors

class EditManualConsoleActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_MANUAL_HOST_ID = "manual_host_id"
    }

    private lateinit var viewModel: EditManualConsoleViewModel
    private var hostInput by mutableStateOf("")
    private var registeredHosts by mutableStateOf<List<RegisteredHost>>(emptyList())
    private var selectedRegistered by mutableStateOf<RegisteredHost?>(null)
    private var hostError by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        val manualId = if (intent.hasExtra(EXTRA_MANUAL_HOST_ID)) {
            intent.getLongExtra(EXTRA_MANUAL_HOST_ID, 0L)
        } else null

        viewModel = ViewModelProvider(
            this,
            viewModelFactory { EditManualConsoleViewModel(getDatabase(this), manualId) }
        )[EditManualConsoleViewModel::class.java]

        viewModel.existingHost?.observe(this) { existing ->
            if (existing != null && hostInput.isEmpty()) {
                hostInput = existing.host
            }
        }
        viewModel.selectedRegisteredHost.observe(this) { sel ->
            selectedRegistered = sel
        }
        viewModel.registeredHosts.observe(this) { hosts ->
            registeredHosts = hosts?.filterNotNull() ?: emptyList()
        }

        setContent {
            ChiakiTheme {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ObsidianColors.Background)
                        .navigationBarsPadding()
                ) {
                    Surface(color = ObsidianColors.Surface, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            PsIconAction(icon = PsIcons.Back, contentDescription = "返回", onClick = { finish() })
                            Text(
                                text = "手动添加 / 编辑主机",
                                style = MaterialTheme.typography.titleLarge,
                                color = ObsidianColors.TextPrimary
                            )
                        }
                    }

                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            OutlinedTextField(
                                value = hostInput,
                                onValueChange = { hostInput = it; hostError = null },
                                label = { Text("主机 IP 或域名") },
                                placeholder = { Text("例如 192.168.5.100") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            hostError?.let {
                                Text(it, color = ObsidianColors.Error, style = MaterialTheme.typography.bodySmall)
                            }
                        }

                        item {
                            Text(
                                text = "关联已配对凭证（可选）：",
                                style = MaterialTheme.typography.labelLarge,
                                color = ObsidianColors.TextSecondary
                            )
                        }

                        item {
                            val isNone = selectedRegistered == null
                            Surface(
                                color = if (isNone) ObsidianColors.Primary.copy(alpha = 0.24f) else ObsidianColors.SurfaceVariant,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth().clickable {
                                    viewModel.selectedRegisteredHost.value = null
                                }
                            ) {
                                Text(
                                    text = "首次连接时再配对",
                                    color = ObsidianColors.TextPrimary,
                                    modifier = Modifier.padding(14.dp)
                                )
                            }
                        }

                        items(registeredHosts) { host ->
                            val isSelected = selectedRegistered?.id == host.id
                            Surface(
                                color = if (isSelected) ObsidianColors.Primary.copy(alpha = 0.24f) else ObsidianColors.SurfaceVariant,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth().clickable {
                                    viewModel.selectedRegisteredHost.value = host
                                }
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Text(
                                        text = host.serverNickname ?: "PlayStation",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = ObsidianColors.TextPrimary
                                    )
                                    Text(
                                        text = host.serverMac.toString(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ObsidianColors.TextSecondary
                                    )
                                }
                            }
                        }
                    }

                    Surface(color = ObsidianColors.Surface, modifier = Modifier.fillMaxWidth()) {
                        PsPrimaryButton(
                            text = "保存主机",
                            onClick = {
                                val trimmed = hostInput.trim()
                                if (trimmed.isEmpty()) {
                                    hostError = "请输入有效的主机地址"
                                    return@PsPrimaryButton
                                }
                                viewModel.saveHost(trimmed)
                                finish()
                            },
                            modifier = Modifier.fillMaxWidth().padding(20.dp)
                        )
                    }
                }
            }
        }
    }
}
