package com.v2ray.ang.service

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.v2ray.ang.contracts.IDialerService
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.AppConfig
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class DialerWebviewService : IDialerService {
    private var webView: WebView? = null
    private val handler = Handler(Looper.getMainLooper())
    private val keepAliveInterval = 30_000L
    @Volatile
    private var generation = 0L

    private val keepAliveRunnable = object : Runnable {
        override fun run() {
            webView?.let {
                it.resumeTimers()
                it.onResume()
            }
            handler.postDelayed(this, keepAliveInterval)
        }
    }

    /**
     * Starts the WebView on the main looper.
     *
     * The caller is normally the service's IO bootstrap. A short latch lets us return a real creation
     * result (instead of scheduling work and reporting success unconditionally) without moving the
     * whole bootstrap back to the main thread. If a caller is already on main, create directly.
     */
    @SuppressLint("SetJavaScriptEnabled")
    override fun start(context: Context, dialerAddr: String): Boolean {
        if (dialerAddr.isEmpty()) return false
        val token = ++generation
        val dialerUrl = "http://$dialerAddr/"

        if (Looper.myLooper() == Looper.getMainLooper()) {
            return createOnMain(context, dialerUrl, token)
        }

        val latch = CountDownLatch(1)
        val created = AtomicBoolean(false)
        handler.post {
            created.set(createOnMain(context, dialerUrl, token))
            latch.countDown()
        }
        return try {
            latch.await(2, TimeUnit.SECONDS) && created.get()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun createOnMain(context: Context, dialerUrl: String, token: Long): Boolean {
        if (token != generation) return false
        destroyOnMain()
        return try {
            webView = WebView(context.applicationContext).apply {
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    mediaPlaybackRequiresUserGesture = false
                    cacheMode = WebSettings.LOAD_DEFAULT
                }
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        view?.onResume()
                        view?.resumeTimers()
                    }
                }
                loadUrl(dialerUrl)
            }
            handler.post(keepAliveRunnable)
            true
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "DialerWebviewService: failed to create WebView", e)
            webView = null
            false
        }
    }

    override fun stop() {
        generation++
        handler.removeCallbacks(keepAliveRunnable)
        handler.post { destroyOnMain() }
    }

    private fun destroyOnMain() {
        webView?.apply {
            try {
                stopLoading()
                pauseTimers()
                onPause()
                destroy()
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "DialerWebviewService: failed to destroy WebView", e)
            }
        }
        webView = null
    }
}
