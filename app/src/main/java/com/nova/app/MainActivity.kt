package com.nova.app

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.SslErrorHandler
import android.net.http.SslError
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private lateinit var webView: WebView
    private var showingStatusPage = false
    private val trustedUri: Uri?
        get() = Uri.parse(BuildConfig.NOVA_START_URL.trim()).takeIf {
            it.scheme.equals("https", ignoreCase = true) && !it.host.isNullOrBlank()
        }

    private fun isTrustedOrigin(uri: Uri): Boolean {
        val configured = trustedUri ?: return false
        val actualPort = if (uri.port == -1) 443 else uri.port
        val configuredPort = if (configured.port == -1) 443 else configured.port
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals(configured.host, ignoreCase = true) &&
            actualPort == configuredPort
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        webView = WebView(this)
        setContentView(webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            loadsImagesAutomatically = true
            javaScriptCanOpenWindowsAutomatically = false
            allowUniversalAccessFromFileURLs = false
            allowFileAccessFromFileURLs = false
            if (android.os.Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
        }

        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        webView.addJavascriptInterface(JsBridge(this), "NovaNative")
        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                Log.d("NOVA", "${message.messageLevel()} ${message.sourceId()}:${message.lineNumber()} — ${message.message()}")
                return true
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                val scheme = uri.scheme?.lowercase()
                if (isTrustedOrigin(uri)) return false

                if (scheme == "tel" || scheme == "mailto" || scheme == "sms") {
                    return try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                        true
                    } catch (_: ActivityNotFoundException) {
                        true
                    }
                }

                // Keep the JavaScript bridge isolated to the configured NOVA origin.
                // Other HTTPS origins are opened outside this WebView, without the bridge.
                if (scheme == "https") {
                    return try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                        true
                    } catch (_: ActivityNotFoundException) {
                        true
                    }
                }
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                showingStatusPage = false
                super.onPageStarted(view, url, favicon)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (view != null && url != null && isTrustedOrigin(Uri.parse(url))) {
                    try {
                        val script = assets.open("nova-native-diag.js").bufferedReader().use { it.readText() }
                        view.evaluateJavascript(script, null)
                    } catch (error: Exception) {
                        Log.w("NOVA", "Native diagnostic asset unavailable", error)
                    }
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                super.onReceivedError(view, request, error)
                if (request.isForMainFrame) showStatusPage(
                    "بارگذاری نووا انجام نشد",
                    "ارتباط با سایت برقرار نشد. اتصال اینترنت و آدرس نسخه وب را بررسی کنید.\n\nجزئیات: ${error.description}"
                )
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: android.webkit.WebResourceResponse) {
                super.onReceivedHttpError(view, request, response)
                if (request.isForMainFrame) showStatusPage(
                    "خطای سرور",
                    "سایت پاسخ ${response.statusCode} برگرداند. آدرس نسخه وب یا وضعیت سرور را بررسی کنید."
                )
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                showStatusPage("اتصال امن برقرار نشد", "گواهی امنیتی سایت معتبر نیست. برای محافظت از اطلاعات، اتصال لغو شد.")
            }
        }

        val startUrl = BuildConfig.NOVA_START_URL.trim()
        if (isValidHttpsUrl(startUrl)) {
            webView.loadUrl(startUrl)
        } else {
            showStatusPage(
                "نسخه وب هنوز متصل نشده است",
                "کد اندروید آماده است، اما آدرس دائمی و امن نسخه وب NOVA هنوز در تنظیمات مخزن ثبت نشده است.\n\nپس از انتشار نسخه وب، متغیر NOVA_START_URL را در GitHub تنظیم می‌کنیم. آدرس پیش‌نمایش خصوصی Floot را داخل مخزن عمومی قرار نمی‌دهیم."
            )
        }
    }

    private fun isValidHttpsUrl(value: String): Boolean {
        return try {
            val uri = Uri.parse(value)
            uri.scheme == "https" && !uri.host.isNullOrBlank() &&
                uri.host != "example.com" && !uri.host!!.endsWith(".example.com")
        } catch (_: Exception) { false }
    }

    private fun showStatusPage(title: String, message: String) {
        if (!::webView.isInitialized || showingStatusPage) return
        showingStatusPage = true
        val safeTitle = title.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val safeMessage = message.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val html = """
            <!doctype html><html lang="fa" dir="rtl"><head>
            <meta name="viewport" content="width=device-width, initial-scale=1"><meta charset="utf-8">
            <style>
              * { box-sizing: border-box; }
              body { margin:0; min-height:100vh; display:grid; place-items:center; padding:24px;
                background:#101820; color:#f4f7f8; font-family:sans-serif; }
              main { width:100%; max-width:460px; padding:28px; border-radius:24px;
                background:#1b2932; border:1px solid #344650; }
              .logo { color:#2eab92; font-size:34px; font-weight:800; letter-spacing:3px; }
              h1 { font-size:21px; margin:18px 0 12px; }
              p { color:#c3ced2; line-height:2; white-space:pre-line; font-size:14px; }
              button { margin-top:16px; border:0; border-radius:14px; padding:13px 20px;
                background:#2eab92; color:#081b1a; font-weight:700; font-size:15px; }
            </style></head><body><main><div class="logo">NOVA</div>
            <h1>$safeTitle</h1><p>$safeMessage</p>
            <button onclick="location.reload()">تلاش دوباره</button></main></body></html>
        """.trimIndent()
        webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
    }

    @Deprecated("Deprecated in Android API; retained for backward compatibility")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.removeJavascriptInterface("NovaNative")
            webView.stopLoading()
            webView.destroy()
        }
        super.onDestroy()
    }
}