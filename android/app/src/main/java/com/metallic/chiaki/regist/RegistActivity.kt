// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.regist

import android.content.Intent
import android.os.Bundle
import android.util.Base64
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.metallic.chiaki.common.AppDatabase
import com.metallic.chiaki.common.MacAddress
import com.metallic.chiaki.common.ProfileManager
import com.metallic.chiaki.common.RegisteredHost
import com.metallic.chiaki.common.ext.viewModelFactory
import com.metallic.chiaki.common.getDatabase
import com.metallic.chiaki.discovery.DiscoveryManager
import com.metallic.chiaki.lib.ChiakiLog
import com.metallic.chiaki.lib.CreateError
import com.metallic.chiaki.lib.DiscoveryHost
import com.metallic.chiaki.lib.Regist
import com.metallic.chiaki.lib.RegistEvent
import com.metallic.chiaki.lib.RegistEventCanceled
import com.metallic.chiaki.lib.RegistEventFailed
import com.metallic.chiaki.lib.RegistEventSuccess
import com.metallic.chiaki.lib.RegistHost
import com.metallic.chiaki.lib.RegistInfo
import com.metallic.chiaki.lib.Target
import com.metallic.chiaki.ui.components.PsIconAction
import com.metallic.chiaki.ui.components.PsPrimaryButton
import com.metallic.chiaki.ui.components.PsSecondaryButton
import com.metallic.chiaki.ui.icons.PsIcons
import com.metallic.chiaki.ui.regist.PsnWebLoginActivity
import com.metallic.chiaki.ui.theme.ChiakiTheme
import com.metallic.chiaki.ui.theme.ObsidianColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class RegistWizardViewModel(
    private val database: AppDatabase,
    appContext: android.content.Context
) : ViewModel() {

    enum class ExecState {
        IDLE, RUNNING, SUCCESS, DUPLICATE, FAILED, CANCELED
    }

    val discoveryManager = DiscoveryManager(appContext).apply { active = true }
    private var regist: Regist? = null
    private val chiakiLog = ChiakiRxLog(ChiakiLog.Level.ALL.value)
    var pendingHost: RegistHost? = null
        private set
    private var assignManualHostId: Long? = null

    var execState by mutableStateOf(ExecState.IDLE)
        private set
    var logSummary by mutableStateOf("")
        private set

    init {
        viewModelScope.launch {
            chiakiLog.logText.collect { text ->
                logSummary = text
            }
        }
    }

    fun startRegist(info: RegistInfo, manualHostId: Long?) {
        regist?.stop()
        regist?.dispose()
        regist = null
        assignManualHostId = manualHostId
        execState = ExecState.RUNNING
        try {
            regist = Regist(info, chiakiLog.log, this::onRegistEvent)
        } catch (e: CreateError) {
            chiakiLog.log.e("Failed to create Regist: ${e.errorCode}")
            execState = ExecState.FAILED
        }
    }

    private fun onRegistEvent(event: RegistEvent) {
        when (event) {
            is RegistEventCanceled -> execState = ExecState.CANCELED
            is RegistEventFailed -> execState = ExecState.FAILED
            is RegistEventSuccess -> {
                pendingHost = event.host
                viewModelScope.launch {
                    val existing = withContext(Dispatchers.IO) {
                        database.registeredHostDao().getByMac(MacAddress(event.host.serverMac))
                    }
                    if (existing != null) {
                        execState = ExecState.DUPLICATE
                    } else {
                        savePendingHost()
                    }
                }
            }
        }
    }

    fun savePendingHost() {
        val host = pendingHost ?: return
        val manualId = assignManualHostId
        viewModelScope.launch(Dispatchers.IO) {
            val dao = database.registeredHostDao()
            val reg = RegisteredHost(host)
            dao.deleteByMac(reg.serverMac)
            val id = dao.insert(reg)
            if (manualId != null) {
                database.manualHostDao().assignRegisteredHost(manualId, id)
            }
            withContext(Dispatchers.Main) {
                execState = ExecState.SUCCESS
            }
        }
    }

    fun stopRegist() {
        regist?.stop()
    }

    override fun onCleared() {
        super.onCleared()
        discoveryManager.dispose()
        regist?.dispose()
    }
}

class RegistActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_HOST = "regist_host"
        const val EXTRA_BROADCAST = "regist_broadcast"
        const val EXTRA_ASSIGN_MANUAL_HOST_ID = "assign_manual_host_id"
    }

    private lateinit var viewModel: RegistWizardViewModel
    private lateinit var profileManager: ProfileManager

    private var stepIndex by mutableIntStateOf(0)
    private var hostAddress by mutableStateOf("255.255.255.255")
    private var broadcastEnabled by mutableStateOf(true)
    private var consoleVersion by mutableStateOf(RegistViewModel.ConsoleVersion.PS5)
    private var psnIdInput by mutableStateOf("")
    private var pinInput by mutableStateOf("")
    private var validationError by mutableStateOf<String?>(null)
    private var discoveredHosts by mutableStateOf<List<DiscoveryHost>>(emptyList())

    private val psnLoginLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val accountId = result.data?.getStringExtra(PsnWebLoginActivity.EXTRA_PSN_ACCOUNT_ID)
            if (!accountId.isNullOrBlank()) {
                psnIdInput = accountId
                validationError = null
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        profileManager = ProfileManager.create(this)
        viewModel = ViewModelProvider(
            this,
            viewModelFactory { RegistWizardViewModel(getDatabase(this), applicationContext) }
        )[RegistWizardViewModel::class.java]

        intent.getStringExtra(EXTRA_HOST)?.takeIf { it.isNotBlank() }?.let {
            hostAddress = it
        }
        broadcastEnabled = intent.getBooleanExtra(EXTRA_BROADCAST, true)
        profileManager.getProfileSettings().psnAccountId?.takeIf { it.isNotBlank() }?.let {
            psnIdInput = it
        }

        lifecycleScope.launch {
            viewModel.discoveryManager.discoveredHosts.collect { list ->
                discoveredHosts = list
            }
        }

        setContent {
            ChiakiTheme {
                RegistWizardScreen(
                    stepIndex = stepIndex,
                    discoveredHosts = discoveredHosts,
                    hostAddress = hostAddress,
                    broadcastEnabled = broadcastEnabled,
                    consoleVersion = consoleVersion,
                    psnIdInput = psnIdInput,
                    pinInput = pinInput,
                    validationError = validationError,
                    execState = viewModel.execState,
                    logSummary = viewModel.logSummary,
                    onBack = {
                        if (stepIndex > 0 && viewModel.execState != RegistWizardViewModel.ExecState.RUNNING) {
                            stepIndex--
                            validationError = null
                        } else {
                            finish()
                        }
                    },
                    onSelectDiscovered = { d ->
                        d.hostAddr?.takeIf { it.isNotBlank() }?.let { hostAddress = it }
                        consoleVersion = if (d.isPS5) {
                            RegistViewModel.ConsoleVersion.PS5
                        } else {
                            RegistViewModel.ConsoleVersion.PS4_GE_8
                        }
                        broadcastEnabled = false
                    },
                    onHostChange = { hostAddress = it; validationError = null },
                    onBroadcastChange = { broadcastEnabled = it },
                    onVersionChange = { consoleVersion = it },
                    onPsnIdChange = { psnIdInput = it; validationError = null },
                    onOpenPsnLogin = {
                        psnLoginLauncher.launch(Intent(this, PsnWebLoginActivity::class.java))
                    },
                    onPinChange = { next ->
                        if (next.length <= 8 && next.all(Char::isDigit)) {
                            pinInput = next
                            validationError = null
                        }
                    },
                    onNextStep = {
                        validationError = null
                        when (stepIndex) {
                            0 -> {
                                if (hostAddress.trim().isEmpty()) {
                                    validationError = "请输入有效的主机 IP 或广播地址"
                                } else {
                                    stepIndex = 1
                                }
                            }
                            1 -> {
                                if (!validatePsnInput()) {
                                    validationError = if (consoleVersion == RegistViewModel.ConsoleVersion.PS4_LT_7) {
                                        "请输入有效的 PSN 在线 ID"
                                    } else {
                                        "请点击上方按钮登录 PSN，或输入合法的 8 字节 Base64 Account ID"
                                    }
                                } else {
                                    stepIndex = 2
                                }
                            }
                            2 -> triggerRegistration()
                        }
                    },
                    onConfirmDuplicate = { viewModel.savePendingHost() },
                    onFinishSuccess = { finish() }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.discoveryManager.resume()
    }

    override fun onStop() {
        super.onStop()
        // Notice: do NOT stop ongoing Regist here so switching apps to read PIN never aborts pairing!
        viewModel.discoveryManager.pause()
    }

    private fun validatePsnInput(): Boolean {
        val raw = psnIdInput.trim()
        if (consoleVersion == RegistViewModel.ConsoleVersion.PS4_LT_7) {
            return raw.isNotEmpty()
        }
        val decoded = runCatching { Base64.decode(raw, Base64.DEFAULT) }.getOrNull() ?: return false
        return decoded.size == RegistInfo.ACCOUNT_ID_SIZE
    }

    private fun triggerRegistration() {
        val cleanHost = hostAddress.trim()
        val cleanPin = pinInput.trim()
        if (cleanPin.length != 8) {
            validationError = "请输入主机上显示的 8 位数字 PIN 码"
            return
        }
        val rawPsn = psnIdInput.trim()
        val psnOnlineId = if (consoleVersion == RegistViewModel.ConsoleVersion.PS4_LT_7) rawPsn else null
        val psnAccountId = if (consoleVersion != RegistViewModel.ConsoleVersion.PS4_LT_7) {
            runCatching { Base64.decode(rawPsn, Base64.DEFAULT) }.getOrNull()
        } else null

        val target = when (consoleVersion) {
            RegistViewModel.ConsoleVersion.PS5 -> Target.PS5_1
            RegistViewModel.ConsoleVersion.PS4_GE_8 -> Target.PS4_10
            RegistViewModel.ConsoleVersion.PS4_GE_7 -> Target.PS4_9
            RegistViewModel.ConsoleVersion.PS4_LT_7 -> Target.PS4_8
        }
        val manualId = if (intent.hasExtra(EXTRA_ASSIGN_MANUAL_HOST_ID)) {
            intent.getLongExtra(EXTRA_ASSIGN_MANUAL_HOST_ID, 0L)
        } else null

        viewModel.startRegist(
            RegistInfo(target, cleanHost, broadcastEnabled, psnOnlineId, psnAccountId, cleanPin.toInt()),
            manualId
        )
    }
}

@Composable
private fun RegistWizardScreen(
    stepIndex: Int,
    discoveredHosts: List<DiscoveryHost>,
    hostAddress: String,
    broadcastEnabled: Boolean,
    consoleVersion: RegistViewModel.ConsoleVersion,
    psnIdInput: String,
    pinInput: String,
    validationError: String?,
    execState: RegistWizardViewModel.ExecState,
    logSummary: String,
    onBack: () -> Unit,
    onSelectDiscovered: (DiscoveryHost) -> Unit,
    onHostChange: (String) -> Unit,
    onBroadcastChange: (Boolean) -> Unit,
    onVersionChange: (RegistViewModel.ConsoleVersion) -> Unit,
    onPsnIdChange: (String) -> Unit,
    onOpenPsnLogin: () -> Unit,
    onPinChange: (String) -> Unit,
    onNextStep: () -> Unit,
    onConfirmDuplicate: () -> Unit,
    onFinishSuccess: () -> Unit
) {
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
                PsIconAction(icon = PsIcons.Back, contentDescription = "返回", onClick = onBack)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "配对 PlayStation 主机",
                        style = MaterialTheme.typography.titleLarge,
                        color = ObsidianColors.TextPrimary
                    )
                    Text(
                        text = "第 ${stepIndex + 1} / 3 步：${
                            when (stepIndex) {
                                0 -> "选择主机"
                                1 -> "PSN 身份"
                                else -> "输入 8 位 PIN"
                            }
                        }",
                        style = MaterialTheme.typography.bodySmall,
                        color = ObsidianColors.FocusRing
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (stepIndex == 0) {
                item {
                    Text(
                        text = "自动发现的局域网主机（点击即选）：",
                        style = MaterialTheme.typography.labelLarge,
                        color = ObsidianColors.TextSecondary
                    )
                }
                if (discoveredHosts.isEmpty()) {
                    item {
                        Surface(
                            color = ObsidianColors.SurfaceVariant,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "正在扫描局域网中的 PS5 / PS4… 请确保主机与手机在同一 Wi-Fi 下，且主机已开机（配对时需亮屏）。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = ObsidianColors.TextSecondary,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }
                } else {
                    discoveredHosts.forEach { d ->
                        item {
                            val selected = d.hostAddr == hostAddress
                            Surface(
                                color = if (selected) ObsidianColors.Primary.copy(alpha = 0.24f) else ObsidianColors.SurfaceVariant,
                                shape = RoundedCornerShape(14.dp),
                                border = if (selected) BorderStroke(1.dp, ObsidianColors.FocusRing) else null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectDiscovered(d) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(
                                            text = d.hostName ?: "PlayStation",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = ObsidianColors.TextPrimary
                                        )
                                        Text(
                                            text = "${d.hostAddr ?: ""} · ${if (d.isPS5) "PS5" else "PS4"}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ObsidianColors.TextSecondary
                                        )
                                    }
                                    Text(
                                        text = if (d.state == DiscoveryHost.State.READY) "在线" else "待机",
                                        color = if (d.state == DiscoveryHost.State.READY) ObsidianColors.Success else ObsidianColors.Warning,
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                            }
                        }
                    }
                }

                item {
                    OutlinedTextField(
                        value = hostAddress,
                        onValueChange = onHostChange,
                        label = { Text("主机 IP 地址（或广播 255.255.255.255）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("使用广播发现配对", color = ObsidianColors.TextPrimary)
                        Switch(checked = broadcastEnabled, onCheckedChange = onBroadcastChange)
                    }
                }

                item {
                    val versions = listOf(
                        RegistViewModel.ConsoleVersion.PS5 to "PS5",
                        RegistViewModel.ConsoleVersion.PS4_GE_8 to "PS4 ≥ 8.0",
                        RegistViewModel.ConsoleVersion.PS4_GE_7 to "PS4 7.0~7.9",
                        RegistViewModel.ConsoleVersion.PS4_LT_7 to "PS4 < 7.0"
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        versions.forEach { (ver, label) ->
                            val sel = ver == consoleVersion
                            Surface(
                                color = if (sel) ObsidianColors.Primary else ObsidianColors.SurfaceVariant,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { onVersionChange(ver) }
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ObsidianColors.TextPrimary,
                                    modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp)
                                )
                            }
                        }
                    }
                }
            } else if (stepIndex == 1) {
                item {
                    Surface(
                        color = ObsidianColors.SurfaceVariant,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "一键获取 PSN Account ID",
                                style = MaterialTheme.typography.titleMedium,
                                color = ObsidianColors.TextPrimary
                            )
                            Text(
                                text = "无需再手动转换 Base64 二进制 ID。登录索尼 PSN 后将自动提取并永久保存至本地配置。",
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianColors.TextSecondary
                            )
                            PsPrimaryButton(
                                text = if (psnIdInput.isBlank()) "登录 PSN 自动获取" else "重新登录 PSN",
                                icon = PsIcons.Cloud,
                                onClick = onOpenPsnLogin,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
                item {
                    OutlinedTextField(
                        value = psnIdInput,
                        onValueChange = onPsnIdChange,
                        label = {
                            Text(
                                if (consoleVersion == RegistViewModel.ConsoleVersion.PS4_LT_7) {
                                    "PSN 在线 ID（用户名）"
                                } else {
                                    "PSN Account ID（8 字节 Base64，可自动填充）"
                                }
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            } else {
                item {
                    Surface(
                        color = ObsidianColors.SurfaceVariant,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = if (consoleVersion.isPS5) {
                                    "在 PS5 上打开：设置 → 系统 → 远程游玩 → 连接设备"
                                } else {
                                    "在 PS4 上打开：设置 → 远程游玩连接设置 → 添加设备"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                color = ObsidianColors.FocusRing
                            )
                            Text(
                                text = "将屏幕上显示的 8 位数字 PIN 码填入下方。切出应用查看 PIN 不会中断当前向导。",
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianColors.TextSecondary
                            )
                        }
                    }
                }
                item {
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = onPinChange,
                        label = { Text("8 位数字 PIN 码") },
                        placeholder = { Text("00000000") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.headlineMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (execState != RegistWizardViewModel.ExecState.IDLE) {
                    item {
                        Surface(
                            color = ObsidianColors.Surface,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                when (execState) {
                                    RegistWizardViewModel.ExecState.RUNNING -> {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            CircularProgressIndicator(
                                                color = ObsidianColors.FocusRing,
                                                modifier = Modifier.height(22.dp)
                                            )
                                            Text("正在与主机配对握手…", color = ObsidianColors.FocusRing)
                                        }
                                    }
                                    RegistWizardViewModel.ExecState.SUCCESS -> {
                                        Text("配对成功！主机已保存至大厅。", color = ObsidianColors.Success, fontWeight = FontWeight.Bold)
                                        PsPrimaryButton(text = "完成并返回大厅", onClick = onFinishSuccess, modifier = Modifier.fillMaxWidth())
                                    }
                                    RegistWizardViewModel.ExecState.FAILED -> {
                                        Text("配对失败，请核对主机 IP、PSN Account ID 与 8 位 PIN 码。", color = ObsidianColors.Error)
                                    }
                                    else -> Unit
                                }
                                if (logSummary.isNotBlank()) {
                                    Text(
                                        text = logSummary.lines().takeLast(6).joinToString("\n"),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = ObsidianColors.TextSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            validationError?.let { err ->
                item {
                    Text(
                        text = err,
                        color = ObsidianColors.Error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }

        Surface(color = ObsidianColors.Surface, modifier = Modifier.fillMaxWidth()) {
            Box(modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                if (execState != RegistWizardViewModel.ExecState.SUCCESS) {
                    PsPrimaryButton(
                        text = when (stepIndex) {
                            0 -> "下一步：PSN 身份"
                            1 -> "下一步：输入 PIN 码"
                            else -> if (execState == RegistWizardViewModel.ExecState.RUNNING) "配对中…" else "开始配对"
                        },
                        enabled = execState != RegistWizardViewModel.ExecState.RUNNING,
                        onClick = onNextStep,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }

    if (execState == RegistWizardViewModel.ExecState.DUPLICATE) {
        AlertDialog(
            onDismissRequest = onFinishSuccess,
            containerColor = ObsidianColors.Surface,
            title = { Text("发现重复主机", color = ObsidianColors.TextPrimary) },
            text = { Text("该主机 MAC 地址已配对过，是否覆盖更新现有凭证？", color = ObsidianColors.TextSecondary) },
            confirmButton = { PsPrimaryButton(text = "覆盖保存", onClick = onConfirmDuplicate) },
            dismissButton = { PsSecondaryButton(text = "取消", onClick = onFinishSuccess) }
        )
    }
}
