// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.ui.regist

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.metallic.chiaki.common.ProfileManager
import com.metallic.chiaki.remote.NativeHolepunchPsnBackend
import com.metallic.chiaki.remote.PsnOAuthClient
import com.metallic.chiaki.remote.PsnRemoteController
import com.metallic.chiaki.ui.components.PsIconAction
import com.metallic.chiaki.ui.components.PsPrimaryButton
import com.metallic.chiaki.ui.components.PsSecondaryButton
import com.metallic.chiaki.ui.icons.PsIcons
import com.metallic.chiaki.ui.theme.ChiakiTheme
import com.metallic.chiaki.ui.theme.ObsidianColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PsnWebLoginActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PSN_ACCOUNT_ID = "psn_account_id"
        private const val FIRST_PAINT_TIMEOUT_MS = 15_000L
    }

    private var statusText by mutableStateOf("正在加载 PlayStation 登录页面…")
    private var isExchanging by mutableStateOf(false)
    private var errorMessage by mutableStateOf<String?>(null)
    private var loadProgress by mutableIntStateOf(0)
    private var hasCommittedPage by mutableStateOf(false)
    private var loadAttempt by mutableIntStateOf(0)
    private var showBrowserFallbackDialog by mutableStateOf(false)
    private var pageErrorTitle by mutableStateOf<String?>(null)
    private var pageErrorDetail by mutableStateOf<String?>(null)
    private var codeHandled = false
    private var webViewRef: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        setContent {
            ChiakiTheme {
                LaunchedEffect(loadAttempt) {
                    delay(FIRST_PAINT_TIMEOUT_MS)
                    if (!hasCommittedPage && !codeHandled && pageErrorTitle == null) {
                        pageErrorTitle = "加载 PlayStation 登录页超时"
                        pageErrorDetail = "请检查网络/代理环境，或点击下方使用系统浏览器登录"
                    }
                }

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
                            PsIconAction(
                                icon = PsIcons.Back,
                                contentDescription = "返回",
                                onClick = { finish() }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "登录 PSN 账户",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = ObsidianColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = errorMessage ?: statusText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (errorMessage != null) ObsidianColors.Error else ObsidianColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            PsSecondaryButton(
                                text = "浏览器登录",
                                onClick = { showBrowserFallbackDialog = true }
                            )
                        }
                    }

                    if (loadProgress in 1..99) {
                        LinearProgressIndicator(
                            progress = { loadProgress / 100f },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp),
                            color = ObsidianColors.FocusRing,
                            trackColor = ObsidianColors.SurfaceVariant
                        )
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                    setBackgroundColor(Color.parseColor("#0B1020"))
                                    val webView = this
                                    CookieManager.getInstance().apply {
                                        setAcceptCookie(true)
                                        setAcceptThirdPartyCookies(webView, true)
                                    }
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.databaseEnabled = true
                                    settings.useWideViewPort = true
                                    settings.loadWithOverviewMode = true
                                    settings.javaScriptCanOpenWindowsAutomatically = true
                                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                    settings.userAgentString = settings.userAgentString
                                        .replace("; wv", "")
                                        .replace(Regex("Version/\\S+\\s*"), "")

                                    webChromeClient = object : WebChromeClient() {
                                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                            super.onProgressChanged(view, newProgress)
                                            loadProgress = newProgress
                                            if (newProgress >= 35) {
                                                hasCommittedPage = true
                                            }
                                        }

                                        override fun onReceivedTitle(view: WebView?, title: String?) {
                                            super.onReceivedTitle(view, title)
                                            if (!title.isNullOrBlank() &&
                                                !title.startsWith("http", ignoreCase = true) &&
                                                !isExchanging &&
                                                errorMessage == null &&
                                                pageErrorTitle == null &&
                                                loadProgress < 100
                                            ) {
                                                statusText = title
                                            }
                                        }
                                    }

                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                            val url = request?.url?.toString() ?: return false
                                            return shouldOverrideNavigationUrl(url)
                                        }

                                        @Deprecated("Deprecated in Java")
                                        override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                                            return url != null && shouldOverrideNavigationUrl(url)
                                        }

                                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                            super.onPageStarted(view, url, favicon)
                                            if (url != null && handleUrlIfRedirect(url)) return
                                            pageErrorTitle = null
                                            pageErrorDetail = null
                                            statusText = "请完成索尼账号登录验证…"
                                        }

                                        override fun onPageCommitVisible(view: WebView?, url: String?) {
                                            super.onPageCommitVisible(view, url)
                                            hasCommittedPage = true
                                        }

                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            super.onPageFinished(view, url)
                                            if (!isExchanging && errorMessage == null && pageErrorTitle == null) {
                                                statusText = "登录后将自动提取 8 字节 Account ID"
                                            }
                                        }

                                        override fun onReceivedError(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                            error: WebResourceError?
                                        ) {
                                            super.onReceivedError(view, request, error)
                                            if (request?.isForMainFrame == true && !codeHandled) {
                                                pageErrorTitle = "页面加载失败 (${error?.errorCode})"
                                                pageErrorDetail = error?.description?.toString()
                                            }
                                        }

                                        override fun onReceivedHttpError(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                            errorResponse: WebResourceResponse?
                                        ) {
                                            super.onReceivedHttpError(view, request, errorResponse)
                                            if (request?.isForMainFrame == true &&
                                                errorResponse != null &&
                                                errorResponse.statusCode >= 400 &&
                                                !codeHandled &&
                                                request.url?.toString()?.startsWith(PsnOAuthClient.REDIRECT_URI) != true
                                            ) {
                                                pageErrorTitle = "服务器返回 HTTP ${errorResponse.statusCode}"
                                                pageErrorDetail = errorResponse.reasonPhrase
                                            }
                                        }

                                        override fun onReceivedSslError(
                                            view: WebView?,
                                            handler: SslErrorHandler?,
                                            error: SslError?
                                        ) {
                                            handler?.cancel()
                                            pageErrorTitle = "SSL 证书校验失败"
                                            pageErrorDetail = "请检查网络代理或系统时间后重试"
                                        }

                                        override fun onRenderProcessGone(
                                            view: WebView?,
                                            detail: RenderProcessGoneDetail?
                                        ): Boolean {
                                            pageErrorTitle = "网页渲染进程异常退出"
                                            pageErrorDetail = "请点击重试或改用系统浏览器登录"
                                            return true
                                        }
                                    }

                                    webViewRef = this
                                    loadUrl(PsnOAuthClient.buildLoginUrl())
                                }
                            }
                        )

                        if (pageErrorTitle != null && !isExchanging) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(ObsidianColors.Background.copy(alpha = 0.92f))
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Surface(
                                    color = ObsidianColors.SurfaceElevated,
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .widthIn(max = 460.dp)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(20.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Text(
                                            text = pageErrorTitle!!,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = ObsidianColors.TextPrimary
                                        )
                                        if (!pageErrorDetail.isNullOrBlank()) {
                                            Text(
                                                text = pageErrorDetail!!,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = ObsidianColors.TextSecondary
                                            )
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            PsPrimaryButton(
                                                text = "重试加载",
                                                onClick = { retryWebViewLoad() },
                                                modifier = Modifier.weight(1f)
                                            )
                                            PsSecondaryButton(
                                                text = "系统浏览器登录",
                                                onClick = { showBrowserFallbackDialog = true },
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (isExchanging) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(ObsidianColors.Background.copy(alpha = 0.85f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    CircularProgressIndicator(color = ObsidianColors.FocusRing)
                                    Text(
                                        text = "正在自动提取 PSN Account ID…",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = ObsidianColors.TextPrimary
                                    )
                                }
                            }
                        }
                    }
                }

                if (showBrowserFallbackDialog) {
                    var pastedUrl by remember { mutableStateOf("") }
                    var validationError by remember { mutableStateOf<String?>(null) }

                    AlertDialog(
                        onDismissRequest = { showBrowserFallbackDialog = false },
                        containerColor = ObsidianColors.SurfaceElevated,
                        title = {
                            Text("系统浏览器登录", color = ObsidianColors.TextPrimary)
                        },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(
                                    text = "若内置网页无法加载，请在系统浏览器中完成索尼账号登录，再复制跳转后的回调链接（${PsnOAuthClient.REDIRECT_URI}?code=...）并粘贴到下方。",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = ObsidianColors.TextSecondary
                                )
                                PsSecondaryButton(
                                    text = "在系统浏览器中打开",
                                    onClick = {
                                        if (!openSystemBrowser()) {
                                            validationError = "未找到可用的系统浏览器，请手动复制链接打开"
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = pastedUrl,
                                    onValueChange = {
                                        pastedUrl = it
                                        validationError = null
                                    },
                                    label = { Text("回调链接") },
                                    placeholder = { Text("https://remoteplay.dl.playstation.net/remoteplay/redirect?code=...") },
                                    isError = validationError != null,
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (validationError != null) {
                                    Text(
                                        text = validationError!!,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ObsidianColors.Error
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                val code = PsnOAuthClient.extractAuthorizationCode(pastedUrl)
                                if (code == null) {
                                    validationError = "未检测到有效的授权 code，请检查粘贴的回调链接"
                                } else if (!handleUrlIfRedirect(pastedUrl)) {
                                    validationError = "回调链接必须以 ${PsnOAuthClient.REDIRECT_URI} 开头"
                                } else {
                                    showBrowserFallbackDialog = false
                                }
                            }) {
                                Text("确认", color = ObsidianColors.FocusRing)
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showBrowserFallbackDialog = false }) {
                                Text("取消", color = ObsidianColors.TextSecondary)
                            }
                        }
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        webViewRef?.let { webView ->
            webView.stopLoading()
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        }
        webViewRef = null
        super.onDestroy()
    }

    private fun shouldOverrideNavigationUrl(url: String): Boolean {
        if (handleUrlIfRedirect(url)) return true
        val scheme = runCatching { Uri.parse(url).scheme?.lowercase() }.getOrNull()
        if (scheme != null && scheme != "http" && scheme != "https") {
            return false
        }
        return false
    }

    private fun retryWebViewLoad() {
        pageErrorTitle = null
        pageErrorDetail = null
        errorMessage = null
        hasCommittedPage = false
        loadProgress = 0
        loadAttempt += 1
        webViewRef?.loadUrl(PsnOAuthClient.buildLoginUrl())
    }

    private fun openSystemBrowser(): Boolean {
        return runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PsnOAuthClient.buildLoginUrl())))
        }.isSuccess
    }

    private fun handleUrlIfRedirect(url: String): Boolean {
        val normalizedUrl = url.trim()
        if (codeHandled) return true
        if (!normalizedUrl.startsWith(PsnOAuthClient.REDIRECT_URI)) return false
        val code = PsnOAuthClient.extractAuthorizationCode(normalizedUrl) ?: return false
        codeHandled = true
        isExchanging = true
        errorMessage = null
        pageErrorTitle = null
        pageErrorDetail = null

        lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val profileManager = ProfileManager.create(applicationContext)
                val controller = PsnRemoteController(
                    oauthClient = PsnOAuthClient(),
                    profileManager = profileManager,
                    backend = NativeHolepunchPsnBackend(),
                    caCacheDir = cacheDir
                )
                controller.loginWithAuthorizationCode(code)
                profileManager.getProfileSettings().psnAccountId
                    ?: throw IllegalStateException("未获取到 psnAccountId")
            }
            withContext(Dispatchers.Main) {
                isExchanging = false
                result.fold(
                    onSuccess = { accountId ->
                        setResult(RESULT_OK, Intent().putExtra(EXTRA_PSN_ACCOUNT_ID, accountId))
                        finish()
                    },
                    onFailure = { err ->
                        codeHandled = false
                        errorMessage = "提取失败：${err.message ?: "请重试"}"
                    }
                )
            }
        }
        return true
    }
}
