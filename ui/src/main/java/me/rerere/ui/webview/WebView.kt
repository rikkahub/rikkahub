package me.rerere.ui.webview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import android.view.ViewGroup.LayoutParams
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import me.rerere.ui.R

private const val TAG = "WebView"

internal class MyWebChromeClient(private val state: WebViewState) : WebChromeClient() {
    override fun onProgressChanged(view: WebView?, newProgress: Int) {
        state.loadingProgress = newProgress / 100f
    }

    override fun onReceivedTitle(view: WebView?, title: String?) {
        super.onReceivedTitle(view, title)
        state.pageTitle = title
    }

    override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
        state.pushConsoleMessage(consoleMessage)
        if (consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR || consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.WARNING) {
            Log.e(
                TAG,
                "onConsoleMessage:  ${consoleMessage.message()}  ${consoleMessage.lineNumber()}  ${consoleMessage.sourceId()}"
            )
        }
        return super.onConsoleMessage(consoleMessage);
    }
}

/** 渲染进程没了之后实例不能再用，标记跟着 View 走，被列表复用时也能认出来 */
private class ManagedWebView(context: Context) : WebView(context) {
    var rendererGone = false
}

internal class MyWebViewClient(
    private val state: WebViewState,
    private val onRendererGone: () -> Unit,
) : WebViewClient() {
    // 返回 false 时系统会让整个 App 一起退出；渲染进程由多个 WebView 共用，每个都会收到回调
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        Log.e(TAG, "onRenderProcessGone: didCrash=${detail.didCrash()}")
        (view as? ManagedWebView)?.rendererGone = true
        state.onRendererGone(view)
        onRendererGone()
        return true
    }

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest
    ): WebResourceResponse? {
        return WebViewLocalAssets.intercept(view.context.applicationContext, request.url)
            ?: super.shouldInterceptRequest(view, request)
    }

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        state.isLoading = true
        state.currentUrl = url // Update current URL
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        super.onPageFinished(view, url)
        state.isLoading = false
        state.loadingProgress = 0f // Reset progress when finished
        state.pageTitle = view?.title // Update title
        state.canGoBack = view?.canGoBack() == true
        state.canGoForward = view?.canGoForward() == true
    }
}

private fun WebView.resetState(
    interfaces: Map<String, Any>,
    clearClients: Boolean = false,
) {
    stopLoading()
    interfaces.forEach { (name, _) ->
        removeJavascriptInterface(name)
    }
    if (clearClients) {
        webChromeClient = null
        webViewClient = WebViewClient()
    }
}

private fun ManagedWebView.release(interfaces: Map<String, Any>) {
    if (rendererGone) {
        // 渲染进程已经没了，只能销毁
        destroy()
        return
    }
    resetState(interfaces, clearClients = true)
    loadUrl("about:blank")
    clearHistory()
    removeAllViews()
    destroy()
}

