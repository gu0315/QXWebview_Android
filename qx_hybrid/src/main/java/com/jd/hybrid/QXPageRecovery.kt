package com.jd.hybrid

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.jd.plugins.validHttpUrl

/** 只检查当前主文档。超时和白屏只是提示，绝不自动重放原请求。 */
internal class QXPageRecovery(
    private val root: FrameLayout,
    private val showReloadButton: Boolean,
    private val page: () -> JDWebView,
    private val reveal: () -> Unit,
    private val reopen: (String) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private var epoch = 0
    private var target: String? = null
    private var notice: View? = null
    private var hiddenErrorPage: View? = null
    private var earlyError = false
    private var started = false

    fun failedBeforeStart(url: String?): Boolean {
        val alreadyFailed = earlyError && matches(url)
        earlyError = false
        return alreadyFailed
    }

    fun clear() {
        epoch++
        handler.removeCallbacksAndMessages(null)
        notice?.let { root.removeView(it) }
        notice = null
        hiddenErrorPage?.visibility = View.VISIBLE
        hiddenErrorPage = null
    }

    fun begin(url: String?, fromCallback: Boolean = false) {
        clear()
        earlyError = false
        started = fromCallback
        target = url?.takeIf { validHttpUrl(it) }
        if (target == null || !showReloadButton) return
        val id = epoch
        if (started) handler.postDelayed({ probe(id, 1, true) }, 8000)
        handler.postDelayed({ if (epoch == id) show("页面加载较慢") }, 15000)
    }

    fun matches(url: String?) = target == null || target?.substringBefore('#') == url?.substringBefore('#')

    fun committed(url: String?) {
        if (target != null && matches(url) && notice == null) probe(epoch, 3, false)
    }

    fun ready() {
        clear()
        reveal()
    }

    private fun probe(id: Int, remaining: Int, late: Boolean) {
        if (epoch != id) return
        page().evaluateJavascript("""(function(){var b=document.body;if(!b)return false;if(b.innerText.trim())return true;var a=b.querySelectorAll('img,svg,canvas,video,iframe,input,textarea,button,[role=img]');for(var i=0;i<Math.min(40,a.length);i++){if(a[i].getClientRects().length)return true}return false})()""") { result ->
            if (epoch != id) return@evaluateJavascript
            if (result == "true") ready()
            else if (remaining > 0) {
                handler.postDelayed({ probe(id, remaining - 1, late) }, if (late) 2000L else 200L)
            } else if (late) show("页面暂无内容")
        }
    }

    fun failed(url: String?, systemError: Boolean = false) {
        if (matches(url) && target != null) {
            earlyError = !started
            val hideDefault = systemError || hiddenErrorPage != null
            show("页面加载失败")
            // 网络错误页可能直接展示完整 URL。HTTP 有正文时保留业务错误页。
            if (showReloadButton && hideDefault) hiddenErrorPage = page().apply { visibility = View.INVISIBLE }
        }
    }

    fun rendererGone() = show("页面已停止运行")

    private fun show(message: String) {
        clear()
        reveal()
        if (!showReloadButton) return
        val ctx = root.context
        fun dp(value: Int) = (value * ctx.resources.displayMetrics.density + 0.5f).toInt()
        fun action(title: String, onTap: () -> Unit) = Button(ctx).apply {
            background = null
            if (android.os.Build.VERSION.SDK_INT >= 21) stateListAnimator = null
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(48)
            setPadding(dp(8), 0, dp(8), 0)
            gravity = Gravity.CENTER
            if (android.os.Build.VERSION.SDK_INT >= 21) letterSpacing = 0f
            textSize = 15f
            text = title
            setTextColor(Color.rgb(0, 122, 255))
            setOnClickListener { onTap() }
        }
        val row = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER
            addView(TextView(ctx).apply {
                text = message
                textSize = 15f
                setPadding(0, 0, dp(8), 0)
                setTextColor(Color.rgb(34, 34, 34))
            })
        }
        target?.let { address ->
            row.addView(action("重新打开") {
                clear()
                reopen(address)
            })
        }
        row.addView(action("关闭提示") { clear() })
        notice = row
        root.addView(row, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(64)
        })
    }
}
