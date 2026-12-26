package com.jd.hybrid

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.jd.plugins.validHttpUrl

/** 只检查当前主文档。提示默认显示，打开方可关闭。 */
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
    private var shown = false
    // 提示期间仍在等内容，内容出现后自动收起。加载失败的提示不自动收起。
    private var waiting = false
    private var lastGone = 0L
    private var reopenOnResume = false

    fun failedBeforeStart(url: String?): Boolean {
        val alreadyFailed = earlyError && matches(url)
        earlyError = false
        return alreadyFailed
    }

    fun clear() {
        epoch++
        handler.removeCallbacksAndMessages(null)
        waiting = false
        notice?.let {
            root.removeView(it)
            setPageBottom(0)
        }
        notice = null
        hiddenErrorPage?.visibility = View.VISIBLE
        hiddenErrorPage = null
    }

    fun begin(url: String?, fromCallback: Boolean = false) {
        clear()
        earlyError = false
        started = fromCallback
        shown = false
        reopenOnResume = false
        target = url?.takeIf { validHttpUrl(it) }
        if (target == null || !showReloadButton) return
        val id = epoch
        if (started) handler.postDelayed({ probe(id, 1, true) }, 8000)
        handler.postDelayed({ if (epoch == id) show("页面加载较慢", untilContent = true) }, 15000)
    }

    fun matches(url: String?) = target == null || target?.substringBefore('#') == url?.substringBefore('#')

    fun committed(url: String?) {
        if (target == null || !matches(url)) return
        shown = true
        if (notice == null) probe(epoch, 3, false) else if (waiting) waitForContent(epoch)
    }

    fun ready() {
        clear()
        reveal()
    }

    private fun probe(id: Int, remaining: Int, late: Boolean) {
        if (epoch != id) return
        page().evaluateJavascript(CONTENT_CHECK) { result ->
            if (epoch != id) return@evaluateJavascript
            if (result == "true") ready()
            else if (remaining > 0) {
                handler.postDelayed({ probe(id, remaining - 1, late) }, if (late) 2000L else 200L)
            } else if (late) show("页面暂无内容", untilContent = true)
        }
    }

    private fun waitForContent(id: Int) {
        handler.postDelayed({
            if (epoch == id) page().evaluateJavascript(CONTENT_CHECK) { result ->
                if (epoch != id) return@evaluateJavascript
                if (result == "true") ready() else waitForContent(id)
            }
        }, 2000)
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

    /** 先自动重新打开。后台页等回到前台再加载，短时间内再次退出则停下并提示，避免循环。 */
    fun rendererGone(foreground: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val repeated = lastGone != 0L && now - lastGone < 10000
        lastGone = now
        if (repeated || target == null) {
            show("页面已停止运行")
            return
        }
        clear()
        reveal()
        if (foreground) target?.let(reopen) else reopenOnResume = true
    }

    fun resumed() {
        if (reopenOnResume) target?.let(reopen)
    }

    // 提示占用网页下方的独立区域，不遮挡页面底部的按钮。
    private fun setPageBottom(margin: Int) {
        val view = page()
        view.layoutParams = (view.layoutParams as FrameLayout.LayoutParams).apply { bottomMargin = margin }
    }

    private fun systemBottom(): Int {
        val bars = ViewCompat.getRootWindowInsets(root)?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        val position = IntArray(2)
        root.getLocationInWindow(position)
        return (position[1] + root.height - (root.rootView.height - bars)).coerceIn(0, bars)
    }

    private fun show(message: String, untilContent: Boolean = false) {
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
            setBackgroundColor(Color.WHITE)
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
        val inset = systemBottom()
        row.setPadding(0, 0, 0, inset)
        root.addView(row, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(52) + inset, Gravity.BOTTOM))
        setPageBottom(dp(52) + inset)
        waiting = untilContent
        if (waiting && (shown || (started && android.os.Build.VERSION.SDK_INT < 23))) waitForContent(epoch)
    }

    private companion object {
        // 只返回是否有可见内容，不读取页面数据。
        // 直接打开的图片、文本等文件没有网页结构，视为已有内容。
        const val CONTENT_CHECK = """(function(){var t=document.contentType;if(t&&t.indexOf('html')<0)return true;var b=document.body;if(!b)return false;if(b.innerText.trim())return true;var a=b.querySelectorAll('img,svg,canvas,video,iframe,input,textarea,button,[role=img]');for(var i=0;i<Math.min(40,a.length);i++){if(a[i].getClientRects().length)return true}a=b.querySelectorAll('*');for(i=0;i<Math.min(200,a.length);i++){if(a[i].shadowRoot&&a[i].getClientRects().length)return true}return false})()"""
    }
}
