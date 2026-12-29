package com.parallelspace.parallel_space

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 按需加载 Link 盾人机验证页的轻量原生浮层。
 * 严格限制可加载域名，不携带管理令牌，仅在提交验证成功时回传 gate_token。
 */
class LinkGateActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private val finished = AtomicBoolean(false)
    private var pendingSessionToken: String = ""
    private var pendingBridgeRunnable: Runnable? = null

    companion object {
        const val EXTRA_EMBED_URL = "embed_url"
        const val EXTRA_SESSION_TOKEN = "session_token"
        const val EXTRA_TITLE = "title"
        const val EXTRA_GATE_TOKEN = "gate_token"
        const val EXTRA_ERROR = "error"

        private val blockedSchemes = listOf("intent:", "market:", "tel:", "javascript:", "file:")

        fun createIntent(
            ctx: Context,
            embedUrl: String,
            sessionToken: String,
            title: String = "Link 盾安全验证",
        ): Intent = Intent(ctx, LinkGateActivity::class.java).apply {
            putExtra(EXTRA_EMBED_URL, embedUrl)
            putExtra(EXTRA_SESSION_TOKEN, sessionToken)
            putExtra(EXTRA_TITLE, title)
        }

        fun isAllowedGateUrl(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            val lower = url.trim().lowercase()
            if (lower.startsWith("about:")) return true
            if (blockedSchemes.any { lower.startsWith(it) }) return false
            val uri = Uri.parse(url.trim())
            if (uri.scheme?.lowercase() != "https") return false
            val host = uri.host?.lowercase() ?: return false
            return host == "link.liunianai.cn" ||
                host == "app.liunianai.cn" ||
                host == "geetest.com" ||
                host.endsWith(".geetest.com")
        }

        private const val GATE_SESSION_PRIMING_JS = """
            (function () {
              try {
                var params = new URLSearchParams(location.search || '');
                var q = params.get('ln_session');
                if (!q) return;
                var hashParams = new URLSearchParams((location.hash || '').replace(/^#/, ''));
                if (!hashParams.get('session')) {
                  location.hash = 'session=' + encodeURIComponent(q);
                }
              } catch (e) {}
            })();
        """

        private const val GATE_EMBED_BRIDGE_JS = """
            (function () {
              function extractToken(json) {
                if (!json || typeof json !== 'object') return '';
                if (json.gate_token) return String(json.gate_token);
                if (json.gateToken) return String(json.gateToken);
                if (json.data && (json.data.gate_token || json.data.gateToken)) {
                  return String(json.data.gate_token || json.data.gateToken);
                }
                return '';
              }
              function deliverToken(token) {
                if (!token) return;
                try {
                  if (window.LiunianGate && typeof LiunianGate.onSuccess === 'function') {
                    LiunianGate.onSuccess(String(token));
                  }
                } catch (e) {}
              }
              function deliverPayload(data) {
                if (!data || typeof data !== 'object') return;
                var t = data.type || '';
                if (t === 'liunian-gate:success' || t === 'liunian_gate_success') {
                  deliverToken(data.gateToken || data.gate_token || '');
                }
              }
              if (!window.__lnGateParentSink) {
                window.__lnGateParentSink = {
                  postMessage: function (data) { deliverPayload(data); }
                };
                try {
                  Object.defineProperty(window, 'parent', {
                    configurable: true,
                    enumerable: true,
                    get: function () { return window.__lnGateParentSink; }
                  });
                } catch (e) {}
              }
              function isVerifyUrl(url) {
                if (!url) return false;
                var u = String(url);
                return u.indexOf('/api/gate/verify') >= 0 || u.indexOf('gate/verify') >= 0;
              }
              if (!window.__lnGateFetchHooked) {
                window.__lnGateFetchHooked = true;
                var nativeFetch = window.fetch;
                if (nativeFetch) {
                  window.fetch = function (input, init) {
                    var url = '';
                    try {
                      if (typeof input === 'string') url = input;
                      else if (input && input.url) url = input.url;
                    } catch (e) {}
                    return nativeFetch.apply(this, arguments).then(function (res) {
                      try {
                        if (res && res.ok && isVerifyUrl(url)) {
                          res.clone().json().then(function (json) {
                            deliverToken(extractToken(json));
                          }).catch(function () {});
                        }
                      } catch (e) {}
                      return res;
                    });
                  };
                }
              }
              if (!window.__lnGateXhrHooked) {
                window.__lnGateXhrHooked = true;
                var origOpen = XMLHttpRequest.prototype.open;
                var origSend = XMLHttpRequest.prototype.send;
                XMLHttpRequest.prototype.open = function (method, url) {
                  this.__lnGateUrl = url;
                  return origOpen.apply(this, arguments);
                };
                XMLHttpRequest.prototype.send = function () {
                  var xhr = this;
                  var url = xhr.__lnGateUrl || '';
                  if (isVerifyUrl(url)) {
                    xhr.addEventListener('load', function () {
                      try {
                        if (xhr.status >= 200 && xhr.status < 300) {
                          deliverToken(extractToken(JSON.parse(xhr.responseText)));
                        }
                      } catch (e) {}
                    });
                  }
                  return origSend.apply(this, arguments);
                };
              }
              if (!window.__lnGateMsgHooked) {
                window.__lnGateMsgHooked = true;
                window.addEventListener('message', function (ev) {
                  deliverPayload(ev.data);
                }, true);
              }
            })();
        """
    }

    private inner class GateJsBridge {
        @JavascriptInterface
        fun onSuccess(gateToken: String?) {
            val token = gateToken?.trim().orEmpty()
            runOnUiThread {
                if (token.isNotEmpty()) {
                    completeWithToken(token)
                } else {
                    cancelWithError("验证结果无效")
                }
            }
        }

        @JavascriptInterface
        fun onError(message: String?) {
            val err = message?.trim().orEmpty().ifBlank { "安全验证失败" }
            runOnUiThread {
                cancelWithError(err)
            }
        }

        @JavascriptInterface
        fun onExpand() = Unit

        @JavascriptInterface
        fun onResize(@Suppress("UNUSED_PARAMETER") heightPx: Int) = Unit
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    cancelWithError("用户取消验证")
                }
            },
        )

        val titleText = intent?.getStringExtra(EXTRA_TITLE)?.ifBlank { "Link 盾安全验证" } ?: "Link 盾安全验证"
        val rawEmbedUrl = intent?.getStringExtra(EXTRA_EMBED_URL)?.trim().orEmpty()
        val sessionToken = intent?.getStringExtra(EXTRA_SESSION_TOKEN)?.trim().orEmpty()
        pendingSessionToken = sessionToken

        val base = rawEmbedUrl.substringBefore("#").ifBlank { "https://link.liunianai.cn/gate/embed/float" }
        if (!isAllowedGateUrl(base)) {
            cancelWithError("验证页域名不受信任")
            return
        }

        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#FFFFFF"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        val dp = resources.displayMetrics.density
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt())
            setBackgroundColor(Color.parseColor("#F5F7FB"))
        }
        val titleView = TextView(this).apply {
            text = titleText
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(Color.parseColor("#111827"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = TextView(this).apply {
            text = "关闭"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Color.parseColor("#2563EB"))
            setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
            setOnClickListener { cancelWithError("用户取消验证") }
        }
        header.addView(titleView)
        header.addView(closeBtn)
        root.addView(header)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 15
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (3 * dp).toInt(),
            )
        }
        root.addView(progressBar)

        val container = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(Color.WHITE)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                cacheMode = WebSettings.LOAD_NO_CACHE
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                useWideViewPort = true
                loadWithOverviewMode = false
                textZoom = 100
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
            }
            val wv = this
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(wv, true)
            }
            addJavascriptInterface(GateJsBridge(), "LiunianGate")
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressBar.progress = newProgress
                    progressBar.visibility = if (newProgress >= 100) View.GONE else View.VISIBLE
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val u = request.url?.toString().orEmpty()
                    return !isAllowedGateUrl(u)
                }

                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                    injectBridgeScripts(view)
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    if (url.isNullOrBlank() || url.startsWith("about:")) return
                    injectBridgeScripts(view)
                    pendingBridgeRunnable?.let { view.removeCallbacks(it) }
                    val r = Runnable {
                        if (!finished.get() && !isFinishing && !isDestroyed) {
                            injectBridgeScripts(view)
                        }
                    }
                    pendingBridgeRunnable = r
                    view.postDelayed(r, 300)
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError,
                ) {
                    if (request.isForMainFrame) {
                        cancelWithError("验证页加载失败，请检查网络后重试")
                    }
                }
            }
        }
        container.addView(webView)
        root.addView(container)
        setContentView(root)
        ViewCompat.requestApplyInsets(root)

        val targetUrl = if (sessionToken.isNotEmpty()) {
            val encoded = URLEncoder.encode(sessionToken, "UTF-8")
            val join = if (base.contains("?")) "&" else "?"
            "${base}${join}ln_session=$encoded#session=$encoded"
        } else {
            base
        }
        webView.loadUrl(targetUrl)
    }

    private fun injectBridgeScripts(view: WebView) {
        if (pendingSessionToken.isNotEmpty()) {
            val quoted = JSONObject.quote(pendingSessionToken)
            view.evaluateJavascript(
                """
                (function () {
                  var want = $quoted;
                  if (!want) return;
                  var cur = new URLSearchParams((location.hash || '').replace(/^#/, '')).get('session') || '';
                  if (cur !== want) {
                    location.hash = 'session=' + encodeURIComponent(want);
                  }
                })();
                """.trimIndent(),
                null,
            )
        }
        view.evaluateJavascript(GATE_SESSION_PRIMING_JS, null)
        view.evaluateJavascript(GATE_EMBED_BRIDGE_JS, null)
    }

    private fun completeWithToken(token: String) {
        if (!finished.compareAndSet(false, true)) return
        setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_GATE_TOKEN, token))
        finish()
    }

    private fun cancelWithError(err: String) {
        if (!finished.compareAndSet(false, true)) return
        setResult(Activity.RESULT_CANCELED, Intent().putExtra(EXTRA_ERROR, err))
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        cancelWithError("用户取消验证")
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onDestroy() {
        try {
            if (::webView.isInitialized) {
                pendingBridgeRunnable?.let { webView.removeCallbacks(it) }
                pendingBridgeRunnable = null
                webView.removeJavascriptInterface("LiunianGate")
                webView.stopLoading()
                webView.destroy()
            }
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }
}
