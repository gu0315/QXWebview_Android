/*
 * MIT License
 *
 * Copyright (c) 2022 JD.com, Inc.
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 *
 */
package com.jd.jdbridge

import android.util.Log
import com.jd.jdbridge.JDBridgeConstant.STATUS_SUCCESS
import com.jd.jdbridge.base.*
import java.util.HashMap

object JDBridgeManager {

    private const val TAG = "JDBridgeManager"

    var webDebug = false

    // region 全局配置(新增,默认值 = 原有行为,已接入宿主不设置则无任何变化)

    /**
     * 可信域名。默认空 = 不限制(原有行为)。
     * 非空时:当前页面 host 不在列表内的桥接调用会被拒绝(错误码 1006);支持子域名
     * (配 "cheryge.com" 可匹配 "a.cheryge.com",也可写 "*.cheryge.com"),本地 file:// 页面始终放行;
     * 内部 _jdbridge 通道(桥初始化、JS 回包)不受影响。
     * 注意:Android 的 addJavascriptInterface 无法区分调用来自哪个 frame,按主框架 URL 判断。
     */
    @JvmStatic
    var trustedHosts: List<String> = emptyList()

    /** 是否打印桥接调用日志(Logcat TAG = QXBridge)。默认 false(原有行为)。 */
    @JvmStatic
    var bridgeLogEnabled = false

    internal fun isHostTrusted(url: String?): Boolean {
        val hosts = trustedHosts
        if (hosts.isEmpty()) return true
        if (url.isNullOrEmpty()) return false
        val uri = try {
            android.net.Uri.parse(url)
        } catch (e: Exception) {
            return false
        }
        if (uri.scheme.equals("file", ignoreCase = true)) return true
        val host = uri.host?.lowercase() ?: return false
        return hosts.any { raw ->
            val entry = raw.trim().lowercase().removePrefix("*.")
            entry.isNotEmpty() && (host == entry || host.endsWith(".$entry"))
        }
    }

    // endregion

    private val mFnClassMap: MutableMap<String, Class<out IBridgePlugin>> by lazy {
        HashMap<String, Class<out IBridgePlugin>>()
    }

    internal fun getPluginClass(pluginName: String): Class<out IBridgePlugin>? {
        return mFnClassMap[pluginName]
    }

    /**
     * add a global plugin of JS JDBridge(that is [JDBridge]), plugin will be
     * newInstanced when used.
     */
    fun registerPlugin(pluginName: String, pluginClass: Class<out IBridgePlugin>) {
        mFnClassMap[pluginName] = pluginClass
    }

    /**
     * add a local plugin of JS JDBridge(that is [JDBridge]) to the [webView] instance.
     */
    fun registerPlugin(webView: IBridgeWebView, pluginName: String, plugin: IBridgePlugin) {
        webView.registerPlugin(pluginName, plugin)
    }

    /**
     * add a js bridge(like [JDBridge]) to the [webView] instance.
     * The bridge must have at least one method with @Javascript annotation that js can call.
     */
    fun registerBridge(webView: IBridgeWebView, proxy: IProxy) {
        webView.registerBridge(proxy)
    }

    internal fun callback2H5(
        webView: IBridgeWebView,
        functionName: String,
        callbackId: String? = null,
        status: String = STATUS_SUCCESS,
        result: Any? = null,
        msg: Any? = null
    ) {
        if (functionName.isNotEmpty()) {
            val javascriptStr = "$functionName && $functionName('${
                Response(status, callbackId, result, msg)
            }');"
            webView.runOnMain (Runnable {
                webView.evaluateJavascript(javascriptStr, null)
            })
            Log.d(JDBridgeConstant.MODULE_TAG,javascriptStr)
        }
    }
}