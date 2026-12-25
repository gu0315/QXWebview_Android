package com.jd.plugins

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import com.jd.jdbridge.base.Destroyable
import com.jd.jdbridge.base.IBridgeCallback
import com.jd.jdbridge.base.IBridgePlugin
import com.jd.jdbridge.base.IBridgeWebView
import com.jd.jdbridge.base.callJS
import org.json.JSONObject

/** 仅用于新增的页面级能力。串行处理 JS 调用、系统回调和页面清理。 */
internal abstract class QXPagePlugin(val name: String) : IBridgePlugin, Destroyable {
    protected val main = Handler(Looper.getMainLooper())
    @Volatile private var generation = 0
    private var closed = false

    final override fun execute(webView: IBridgeWebView?, method: String?, params: String?,
                               callback: IBridgeCallback?): Boolean {
        if (!QXBasePlugin.supportsPageAction(name, method)) return false
        if (callback == null) return true
        val page = generation
        main.post {
            if (closed || page != generation) return@post
            val context = webView?.view?.context
            if (context == null) {
                callback.onError(QXBridgeError.notFound("WebView 不存在"))
                return@post
            }
            try {
                handle(webView, context, method.orEmpty(), params, callback)
            } catch (_: SecurityException) {
                callback.onError(QXBridgeError.noPermission("缺少系统权限"))
            } catch (_: Exception) {
                callback.onError(QXBridgeError.failure("系统调用失败"))
            }
        }
        return true
    }

    protected abstract fun handle(webView: IBridgeWebView, context: Context, action: String,
                                  params: String?, callback: IBridgeCallback)
    protected tailrec fun findActivity(context: Context): Activity? = when (context) {
        is Activity -> context
        is ContextWrapper -> findActivity(context.baseContext)
        else -> null
    }

    protected abstract fun clear()
    fun resetPage() {
        generation++
        clear()
    }

    final override fun destroy() {
        closed = true
        resetPage()
    }
}

/** 一个页面只有一份监听。解绑后已排入主线程的旧回调也不能发给新订阅。 */
internal abstract class QXStatusPlugin(name: String, private val topic: String,
                                       private val query: String? = null) : QXPagePlugin(name) {
    private var cancel: (() -> Unit)? = null
    private var last: String? = null
    private var revision = 0

    protected abstract fun snapshot(context: Context): JSONObject
    protected abstract fun observe(context: Context, changed: () -> Unit): () -> Unit

    override fun handle(webView: IBridgeWebView, context: Context, action: String, params: String?,
                        callback: IBridgeCallback) {
        val app = context.applicationContext
        when (action) {
            query -> callback.onSuccess(snapshot(app))
            "unsubscribe$topic" -> {
                stop()
                callback.onSuccess(JSONObject().put("subscribed", false))
            }
            "subscribe$topic" -> {
                try {
                    if (cancel == null) {
                        val token = ++revision
                        cancel = observe(app) {
                            main.post {
                                if (token != revision || cancel == null) return@post
                                val current = runCatching { snapshot(app) }.getOrNull() ?: return@post
                                if (last != current.toString()) {
                                    last = current.toString()
                                    webView.callJS(name, current.put("eventName", "on${topic}Change"))
                                }
                            }
                        }
                    }
                    val initial = snapshot(app)
                    last = initial.toString()
                    callback.onSuccess(JSONObject().put("subscribed", true).put("state", initial))
                } catch (e: Exception) {
                    stop()
                    throw e
                }
            }
            else -> callback.onError(QXBridgeError.unsupported())
        }
    }

    override fun clear() = stop()

    private fun stop() {
        revision++
        runCatching { cancel?.invoke() }
        cancel = null
        last = null
    }
}
