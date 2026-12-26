package com.jd.hybrid

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.energy.qx_hybrid.R
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.jd.plugins.ClosureRegistry
import com.jd.plugins.PageResultCenter
import com.jd.plugins.QXBridgePluginRegister
import com.jd.plugins.QXHostBridgePlugin
import com.jd.plugins.QXLifecyclePlugin
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.net.URISyntaxException


open class QXWebViewActivity : AppCompatActivity() {

    enum class NavigationBarStyle(
        val rawValue: Int,
        val jsValue: String,
        val backgroundColor: Int,
        val foregroundColor: Int,
        val lightStatusBar: Boolean
    ) {
        DEFAULT(
            rawValue = 0,
            jsValue = "default",
            backgroundColor = Color.WHITE,
            foregroundColor = Color.BLACK,
            lightStatusBar = true
        ),
        BLACK(
            rawValue = 1,
            jsValue = "black",
            backgroundColor = Color.BLACK,
            foregroundColor = Color.WHITE,
            lightStatusBar = false
        );

        companion object {
            fun fromRawValue(rawValue: Int): NavigationBarStyle? = when (rawValue) {
                0 -> DEFAULT
                1 -> BLACK
                else -> null
            }

            fun fromJsValue(value: String): NavigationBarStyle? = when (value.trim().lowercase()) {
                DEFAULT.jsValue, "light" -> DEFAULT
                BLACK.jsValue, "dark" -> BLACK
                else -> null
            }
        }
    }

    companion object {
        private const val TAG = "QXWebViewActivity"
        private const val NAV_BAR_HEIGHT_DP = 48
        private const val STATUS_BAR_DEFAULT_DP = 24
        private const val INITIAL_LOADING_TIMEOUT_MS = 10000L
        /** 关页后留给 H5 处理 pageDestroy 的时间 */
        private const val WEB_VIEW_DESTROY_DELAY_MS = 1000L

        /** 是否显示加载失败、白屏和超时提示，默认 true。宿主直接打开页面时可传 false 关闭。 */
        const val EXTRA_SHOW_RELOAD = "qx_show_reload_button"
        internal const val EXTRA_CHILD = "qx_child"
        const val EXTRA_URL = "extra_url"
        const val EXTRA_IMMERSIVE = "extra_immersive"
        const val EXTRA_SHOW_NAV_BAR = "extra_show_nav_bar"
        internal const val EXTRA_NAVIGATION = "qx_navigation"
        const val EXTRA_NAV_TITLE = "extra_nav_title"

        // region 网页能力开关(新增,默认 false = 原有行为;新宿主按需开启,需在打开容器前设置)

        /** 网页 <input type=file> 选择文件(系统文件选择器)。默认 false:原有行为(点了无反应) */
        @JvmStatic
        var enableWebFileChooser = false

        /** 网页 navigator.geolocation 定位授权(按需申请定位权限)。默认 false:原有行为(网页定位失败) */
        @JvmStatic
        var enableWebGeolocation = false

        /** 网页下载链接交给系统(浏览器 / 下载器)处理。默认 false:原有行为(点了无反应) */
        @JvmStatic
        var enableWebDownload = false

        /** 原生首页空闲时可选调用。不能在宿主设置 WebView 数据目录之前调用。 */
        @JvmStatic
        fun warmUp(context: android.content.Context) {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                val app = context.applicationContext
                Handler(Looper.getMainLooper()).post { warmUp(app) }
                return
            }
            if (!warmed) warmed = runCatching {
                android.webkit.WebSettings.getDefaultUserAgent(context.applicationContext)
            }.isSuccess
        }
        private var warmed = false

        private const val REQ_WEB_FILE_CHOOSER = 0x5E01
        private const val REQ_WEB_GEOLOCATION = 0x5E02