@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
fun WebView(
    state: WebViewState,
    modifier: Modifier = Modifier,
    onCreated: (WebView) -> Unit = {},
    onUpdated: (WebView) -> Unit = {},
) {
    // 渲染进程没了就加一，丢弃旧的 WebView 实例
    var generation by remember { mutableIntStateOf(0) }
    val webChromeClient = remember(state) { MyWebChromeClient(state) }
    val webViewClient = remember(state) { MyWebViewClient(state, onRendererGone = { generation++ }) }

    Box(
        modifier = modifier
    ) {
        if (state.rendererGone) {
            RendererGonePlaceholder(
                onRetry = { state.reload() },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            key(generation) {
                AndroidView(
                    factory = { context ->
                        ManagedWebView(context).apply {
                            layoutParams = LayoutParams(
                                LayoutParams.MATCH_PARENT,
                                LayoutParams.MATCH_PARENT
                            )

                            state.webView = this // Assign the WebView instance to the state
                            state.lastLoadedData = null // 新实例是空白的，同样的内容也要重新加载

                            onCreated(this)

                            settings.javaScriptEnabled = true // Enable JavaScript
                            settings.domStorageEnabled = true
                            settings.allowContentAccess = true
                            settings.apply(state.settings)

                            // Use the created clients
                            this.webChromeClient = webChromeClient
                            this.webViewClient = webViewClient

                            state.interfaces.forEach { (name, obj) ->
                                addJavascriptInterface(obj, name)
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(), // Make WebView fill the width
                    onReset = {
                        if (!it.rendererGone) it.resetState(state.interfaces)
                        Log.d(TAG, "AndroidView: Resetting WebView")
                    },
                    onRelease = {
                        if (state.webView === it) {
                            state.webView = null
                        }
                        it.release(state.interfaces)
                        Log.d(TAG, "AndroidView: Releasing WebView")
                    },
                    update = update@{ webView ->
                        if (webView.rendererGone) {
                            // 在屏幕外的复用池里失去渲染进程的实例，换一个新的
                            generation++
                            return@update
                        }
                        state.webView = webView
                        state.interfaces.forEach { (name, obj) ->
                            webView.addJavascriptInterface(obj, name)
                        }
                        Log.d(TAG, "AndroidView: Updating WebView")
                        // state 变化或实例被列表复用后，回调要指向当前的 state
                        webView.webChromeClient = webChromeClient
                        webView.webViewClient = webViewClient

                        // Update settings that might change
                        webView.settings.javaScriptEnabled = state.javaScriptEnabled

                        when (val content = state.content) {
                            is WebContent.Url -> {
                                val url = content.url
                                // Only load new URL if it's different from the current one or if the state forces reload
                                // Also check if the webView's url is null or blank, which might happen initially
                                val currentWebViewUrl = webView.url
                                if (url.isNotEmpty() && (currentWebViewUrl.isNullOrBlank() || url != currentWebViewUrl || state.forceReload)) {
                                    webView.loadUrl(content.url, content.additionalHttpHeaders)
                                    state.forceReload = false // Reset force reload flag
                                }
                            }

                            is WebContent.Data -> {
                                if (content != state.lastLoadedData || state.forceReload) {
                                    webView.loadDataWithBaseURL(
                                        content.baseUrl,
                                        content.data,
                                        content.mimeType,
                                        content.encoding,
                                        content.historyUrl
                                    )
                                    state.lastLoadedData = content
                                    state.forceReload = false
                                }
                            }

                            WebContent.NavigatorOnly -> {
                                // NO-OP: State changes related to navigation are handled by the methods in WebViewState
                            }
                        }
                        onUpdated(webView)
                    }
                )
            }
        }

        // Loading Progress Indicator
        if (state.isLoading) {
            LinearProgressIndicator(
                progress = { state.loadingProgress },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun RendererGonePlaceholder(onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.clickable(role = Role.Button, onClick = onRetry),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.webview_renderer_gone),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(16.dp),
        )
    }
}

// --- State and Content Definition ---
sealed class WebContent {
    data class Url(
        val url: String,
        val additionalHttpHeaders: Map<String, String> = emptyMap(),
        val clearHistory: Boolean = false
    ) : WebContent()

    data class Data(
        val data: String,
        val baseUrl: String? = null,
        val encoding: String = "utf-8",
        val mimeType: String? = null,
        val historyUrl: String? = null
    ) : WebContent()

    data object NavigatorOnly : WebContent()
}

@Stable // Mark as Stable for better Compose performance
class WebViewState(
    initialContent: WebContent = WebContent.NavigatorOnly,
    val interfaces: Map<String, Any> = emptyMap(),
    val settings: WebSettings.() -> Unit = {}
) {
    // --- Content State ---
    var content: WebContent by mutableStateOf(initialContent)
    internal var forceReload: Boolean by mutableStateOf(false) // Internal state to force URL reload if needed
    internal var lastLoadedData: WebContent.Data? = null

    // --- Loading State ---
    var isLoading: Boolean by mutableStateOf(false)
        internal set // Only WebViewClients should modify this
    var loadingProgress: Float by mutableFloatStateOf(0f)
        internal set

    /** 渲染进程崩溃或被系统回收，页面已经没了；[reload] 或加载新内容会重建 WebView */
    var rendererGone: Boolean by mutableStateOf(false)
        private set

    // --- Page Information ---
    var pageTitle: String? by mutableStateOf(null)
        internal set
    var currentUrl: String? by mutableStateOf(null)
        internal set

    // --- Navigation State ---
    var canGoBack: Boolean by mutableStateOf(false)
        internal set
    var canGoForward: Boolean by mutableStateOf(false)
        internal set

    // --- Console Message ---
    var consoleMessages: List<ConsoleMessage> by mutableStateOf(emptyList())
        internal set

    // --- Settings ---
    var javaScriptEnabled: Boolean by mutableStateOf(true) // Example setting

    // --- WebView Instance ---
    // Hold the WebView instance internally to perform actions.
    // Be cautious with this reference, ensure it doesn't leak context.
    var webView: WebView? by mutableStateOf(null)
        internal set

    internal fun onRendererGone(view: WebView) {
        // 复用池里的旧实例也会回调，不影响当前显示的页面
        if (webView !== view) return
        webView = null
        rendererGone = true
        isLoading = false
        loadingProgress = 0f
        canGoBack = false
        canGoForward = false
    }

    // --- Public Actions ---

    fun loadUrl(
        url: String,
        additionalHttpHeaders: Map<String, String> = emptyMap()
    ) {
        // Determine if reload is needed: same URL or explicit force flag set elsewhere
        forceReload =
            (content is WebContent.Url && (content as WebContent.Url).url == url) || forceReload
        content = WebContent.Url(url, additionalHttpHeaders)
        rendererGone = false
    }

    fun loadData(
        data: String,
        baseUrl: String? = null,
        encoding: String = "utf-8",
        mimeType: String? = null,
        historyUrl: String? = null
    ) {
        content = WebContent.Data(data, baseUrl, encoding, mimeType, historyUrl)
        rendererGone = false
    }

    // --- Navigation Methods ---
    fun goBack() {
        webView?.goBack()
    }

    fun goForward() {
        webView?.goForward()
    }

    fun reload() {
        if (rendererGone) {
            // 重建的 WebView 会重新加载 content
            rendererGone = false
            return
        }
        // Set forceReload flag for URL content type to ensure `update` block reloads
        forceReload = true
        // Trigger recomposition/update by changing the content reference slightly,
        // even if the URL is the same. Assigning the same Url object might not trigger update.
        // Or simply call webView?.reload() directly.
        webView?.reload()
        // If content is Data, reloading might mean re-setting the data.
        if (content is WebContent.Data) {
            // Re-assign to trigger update block if necessary
            content = (content as WebContent.Data).copy()
        }
    }

    fun stopLoading() {
        webView?.stopLoading()
    }

    fun clearHistory() {
        webView?.clearHistory()
    }

    fun pushConsoleMessage(message: ConsoleMessage) {
        consoleMessages = consoleMessages + message
        if (consoleMessages.size > 64) { // Limit to 64 messages
            consoleMessages = consoleMessages.takeLast(64)
        }
    }
}

@Composable
fun rememberWebViewState(
    url: String = "about:blank",
    additionalHttpHeaders: Map<String, String> = emptyMap(),
    interfaces: Map<String, Any> = emptyMap(),
    settings: WebSettings.() -> Unit = {},
) = remember(url, additionalHttpHeaders) { // Use keys for better recomposition control
    WebViewState(
        initialContent = WebContent.Url(url, additionalHttpHeaders),
        interfaces = interfaces,
        settings = settings
    )
}

@Composable
fun rememberWebViewState(
    data: String,
    baseUrl: String? = null,
    encoding: String = "utf-8",
    mimeType: String? = null,
    historyUrl: String? = null,
    interfaces: Map<String, Any> = emptyMap(),
    settings: WebSettings.() -> Unit = {},
) = remember(data, baseUrl, encoding, mimeType, historyUrl) { // Use keys
    WebViewState(
        initialContent = WebContent.Data(data, baseUrl, encoding, mimeType, historyUrl),
        interfaces = interfaces,
        settings = settings
    )
}
