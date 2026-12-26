package com.jd.hybrid

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/** 单独的右侧按钮组。异步图片只更新当次创建的控件。 */
internal class QXNavigationActions(context: Context) : LinearLayout(context) {
    private fun dp(n: Int) = (resources.displayMetrics.density * n).roundToInt()

    fun bind(actions: List<QXRightButton>, dispatch: (String) -> Unit): Int {
        removeAllViews()
        val visible = actions.filter { it.style.visible }
        val width = if (visible.size == 1) 96 else 56
        for (action in visible) {
            val style = action.style
            val color = Color.parseColor(style.backColor)
            val frame = FrameLayout(context)
            val row = LinearLayout(context).apply { gravity = Gravity.CENTER }
            val iconSize = dp(style.backIconSize)
            if (action.loading) {
                val spinner = ProgressBar(context)
                if (android.os.Build.VERSION.SDK_INT >= 21) {
                    spinner.indeterminateTintList = android.content.res.ColorStateList.valueOf(color)
                }
                row.addView(spinner, dp(18), dp(18))
            } else if (action.icon.isNotEmpty()) {
                val symbol = when (action.icon) {
                    "help" -> "?"
                    "refresh" -> "↻"
                    else -> "•••"
                }
                val holder = FrameLayout(context)
                holder.addView(TextView(context).apply {
                    text = symbol
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    setTextColor(color)
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, iconSize * if (symbol == "•••") .52f else .85f)
                    if (symbol == "?") background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setStroke(dp(1), color)
                    }
                })
                val image = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
                holder.addView(image)
                if (style.image != null) {
                    holder.getChildAt(0).visibility = GONE
                    image.setImageBitmap(style.image)
                } else style.pendingIcon?.let { url ->
                    val target = WeakReference(image)
                    QXNavigationIcon.load(url) { bitmap ->
                        val view = target.get()
                        if (view != null && bitmap != null) {
                            (view.parent as? FrameLayout)?.getChildAt(0)?.visibility = GONE
                            view.setImageBitmap(bitmap)
                        }
                    }
                }
                row.addView(holder, iconSize, iconSize)
            }
            if (style.backText.isNotEmpty() && !action.loading) {
                row.addView(TextView(context).apply {
                    text = style.backText
                    setTextColor(color)
                    textSize = style.backTextSize.toFloat()
                    setSingleLine()
                    ellipsize = TextUtils.TruncateAt.END
                    if (action.icon.isNotEmpty()) setPaddingRelative(dp(2), 0, 0, 0)
                })
            }
            frame.addView(row, FrameLayout.LayoutParams(dp(width - 8), dp(48), Gravity.CENTER))
            if (action.badge.isNotEmpty() && !action.loading) {
                val dot = action.badge == "dot"
                val badge = TextView(context).apply {
                    gravity = Gravity.CENTER
                    text = if (dot) "" else action.badge
                    setTextColor(Color.WHITE)
                    textSize = 10f
                    includeFontPadding = false
                    minWidth = dp(if (dot) 7 else 15)
                    setPadding(dp(2), 0, dp(2), 0)
                    background = GradientDrawable().apply {
                        cornerRadius = dp(9).toFloat()
                        setColor(Color.rgb(218, 36, 52))
                    }
                }
                frame.addView(badge, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT,
                    dp(if (dot) 7 else 15), Gravity.END or Gravity.TOP).apply { topMargin = dp(2) })
            }
            frame.contentDescription = style.backText.ifBlank { action.id }
            frame.setOnClickListener { dispatch(action.id) }
            frame.isEnabled = action.enabled && !action.loading
            frame.alpha = if (action.enabled) 1f else .45f
            addView(frame, dp(width), dp(48))
        }
        return dp(width * visible.size)
    }
}