        // endregion
    }

    private var pendingFileChooserCallback: android.webkit.ValueCallback<Array<Uri>>? = null
    private var pendingGeolocationOrigin: String? = null
    private var pendingGeolocationCallback: android.webkit.GeolocationPermissions.Callback? = null
    private var lastJsResult: JsResult? = null
    private var hadFocusOnPause = true

    private lateinit var root: FrameLayout
    protected lateinit var webView: JDWebView
        private set
    private lateinit var navBar: RelativeLayout
    private lateinit var titleView: TextView
    private lateinit var backBtn: TextView
    private var actions: QXNavigationActions? = null
    private var actionWidth = 0
    private var initialLoadingView: View? = null
    private val initialLoadingHandler = Handler(Looper.getMainLooper())
    private val recovery by lazy {
        QXPageRecovery(root, intent.getBooleanExtra(EXTRA_SHOW_RELOAD, true), { webView }, { hideInitialLoading() }, { loadUrl(it) })
    }
    private val initialLoadingTimeoutRunnable = Runnable { hideInitialLoading() }

    private var isImmersive = false
    private var isNavBarVisible = false
    private var navigationClick = 0L
    private var navigationTimeout: Runnable? = null
    private var loadingIcon: String? = null
    private var navigationOptions: QXNavigationOptions? = null
    private var statusBackground: View? = null
    private var statusInset: Int? = null
    private var originalDarkText: Boolean? = null
    private var originalStatusColor: Int? = null
    internal var manualStatusText: Boolean? = null
    internal var beforeManualStatusText: Boolean? = null
    private var navigationBarStyleOverride: NavigationBarStyle? = null

    /** 本页注册的 Host 桥插件，销毁时从全局表移除，避免多页面 delegate 与泄漏问题 */
    private var registeredHostBridgePlugin: QXHostBridgePlugin? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this)
        setContentView(root)
        initViews()
        setupBackPressedHandler()
        // 从 Intent 读取配置
        applyIntentConfig()
        registeredHostBridgePlugin = QXBridgePluginRegister.registerAllPlugins(webView)
        QXLifecyclePlugin.dispatchPageLifecycle(webView, "pageLoad", "onCreate")
    }

    override fun onStart() {
        super.onStart()
        QXLifecyclePlugin.dispatchPageLifecycle(webView, "pageWillShow", "onStart")
    }

    override fun onResume() {
        super.onResume()
        QXLifecyclePlugin.dispatchPageLifecycle(webView, "pageShow", "onResume")
        recovery.resumed()
    }

    override fun onPause() {
        QXLifecyclePlugin.dispatchPageLifecycle(webView, "pageWillHide", "onPause")
        navigationClick++
        hadFocusOnPause = hasWindowFocus()
        super.onPause()
    }

    override fun onStop() {
        QXLifecyclePlugin.dispatchPageLifecycle(webView, "pageHide", "onStop")
        super.onStop()
    }

    override fun onDestroy() {
        QXLifecyclePlugin.dispatchPageLifecycle(webView, "pageDestroy", "onDestroy")
        // 取消兜底：本页是"打开并等回传"的子页，用户直接返回（未调 closeWithResult）
        // 时回传 cancelled，避免打开方的 await 永久挂起。closeWithResult 已消费时此处为 no-op。
        if (isFinishing) {
            intent?.getStringExtra(PageResultCenter.EXTRA_PAGE_ID)?.let {
                PageResultCenter.cancel(it)
            }
        }
        QXBridgePluginRegister.unregisterHostBridgePlugin(registeredHostBridgePlugin)
        registeredHostBridgePlugin = null
        webView.pagePlugins.forEach { it.destroy() }
        QXLifecyclePlugin.clear(webView)
        initialLoadingHandler.removeCallbacks(initialLoadingTimeoutRunnable)
        recovery.clear()
        lastJsResult?.cancel()
        val popupOpen = hasOpenPopup()
        super.onDestroy()
        // 取色弹层的窗口会随页面一起关闭，之后再销毁网页会因重复关闭而闪退，仍交给系统回收。
        if (popupOpen) return
        // 不主动销毁的话，旧网页会继续运行到系统回收内存为止。宿主自行移走的网页由宿主管理。
        initialLoadingHandler.postDelayed({
            if (webView.parent === root) {
                root.removeView(webView)
                webView.destroy()
            }
        }, WEB_VIEW_DESTROY_DELAY_MS)
    }

    /** 本页是否还有没关的弹层窗口。Android 10 以下没有查询接口，只能按失去焦点判断。 */
    private fun hasOpenPopup(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return !hadFocusOnPause
        val token = window.attributes.token
        return WindowInspector.getGlobalWindowViews().any {
            it !== window.decorView && (it.layoutParams as? WindowManager.LayoutParams)?.token == token
        }
    }

    private fun applyIntentConfig() {
        val immersiveMode = intent.getBooleanExtra(EXTRA_IMMERSIVE, true)
        val showNav = intent.getBooleanExtra(EXTRA_SHOW_NAV_BAR, false)

        setImmersiveStatusBar(immersiveMode, lightStatusBar = true)
        setNavBarVisible(showNav)
        intent.getStringExtra(EXTRA_NAV_TITLE)?.let { setNavBarTitle(it) }
        intent.getStringExtra(EXTRA_NAVIGATION)?.let { raw ->
            configureNavigation(runCatching { JSONObject(raw) }.getOrNull())
        }
        intent.getStringExtra(EXTRA_URL)?.let { loadUrl(it) }
    }

    private fun setupBackPressedHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    fun loadUrl(url: String) {
        // 部分 WebView 对无正文的 5xx 在 onPageStarted 之前就报告失败。
        recovery.begin(url)
        webView.loadUrl(url)
    }

    private fun attachWebView() {
        webView = createWebView()
        setupUA()
        setupWebChromeClient()
        setupWebViewClient()
        setupWebDownload()
        root.addView(webView, 0, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
    }

    private fun initViews() {
        attachWebView()
        initInitialLoadingView()
        initNavBar()
        updateLayout()
        showInitialLoading()
    }

    /**
     * 创建 WebView
     */
    protected open fun createWebView(): JDWebView = JDWebView(this)

    private fun setupWebViewClient() {
        webView.webViewClient = object : WebViewClient() {
            // 该重载与 WebResourceRequest 均为 API 21 引入，系统只会在 21+ 上回调；
            // API < 21 走下面的 String 重载。
            @RequiresApi(Build.VERSION_CODES.LOLLIPOP)
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                return handleOverrideUrlLoading(request?.url?.toString())
            }

            @Deprecated("兼容 API < 24", ReplaceWith("shouldOverrideUrlLoading(view, request)"))
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                return handleOverrideUrlLoading(url)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                navigationClick++
                if (view !== webView) return
                if (recovery.failedBeforeStart(url)) return
                recovery.begin(url, fromCallback = true)
                webView.resetPageCapabilities()
                showInitialLoading()
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                if (view === webView) recovery.committed(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                // 加载中 H5 可能已用 replaceState 改了地址，不能按地址判断是否撤下加载层。
                if (view === webView) hideInitialLoading()
            }

            @RequiresApi(23)
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                if (view === webView && request.isForMainFrame && error.errorCode != ERROR_UNSUPPORTED_SCHEME) {
                    recovery.failed(request.url.toString(), systemError = true)
                }
            }

            @Suppress("OVERRIDE_DEPRECATION")
            override fun onReceivedError(view: WebView, code: Int, description: String?, failingUrl: String?) {
                if (Build.VERSION.SDK_INT < 23 && view === webView && code != ERROR_UNSUPPORTED_SCHEME) {
                    recovery.failed(failingUrl, systemError = true)
                }
            }

            @RequiresApi(23)
            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: android.webkit.WebResourceResponse) {
                if (view === webView && request.isForMainFrame && response.statusCode >= 400) {
                    val emptyBody = response.responseHeaders?.entries?.any {
                        it.key.equals("Content-Length", ignoreCase = true) && it.value == "0"
                    } == true
                    recovery.failed(request.url.toString(), systemError = emptyBody)
                }
            }

            @RequiresApi(26)
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                if (view !== webView) return true
                // 崩溃后的 WebView 不能再调用。只重建实例，保留 Activity、导航栏和父页回传。
                navigationClick++
                stopNavigationTimeout()
                QXBridgePluginRegister.unregisterHostBridgePlugin(registeredHostBridgePlugin)
                QXLifecyclePlugin.clear(webView)
                webView.pagePlugins.forEach { it.destroy() }
                root.removeView(view)
                view.destroy()
                if (isDestroyed) return true
                attachWebView()
                updateLayout()
                registeredHostBridgePlugin = QXBridgePluginRegister.registerAllPlugins(webView)
                recovery.rendererGone(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))
                return true
            }
        }
    }

    /**
     * 拦截 WebView 的 URL 跳转。不拦截的话，WebView 会把未知 scheme 当网页加载，
     * 直接报 net::ERR_UNKNOWN_URL_SCHEME。
     * - http / https：交回 WebView 自己加载
     * - intent://：解析成 Intent 唤起目标 App，失败则回退 browser_fallback_url
     * - 其余自定义 scheme（weixin://、alipays:// 等）：以 ACTION_VIEW 唤起
     */
    protected open fun handleOverrideUrlLoading(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val scheme = try {
            Uri.parse(url).scheme?.lowercase()
        } catch (e: Exception) {
            Log.w(TAG, "URL 解析失败: $url", e)
            return false
        }
        if (scheme == null || scheme == "http" || scheme == "https") return false

        return if (scheme == "intent") {
            openIntentScheme(url)
        } else {
            startExternalActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)), url)
        }
    }

    private fun openIntentScheme(url: String): Boolean {
        val intent = try {
            Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
        } catch (e: URISyntaxException) {
            Log.w(TAG, "intent:// 解析失败: $url", e)
            return true
        }
        val fallbackUrl = intent.getStringExtra("browser_fallback_url")
        // 网页构造的 intent 不允许指定组件，避免被拉起本 App 的未导出页面
        intent.addCategory(Intent.CATEGORY_BROWSABLE)
        intent.component = null
        intent.selector = null

        if (startExternalActivity(intent, url, notifyOnFailure = fallbackUrl.isNullOrBlank())) {
            return true
        }
        if (!fallbackUrl.isNullOrBlank()) {
            webView.loadUrl(fallbackUrl)
        }
        return true
    }

    private fun startExternalActivity(
        intent: Intent,
        url: String,
        notifyOnFailure: Boolean = true
    ): Boolean {
        return try {
            startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "无应用可处理该 URL: $url", e)
            if (notifyOnFailure) onExternalAppNotFound(url)
            false
        } catch (e: Exception) {
            Log.e(TAG, "唤起外部应用失败: $url", e)
            if (notifyOnFailure) onExternalAppNotFound(url)
            false
        }
    }

    /**
     * 未找到可处理该 URL 的应用时的提示，宿主可覆写
     */
    protected open fun onExternalAppNotFound(url: String) {
        Toast.makeText(this, "未安装可打开该链接的应用", Toast.LENGTH_SHORT).show()
    }

    private fun setupWebChromeClient() {
        webView.webChromeClient = object : WebChromeClient() {
            override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                stopNavigationTimeout()
                return cancelIfClosing(result) || this@QXWebViewActivity.onJsAlert(message, result)
            }

            override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                stopNavigationTimeout()
                return cancelIfClosing(result) || this@QXWebViewActivity.onJsConfirm(message, result)
            }

            override fun onJsPrompt(view: WebView?, url: String?, message: String?, defaultValue: String?, result: JsPromptResult?): Boolean {
                stopNavigationTimeout()
                return cancelIfClosing(result) || this@QXWebViewActivity.onJsPrompt(message, defaultValue, result)
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                super.onReceivedTitle(view, title)
                this@QXWebViewActivity.onReceivedTitle(title)
            }

            // 新增:开关关闭时走父类默认实现,与未重写时行为一致
            @RequiresApi(Build.VERSION_CODES.LOLLIPOP)
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: android.webkit.ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                if (!enableWebFileChooser || filePathCallback == null || fileChooserParams == null) {
                    return super.onShowFileChooser(webView, filePathCallback, fileChooserParams)
                }
                return this@QXWebViewActivity.openWebFileChooser(filePathCallback, fileChooserParams)
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: android.webkit.GeolocationPermissions.Callback?
            ) {
                if (!enableWebGeolocation || callback == null) {
                    super.onGeolocationPermissionsShowPrompt(origin, callback)
                    return
                }
                this@QXWebViewActivity.handleWebGeolocationPrompt(origin, callback)
            }
        }
    }

    // region 网页文件选择 / 定位 / 下载(新增,均受 companion 开关控制,默认关闭)

    @RequiresApi(Build.VERSION_CODES.LOLLIPOP)
    private fun openWebFileChooser(
        callback: android.webkit.ValueCallback<Array<Uri>>,
        params: WebChromeClient.FileChooserParams
    ): Boolean {
        // 上一次选择还没回来就又触发:先结束上一次,避免 WebView 卡在等待状态
        pendingFileChooserCallback?.onReceiveValue(null)
        pendingFileChooserCallback = callback
        return try {
            @Suppress("DEPRECATION")
            startActivityForResult(params.createIntent(), REQ_WEB_FILE_CHOOSER)
            true
        } catch (e: ActivityNotFoundException) {
            pendingFileChooserCallback = null
            callback.onReceiveValue(null)
            false
        }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_WEB_FILE_CHOOSER && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            val callback = pendingFileChooserCallback ?: return
            pendingFileChooserCallback = null
            callback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
        }
    }

    private fun hasLocationPermission(): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED ||
            androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_COARSE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun handleWebGeolocationPrompt(origin: String?, callback: android.webkit.GeolocationPermissions.Callback) {
        if (hasLocationPermission()) {
            callback.invoke(origin, true, false)
            return
        }
        pendingGeolocationOrigin = origin
        pendingGeolocationCallback = callback
        androidx.core.app.ActivityCompat.requestPermissions(
            this,
            arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION),
            REQ_WEB_GEOLOCATION
        )
    }

    private fun setupWebDownload() {
        if (!enableWebDownload) return
        webView.setDownloadListener { url, _, _, _, _ ->
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (e: ActivityNotFoundException) {
                onExternalAppNotFound(url)
            }
        }
    }

    // endregion

    // region JS 对话框处理
    /** 关页后弹窗没人能点，网页会一直等结果并卡住其他 H5 页面；页面销毁后再弹还会闪退。 */
    private fun cancelIfClosing(result: JsResult?): Boolean {
        lastJsResult = result
        if (!isFinishing && !isDestroyed) return false
        result?.cancel()
        return true
    }

    protected open fun onJsAlert(message: String?, result: JsResult?): Boolean {
        AlertDialog.Builder(this)
            .setTitle("提示")
            .setMessage(message)
            .setPositiveButton("确定") { _, _ -> result?.confirm() }
            .setCancelable(false)
            .show()
        return true
    }

    protected open fun onJsConfirm(message: String?, result: JsResult?): Boolean {
        AlertDialog.Builder(this)
            .setTitle("确认")
            .setMessage(message)
            .setPositiveButton("确定") { _, _ -> result?.confirm() }
            .setNegativeButton("取消") { _, _ -> result?.cancel() }
            .setCancelable(false)
            .show()
        return true
    }

    protected open fun onJsPrompt(message: String?, defaultValue: String?, result: JsPromptResult?): Boolean {
        val input = EditText(this).apply { setText(defaultValue) }
        AlertDialog.Builder(this)
            .setTitle("输入")
            .setMessage(message)
            .setView(input)
            .setPositiveButton("确定") { _, _ -> result?.confirm(input.text.toString()) }
            .setNegativeButton("取消") { _, _ -> result?.cancel() }
            .setCancelable(false)
            .show()
        return true
    }

    protected open fun onReceivedTitle(title: String?) {
        // 子类可重写处理标题变化
    }

    // endregion

    private fun initInitialLoadingView() {
        val loadingContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            isClickable = true
            visibility = View.GONE
        }
        val content = RelativeLayout(this)
        val progressBar = ProgressBar(this).apply {
            id = View.generateViewId()
            isIndeterminate = true
        }
        content.addView(progressBar, RelativeLayout.LayoutParams(dp2px(32f), dp2px(32f)).apply {
            addRule(RelativeLayout.CENTER_HORIZONTAL)
            addRule(RelativeLayout.CENTER_VERTICAL)
        })
        val textView = TextView(this).apply {
            text = "加载中..."
            textSize = 14f
            setTextColor(Color.parseColor("#666666"))
            gravity = Gravity.CENTER
        }
        content.addView(textView, RelativeLayout.LayoutParams(
            RelativeLayout.LayoutParams.WRAP_CONTENT,
            RelativeLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            addRule(RelativeLayout.CENTER_HORIZONTAL)
            addRule(RelativeLayout.BELOW, progressBar.id)
            topMargin = dp2px(12f)
        })
        loadingContainer.addView(content, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        root.addView(loadingContainer, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        initialLoadingView = loadingContainer
    }

    fun showInitialLoading() {
        initialLoadingHandler.removeCallbacks(initialLoadingTimeoutRunnable)
        initialLoadingView?.apply {
            visibility = View.VISIBLE
            bringToFront()
        }
        navBar.bringToFront()
        statusBackground?.bringToFront()
        initialLoadingHandler.postDelayed(initialLoadingTimeoutRunnable, INITIAL_LOADING_TIMEOUT_MS)
    }

    /** 由 H5 调用，桥方法不在主线程执行。 */
    internal fun firstRendered() {
        runOnUiThread { if (!isDestroyed) recovery.ready() }
    }

    fun hideInitialLoading() {
        initialLoadingHandler.removeCallbacks(initialLoadingTimeoutRunnable)
        initialLoadingView?.visibility = View.GONE
    }


    // region 导航栏
    private fun initNavBar() {
        navBar = RelativeLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            visibility = View.GONE
        }

        titleView = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.BLACK)
        }
        navBar.addView(titleView, RelativeLayout.LayoutParams(
            RelativeLayout.LayoutParams.WRAP_CONTENT,
            RelativeLayout.LayoutParams.WRAP_CONTENT
        ).apply { addRule(RelativeLayout.CENTER_IN_PARENT) })

        backBtn = TextView(this).apply {
            text = "返回"
            gravity = Gravity.CENTER
            setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        }
        navBar.addView(backBtn, RelativeLayout.LayoutParams(dp2px(48f), dp2px(48f)).apply {
            addRule(RelativeLayout.ALIGN_PARENT_START)
            addRule(RelativeLayout.CENTER_VERTICAL)
        })

        root.addView(navBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            dp2px(NAV_BAR_HEIGHT_DP.toFloat())
        ))
        applyNavigationBarStyle(resolveNavigationBarStyle())
    }

    internal fun containerInfo(): JSONObject {
        val insets = ViewCompat.getRootWindowInsets(root)
        val status = insets?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: getStatusBarHeight()
        return JSONObject()
            .put("navigationBarVisible", isNavBarVisible)
            .put("navigationBarHeight", if (isNavBarVisible) NAV_BAR_HEIGHT_DP else 0)
            .put("statusBarHeight", Math.round(status / resources.displayMetrics.density))
            .put("immersive", isImmersive)
            .put("canGoBack", webView.canGoBack())
            .put("isRootPage", !intent.getBooleanExtra(EXTRA_CHILD, false))
    }

    internal fun configureNavigation(fields: JSONObject?): Boolean {
        val config = (navigationOptions ?: QXNavigationOptions()).merge(fields) ?: return false
        if (navigationOptions == null) {
            originalDarkText = beforeManualStatusText ?:
                WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars
            if (Build.VERSION.SDK_INT >= 21) originalStatusColor = window.statusBarColor
        }
        navigationOptions = config
        navBar.setBackgroundColor(Color.parseColor(config.backgroundColor))
        titleView.text = config.title
        titleView.setTextColor(Color.parseColor(config.titleColor))
        titleView.setSingleLine()
        titleView.ellipsize = android.text.TextUtils.TruncateAt.END
        titleView.gravity = Gravity.CENTER
        if (config.rightButtons.isNotEmpty() || actions != null) {
            val group = actions ?: QXNavigationActions(this).also {
                actions = it
                navBar.addView(it, RelativeLayout.LayoutParams(RelativeLayout.LayoutParams.WRAP_CONTENT, dp2px(48f)).apply {
                    addRule(RelativeLayout.ALIGN_PARENT_END)
                    addRule(RelativeLayout.CENTER_VERTICAL)
                })
            }
            actionWidth = group.bind(config.rightButtons) { id ->
                if (!isFinishing && !isDestroyed) {
                    val detail = JSONObject().put("id", id)
                    webView.evaluateJavascript("window.dispatchEvent(new CustomEvent('qxNavigationAction',{detail:$detail}))", null)
                }
            }
        }
        showBackButton(config)
        backBtn.setOnClickListener {
            if (isFinishing || isDestroyed) return@setOnClickListener
            when (config.backAction) {
                "close" -> finish()
                "custom" -> dispatchNavigationBack()
                else -> onBackPressedDispatcher.onBackPressed()
            }
        }
        setNavBarVisible(config.visible)
        loadBackIcon(config)
        return true
    }

    // 下载期间先显示默认箭头。完成时只换图标，不影响正在处理的点击。
    private fun loadBackIcon(config: QXNavigationOptions) {
        val url = config.pendingIcon
        if (url == null || url == loadingIcon) return
        loadingIcon = url
        val page = WeakReference(this)
        QXNavigationIcon.load(url) { icon -> page.get()?.finishBackIcon(url, icon) }
    }

    private fun finishBackIcon(url: String, icon: Bitmap?) {
        if (loadingIcon == url) loadingIcon = null
        val config = navigationOptions
        if (icon == null || config?.pendingIcon != url || isFinishing || isDestroyed) return
        navigationOptions = config.copy(image = icon).also { showBackButton(it) }
    }

    private fun showBackButton(config: QXNavigationOptions) {
        backBtn.visibility = if (config.backVisible) View.VISIBLE else View.GONE
        val size = dp2px(config.backIconSize.toFloat())
        val icon = config.image?.let {
            android.graphics.drawable.BitmapDrawable(resources, it).apply {
                val scale = size.toFloat() / maxOf(it.width, it.height)
                setBounds(0, 0, maxOf(1, (it.width * scale).toInt()), maxOf(1, (it.height * scale).toInt()))
            }
        } ?: if (config.backIcon == "none") null else {
            val res = if (config.backIcon == "close") R.drawable.qx_nav_close else R.drawable.qx_nav_arrow
            AppCompatResources.getDrawable(this, res)?.let {
                DrawableCompat.wrap(it).mutate().apply {
                    DrawableCompat.setTint(this, Color.parseColor(config.backColor))
                    setBounds(0, 0, size, size)
                }
            }
        }
        backBtn.textSize = config.backTextSize.toFloat()
        backBtn.text = config.backText
        val padding = dp2px(12f)
        backBtn.setPaddingRelative(padding, 0, padding, 0)
        backBtn.compoundDrawablePadding = if (icon != null && config.backText.isNotEmpty()) dp2px(4f) else 0
        backBtn.setCompoundDrawablesRelative(icon, null, null, null)
        backBtn.contentDescription = config.backText.ifBlank { if (config.backAction == "close") "关闭" else "返回" }
        backBtn.setTextColor(Color.parseColor(config.backColor))
        backBtn.setSingleLine()
        backBtn.ellipsize = android.text.TextUtils.TruncateAt.END
        val side = if (!config.backVisible) dp2px(12f) else
            (kotlin.math.ceil(backBtn.paint.measureText(config.backText)).toInt() + padding * 2 +
                backBtn.compoundDrawablePadding + (icon?.bounds?.width() ?: 0))
            .coerceIn(dp2px(48f), dp2px(108f))
        backBtn.layoutParams = backBtn.layoutParams.apply { width = side }
        titleView.layoutParams = (titleView.layoutParams as RelativeLayout.LayoutParams).apply {
            width = RelativeLayout.LayoutParams.MATCH_PARENT
            val margin = maxOf(side, actionWidth)
            setMargins(margin, 0, margin, 0)
        }
    }

    // 只对本次按钮点击生效。同步 preventDefault 允许 H5 自行弹窗，未监听则正常返回。
    private fun dispatchNavigationBack() {
        stopNavigationTimeout()
        val id = ++navigationClick
        val finishClick = { proceed: Boolean ->
            if (navigationClick == id && !isFinishing && !isDestroyed) {
                navigationClick++
                if (proceed) onBackPressedDispatcher.onBackPressed()
            }
        }
        val timeout = Runnable { finishClick(true) }
        navigationTimeout = timeout
        backBtn.postDelayed(timeout, 1000)
        webView.evaluateJavascript("window.dispatchEvent(new CustomEvent('qxNavigationBack',{cancelable:true}))") {
            finishClick(it != "false")
        }
    }

    // 网页弹出 alert、confirm、prompt 说明仍在处理本次点击，改为等用户操作完再决定是否返回。
    private fun stopNavigationTimeout() {
        navigationTimeout?.let { backBtn.removeCallbacks(it) }
        navigationTimeout = null
    }

    // 沉浸式下由本页绘制安全区背景，系统时间和信号图标仍由系统绘制。
    internal fun updateNavigationStatus() {
        val options = navigationOptions ?: return
        val active = isNavBarVisible
        if (active && isImmersive && statusBackground == null) {
            val background = View(this)
            statusBackground = background
            ViewCompat.setOnApplyWindowInsetsListener(background) { _, insets ->
                val top = insets.getInsets(WindowInsetsCompat.Type.statusBars() or
                    WindowInsetsCompat.Type.displayCutout()).top
                if (statusInset != top) {
                    statusInset = top
                    updateLayout()
                }
                insets
            }
            root.addView(background, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 0))
            ViewCompat.requestApplyInsets(background)
        }
        statusBackground?.apply {
            visibility = if (active && isImmersive) View.VISIBLE else View.GONE
            setBackgroundColor(options.resolvedStatusColor)
            bringToFront()
        }
        if (Build.VERSION.SDK_INT >= 21 && !isImmersive) {
            window.statusBarColor = if (active) options.resolvedStatusColor else originalStatusColor ?: Color.TRANSPARENT
        }
        val dark = manualStatusText ?: if (active) options.darkStatusText else originalDarkText ?: true
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = dark
    }

    private fun updateLayout() {
        val top = if (!isImmersive) 0 else statusInset ?: getStatusBarHeight()
        statusBackground?.let { bg ->
            if (bg.layoutParams.height != top) bg.layoutParams = bg.layoutParams.apply { height = top }
        }
        (navBar.layoutParams as FrameLayout.LayoutParams).apply {
            topMargin = top
            navBar.layoutParams = this
        }

        (webView.layoutParams as FrameLayout.LayoutParams).apply {
            val inset = if (navigationOptions != null) top else 0
            topMargin = if (isNavBarVisible) dp2px(NAV_BAR_HEIGHT_DP.toFloat()) + inset else 0
            webView.layoutParams = this
        }
        navBar.bringToFront()
    }

    protected fun setNavBarVisible(visible: Boolean) {
        isNavBarVisible = visible
        navBar.visibility = if (visible) View.VISIBLE else View.GONE
        updateNavigationStatus()
        updateLayout()
    }

    protected fun setNavBarTitle(title: String) {
        titleView.text = title
    }

    protected fun setNavBarBackgroundColor(color: Int) {
        navBar.setBackgroundColor(color)
    }

    fun setNavigationBarStyle(style: NavigationBarStyle) {
        navigationBarStyleOverride = style
        applyNavigationBarStyle(style)
        applyStatusBarAppearance(style)
    }

    // region 状态栏

    /**
     * 设置沉浸式状态栏
     * @param enable 是否启用沉浸式
     * @param lightStatusBar true=深色图标（浅色背景用），false=浅色图标（深色背景用）
     */
    protected fun setImmersiveStatusBar(enable: Boolean, lightStatusBar: Boolean) {
        isImmersive = enable
        WindowCompat.setDecorFitsSystemWindows(window, !enable)
        val resolvedStyle = resolveNavigationBarStyle()

        // statusBarColor 是 API 21 才有的属性，API 19/20 无状态栏着色能力，直接跳过。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            window.statusBarColor =
                if (enable) Color.TRANSPARENT else resolvedStyle.backgroundColor
        }
        applyStatusBarAppearance(resolvedStyle, fallbackLightStatusBar = lightStatusBar)
        updateNavigationStatus()
        updateLayout()
    }

    // region 工具方法
    private fun resolveNavigationBarStyle(): NavigationBarStyle =
        navigationBarStyleOverride ?: NavigationBarStyle.DEFAULT

    private fun applyNavigationBarStyle(style: NavigationBarStyle) {
        navBar.setBackgroundColor(style.backgroundColor)
        titleView.setTextColor(style.foregroundColor)
        backBtn.setTextColor(style.foregroundColor)
    }

    private fun applyStatusBarAppearance(
        style: NavigationBarStyle,
        fallbackLightStatusBar: Boolean = style.lightStatusBar
    ) {
        val lightStatusBar = if (navigationBarStyleOverride != null) {
            style.lightStatusBar
        } else {
            fallbackLightStatusBar
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = lightStatusBar
        }
    }

    private fun setupUA() {
        webView.settings.userAgentString = buildString {
            append(webView.settings.userAgentString)
            append(" StatusBarHeight/").append(getStatusBarHeight())
            append(" NavBarHeight/").append(dp2px(NAV_BAR_HEIGHT_DP.toFloat()))
        }
    }

    private fun dp2px(dp: Float): Int =
        (dp * resources.displayMetrics.density + 0.5f).toInt()

    @SuppressLint("InternalInsetResource")
    private fun getStatusBarHeight(): Int {
        val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) resources.getDimensionPixelSize(resId) else dp2px(STATUS_BAR_DEFAULT_DP.toFloat())
    }

    // region 权限回调
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        try {
            val json = JSONObject().apply {
                put("requestCode", requestCode)
                put("permissions", JSONArray(permissions))
                put("grantResults", JSONArray(grantResults.toList()))
            }
            ClosureRegistry.invoke("onRequestPermissionsResult", json.toString())
        } catch (e: Exception) {
            Log.d(TAG, "onRequestPermissionsResult error: $e")
        }
        // 新增:网页定位授权(只处理本容器专用 requestCode,不影响上面的转发)
        if (requestCode == REQ_WEB_GEOLOCATION) {
            val callback = pendingGeolocationCallback
            val origin = pendingGeolocationOrigin
            pendingGeolocationCallback = null
            pendingGeolocationOrigin = null
            callback?.invoke(origin, hasLocationPermission(), false)
        }
    }

}
