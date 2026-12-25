package com.jd.plugins

import android.content.Context
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.jd.jdbridge.base.IBridgeCallback
import com.jd.jdbridge.base.IBridgeWebView
import org.json.JSONObject

/** 容器能力。键盘只在布局变化后读取高度，不设置 WindowInsets 监听，避免覆盖宿主的处理。 */
internal class QXContainerPlugin : QXStatusPlugin("QXContainerPlugin", "KeyboardHeight") {
    private var view: View? = null
    private var restoreStatusBar: (() -> Unit)? = null

    override fun handle(webView: IBridgeWebView, context: Context, action: String, params: String?,
                        callback: IBridgeCallback) {
        when (action) {
            "canGoBack" -> {
                val page = webView.view as? WebView
                callback.onSuccess(JSONObject().put("canGoBack", page?.canGoBack() == true))
            }
            "hideKeyboard" -> {
                val keyboard = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                keyboard.hideSoftInputFromWindow(webView.view?.windowToken, 0)
                callback.onSuccess(JSONObject().put("success", true))
            }
            "setStatusBarStyle" -> {
                val style = runCatching { JSONObject(params ?: "{}").opt("style") }.getOrNull()
                if (style !in listOf("dark", "light", "default")) {
                    callback.onError(QXBridgeError.invalidParams("参数无效"))
                    return
                }
                val window = findActivity(context)?.window
                if (Build.VERSION.SDK_INT < 23 || window == null) {
                    callback.onError(QXBridgeError.unsupported())
                    return
                }
                if (style == "default") resetStatusBar() else setStatusBar(window, style == "dark")
                callback.onSuccess(JSONObject().put("success", true))
            }
            else -> {
                if (action == "subscribeKeyboardHeight") {
                    if (Build.VERSION.SDK_INT < 21 || findActivity(context) == null) {
                        callback.onError(QXBridgeError.unsupported())
                        return
                    }
                    view = webView.view
                }
                super.handle(webView, context, action, params, callback)
            }
        }
    }

    private fun setStatusBar(window: Window, darkText: Boolean) {
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        if (restoreStatusBar == null) {
            val original = bars.isAppearanceLightStatusBars
            restoreStatusBar = { bars.isAppearanceLightStatusBars = original }
        }
        bars.isAppearanceLightStatusBars = darkText
    }

    private fun resetStatusBar() {
        restoreStatusBar?.invoke()
        restoreStatusBar = null
    }

    // 高度从窗口底部算起，已包含导航栏区域，与 iOS、鸿蒙一致。
    override fun snapshot(context: Context): JSONObject {
        val bottom = view?.let { ViewCompat.getRootWindowInsets(it) }
            ?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
        val height = Math.round(bottom / context.resources.displayMetrics.density)
        return JSONObject().put("isVisible", height > 0).put("height", height)
    }

    override fun observe(context: Context, changed: () -> Unit): () -> Unit {
        val decor = checkNotNull(findActivity(checkNotNull(view).context)).window.decorView
        val listener = ViewTreeObserver.OnGlobalLayoutListener { changed() }
        decor.viewTreeObserver.addOnGlobalLayoutListener(listener)
        return { decor.viewTreeObserver.removeOnGlobalLayoutListener(listener) }
    }

    override fun clear() {
        super.clear()
        view = null
        resetStatusBar()
    }
}
