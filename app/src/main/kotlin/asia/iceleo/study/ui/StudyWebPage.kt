package asia.iceleo.study.ui

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.net.Uri
import android.view.ContextThemeWrapper
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import asia.iceleo.study.R
import asia.iceleo.study.data.LearningPage
import asia.iceleo.study.data.STUDY_ORIGIN
import asia.iceleo.study.data.StudyPage
import asia.iceleo.study.data.StudySession
import asia.iceleo.study.data.isStudyOrigin
import asia.iceleo.study.data.secureWebUrl
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StudyWebPage(
    page: StudyPage,
    session: StudySession?,
    close: () -> Unit,
    openExternal: (Uri) -> Unit,
    snackbar: SnackbarHostState,
    onSessionEnded: () -> Unit = {},
    onLearningPage: ((LearningPage) -> Unit)? = null,
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(true) }
    var unavailable by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var externalLink by remember { mutableStateOf<Uri?>(null) }
    var fileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val closePage by rememberUpdatedState(close)
    val sessionEnded by rememberUpdatedState(onSessionEnded)
    val openLearningPage by rememberUpdatedState(onLearningPage)
    val scope = rememberCoroutineScope()
    val webTheme = if (LocalStudyDarkTheme.current) R.style.Theme_Zhixue_WebDark
        else R.style.Theme_Zhixue_WebLight
    val selectFile = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val picked = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
            ?.filter { it.scheme == "content" }
            ?.takeIf { it.isNotEmpty() }
            ?.toTypedArray()
        fileCallback?.onReceiveValue(picked)
        fileCallback = null
    }

    val back: () -> Unit = {
        val view = webView
        if (view != null && view.canGoBack()) view.goBack() else closePage()
    }
    BackHandler(onBack = back)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(page.title) },
                navigationIcon = {
                    IconButton(onClick = back) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = { TextButton(onClick = closePage) { Text("关闭") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { insets ->
        Box(Modifier.padding(insets).fillMaxSize().imePadding()) {
            if (!unavailable) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        WebView(ContextThemeWrapper(context, webTheme)).apply {
                            configureStudyWebView()
                            val sharedSession = shareStudySession(session)
                            webViewClient = StudyWebViewClient(
                                onLoading = {
                                    loading = true
                                    failed = false
                                },
                                onReady = { loading = false },
                                onError = {
                                    failed = true
                                    loading = false
                                },
                                onExternal = { uri ->
                                    if (uri != null) externalLink = uri
                                    else scope.launch {
                                        snackbar.showSnackbar("此链接无法在知学中打开。")
                                    }
                                },
                                onLoginPage = { if (sharedSession) sessionEnded() },
                                onLearningPage = onLearningPage?.let {
                                    { target -> openLearningPage?.invoke(target) }
                                },
                                onRendererLost = {
                                    unavailable = true
                                    loading = false
                                },
                            )
                            webChromeClient = object : WebChromeClient() {
                                override fun onShowFileChooser(
                                    view: WebView,
                                    callback: ValueCallback<Array<Uri>>,
                                    params: FileChooserParams,
                                ): Boolean {
                                    val url = view.url?.let(::secureWebUrl) ?: return false
                                    if (!isStudyOrigin(url)) return false
                                    fileCallback?.onReceiveValue(null)
                                    fileCallback = callback
                                    try {
                                        selectFile.launch(params.createIntent())
                                    } catch (_: ActivityNotFoundException) {
                                        fileCallback = null
                                        callback.onReceiveValue(null)
                                        scope.launch { snackbar.showSnackbar("没有可用的文件选择器。") }
                                    }
                                    return true
                                }
                            }
                            webView = this
                            loadUrl(page.url)
                        }
                    },
                    onReset = null,
                    onRelease = { view ->
                        fileCallback?.onReceiveValue(null)
                        fileCallback = null
                        if (webView === view) webView = null
                        view.destroy()
                    },
                )
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (failed || unavailable) {
                Surface(Modifier.fillMaxSize()) {
                    Box(contentAlignment = Alignment.Center) {
                        Column(
                            Modifier.padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text("页面加载失败，请检查网络后重试。")
                            Button(onClick = {
                                failed = false
                                loading = true
                                if (unavailable) unavailable = false
                                else webView?.loadUrl(page.url)
                            }) { Text("重试") }
                        }
                    }
                }
            }
        }
    }

    externalLink?.let { link ->
        AlertDialog(
            onDismissRequest = { externalLink = null },
            title = { Text("打开外部服务") },
            text = { Text(link.host.orEmpty()) },
            confirmButton = {
                TextButton(onClick = {
                    externalLink = null
                    openExternal(link)
                }) { Text("继续") }
            },
            dismissButton = { TextButton(onClick = { externalLink = null }) { Text("取消") } },
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun WebView.configureStudyWebView() {
    WebView.setWebContentsDebuggingEnabled(false)
    settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        setSupportMultipleWindows(false)
    }
    CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
}

private fun WebView.shareStudySession(session: StudySession?): Boolean {
    if (session == null || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
        return false
    }
    WebViewCompat.addDocumentStartJavaScript(this, session.webSessionScript(), setOf(STUDY_ORIGIN))
    return true
}

private class StudyWebViewClient(
    private val onLoading: () -> Unit,
    private val onReady: () -> Unit,
    private val onError: () -> Unit,
    private val onExternal: (Uri?) -> Unit,
    private val onLoginPage: () -> Unit,
    private val onLearningPage: ((LearningPage) -> Unit)?,
    private val onRendererLost: () -> Unit,
) : WebViewClient() {
    private var openedLearningPage = false

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (!request.isForMainFrame) return false
        val url = request.url.toString()
        return handleLearningUrl(url) || handleOutsideUrl(url)
    }

    override fun onPageStarted(view: WebView, url: String, icon: android.graphics.Bitmap?) {
        if (handleLearningUrl(url) || handleOutsideUrl(url)) {
            view.stopLoading()
            onReady()
        } else {
            onLoading()
        }
    }

    override fun onPageFinished(view: WebView, url: String) {
        onReady()
        checkLoginPage(url)
    }

    override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
        if (!handleLearningUrl(url)) checkLoginPage(url)
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError,
    ) {
        if (request.isForMainFrame) onError()
    }

    override fun onReceivedHttpError(
        view: WebView,
        request: WebResourceRequest,
        response: WebResourceResponse,
    ) {
        if (request.isForMainFrame) onError()
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        onRendererLost()
        return true
    }

    private fun handleOutsideUrl(url: String): Boolean {
        val target = secureWebUrl(url)
        if (target != null && isStudyOrigin(target)) return false
        onExternal(target?.let { Uri.parse(it.toASCIIString()) })
        return true
    }

    private fun handleLearningUrl(url: String): Boolean {
        val open = onLearningPage ?: return false
        if (openedLearningPage) return true
        val target = LearningPage.forUrl(url) ?: return false
        openedLearningPage = true
        open(target)
        return true
    }

    private fun checkLoginPage(url: String) {
        val target = secureWebUrl(url) ?: return
        if (isStudyOrigin(target) && target.path == "/login") onLoginPage()
    }
}
