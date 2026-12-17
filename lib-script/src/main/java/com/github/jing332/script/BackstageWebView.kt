package com.github.jing332.script

import android.annotation.SuppressLint
import android.net.http.SslError
import android.util.AndroidRuntimeException
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.github.jing332.common.utils.runOnUI
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.apache.commons.text.StringEscapeUtils
import splitties.init.appCtx
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.jvm.Throws

/**
 * 后台webView
 */
class BackstageWebView(
    private val payload: Payload,
    private val js: String = JS,
    private val headerMap: Map<String, String> = emptyMap(),
) {
    private var mWebView: WebView? = null
    private val mContinuation = AtomicReference<CancellableContinuation<Result<String, Error>>?>(null)

    sealed interface Error {
        data class E(val code: Int, val description: String) : Error
    }

    private val mutex = Mutex()
    suspend fun getHtmlResponse(): Result<String, Error> = coroutineScope {
        mutex.withLock {
            try {
                suspendCancellableCoroutine { cont ->
                    mContinuation.set(cont)
                    cont.invokeOnCancellation {
                        mContinuation.compareAndSet(cont, null)
                        runOnUI { destroy() }
                    }
                    runOnUI {
                        try {
                            load()
                        } catch (t: Throwable) {
                            resumeResult(Err(Error.E(-1, t.message ?: t.toString())))
                            destroy()
                        }
                    }
                }
            } finally {
                mContinuation.set(null)
            }
        }
    }

    private fun resumeResult(result: Result<String, Error>) {
        val cont = mContinuation.getAndSet(null)
        if (cont != null && cont.isActive) {
            cont.resume(result)
        }
    }

    @Throws(AndroidRuntimeException::class)
    private fun load() {
        val webView = createWebView()
        mWebView = webView

        when (payload) {
            is Payload.Url -> if (headerMap.isEmpty())
                webView.loadUrl(payload.url)
            else
                webView.loadUrl(payload.url, headerMap)

            is Payload.Data -> webView.loadData(payload.data, payload.mimeType, payload.encoding)
            is Payload.DataWithBaseUrl -> webView.loadDataWithBaseURL(
                payload.baseUrl,
                payload.data,
                payload.mimeType,
                payload.encoding,
                payload.historyUrl
            )
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun createWebView(): WebView {
        val webView = WebView(appCtx)
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.blockNetworkImage = true
        settings.userAgentString = headerMap["User-Agent"] ?: headerMap["user-agent"]
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        webView.webViewClient = HtmlWebViewClient()

        return webView
    }

    private fun destroy() {
        mWebView?.stopLoading()
        mWebView?.destroy()
        mWebView = null
    }

    private inner class HtmlWebViewClient : WebViewClient() {
        override fun onPageFinished(view: WebView, url: String) {
            if (mContinuation.get() == null) return
            view.evaluateJavascript(js, ValueCallback { value ->
                val str = if (value == null) "" else StringEscapeUtils.unescapeJson(value)
                resumeResult(Ok(str.replace(quoteRegex, "")))
                destroy()
            })
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?,
        ) {
            if (request?.isForMainFrame == true) {
                resumeResult(
                    Err(
                        Error.E(
                            code = error?.errorCode ?: -1,
                            description = error?.description?.toString().orEmpty()
                        )
                    )
                )
                destroy()
            }
        }

        override fun onReceivedSslError(
            view: WebView?,
            handler: SslErrorHandler?,
            error: SslError?,
        ) {
            handler?.cancel()
            resumeResult(
                Err(
                    Error.E(
                        code = error?.primaryError ?: -1,
                        description = "SSL error: ${error?.toString().orEmpty()}"
                    )
                )
            )
            destroy()
        }
    }

    sealed interface Payload {
        data class Url(val url: String) : Payload
        data class Data(
            val data: String,
            val mimeType: String = "text/html",
            val encoding: String = "utf-8",
        ) : Payload

        data class DataWithBaseUrl(
            val baseUrl: String,
            val data: String,
            val mimeType: String = "text/html",
            val encoding: String = "utf-8",
            val historyUrl: String,
        ) : Payload
    }

    companion object {
        const val JS = "document.documentElement.outerHTML"
        private val quoteRegex = "^\"|\"$".toRegex()
    }
}
