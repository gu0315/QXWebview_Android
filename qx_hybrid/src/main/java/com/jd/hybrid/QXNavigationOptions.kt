package com.jd.hybrid

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.jd.plugins.validHttpUrl
import org.json.JSONObject

/** 仅新协议启用。先校验整个增量，失败时不改变当前页。 */
internal data class QXNavigationOptions(
    val visible: Boolean = true,
    val title: String = "",
    val titleColor: String = "#191919",
    val backgroundColor: String = "#FFFFFF",
    val statusBarColor: String = "follow",
    val statusBarStyle: String = "auto",
    val backIconSize: Int = 20,
    val backTextSize: Int = 16,
    val backText: String = "",
    val backVisible: Boolean = true,
    val backAction: String = "back",
    val backIcon: String = "arrow",
    val image: Bitmap? = null,
    val backColor: String = "#191919"
) {
    val resolvedStatusColor: Int
        get() = android.graphics.Color.parseColor(if (statusBarColor == "follow") backgroundColor else statusBarColor)

    val darkStatusText: Boolean
        get() = when (statusBarStyle) {
            "auto" -> androidx.core.graphics.ColorUtils.calculateLuminance(resolvedStatusColor) > 0.17912878475
            else -> statusBarStyle == "dark"
        }

    fun merge(fields: JSONObject?): QXNavigationOptions? {
        if (fields == null || fields.length() == 0) return null
        var bitmap = image
        for (key in fields.keys()) {
            val value = fields.get(key)
            if ((key == "visible" || key == "backVisible") && value is Boolean) continue
            if (key == "backIconSize" || key == "backTextSize") {
                val max = if (key == "backIconSize") 32 else 20
                if (value !is Number || value.toInt() !in 12..max || value.toDouble() != value.toInt().toDouble()) return null
                continue
            }
            if (value !is String) return null
            when (key) {
                "title" -> if (value.length > 128) return null
                "backText" -> if (value.length > 16) return null
                "backAction" -> if (value !in listOf("back", "close", "custom")) return null
                "backIcon" -> bitmap = when {
                    value in listOf("arrow", "close", "none") -> null
                    isRemoteIcon(value) -> if (value == backIcon) image else QXNavigationIcon.cached(value)
                    else -> decodeIcon(value) ?: return null
                }
                "statusBarStyle" -> if (value !in listOf("auto", "dark", "light")) return null
                "statusBarColor" -> if (value != "follow" && !value.matches(Regex("#[0-9a-fA-F]{6}"))) return null
                "backgroundColor", "titleColor", "backColor" ->
                    if (!value.matches(Regex("#[0-9a-fA-F]{6}"))) return null
                else -> return null
            }
        }
        return copy(
            visible = fields.optBoolean("visible", visible), title = fields.optString("title", title),
            titleColor = fields.optString("titleColor", titleColor),
            statusBarColor = fields.optString("statusBarColor", statusBarColor),
            statusBarStyle = fields.optString("statusBarStyle", statusBarStyle),
            backgroundColor = fields.optString("backgroundColor", backgroundColor),
            backIconSize = fields.optInt("backIconSize", backIconSize),
            backTextSize = fields.optInt("backTextSize", backTextSize),
            backText = fields.optString("backText", backText), backColor = fields.optString("backColor", backColor),
            backVisible = fields.optBoolean("backVisible", backVisible), backAction = fields.optString("backAction", backAction),
            backIcon = fields.optString("backIcon", backIcon), image = bitmap
        ).takeUnless { it.backVisible && it.backIcon == "none" && it.backText.isBlank() }
    }

    /** 还没下载好的远程图标地址。此时先显示默认箭头。 */
    val pendingIcon: String?
        get() = backIcon.takeIf { image == null && isRemoteIcon(it) }

    private fun isRemoteIcon(value: String): Boolean = value.length <= 2048 && validHttpUrl(value)

    private fun decodeIcon(value: String): Bitmap? {
        val prefix = "data:image/png;base64,"
        if (!value.startsWith(prefix) || value.length > prefix.length + 21848) return null
        val raw = value.removePrefix(prefix)
        if (raw.length % 4 != 0 || !raw.matches(Regex("[A-Za-z0-9+/]+={0,2}"))) return null
        val bytes = runCatching { Base64.decode(raw, Base64.NO_WRAP) }.getOrNull() ?: return null
        if (bytes.size !in 1..16384) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outMimeType != "image/png" || bounds.outWidth !in 1..128 || bounds.outHeight !in 1..128) return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }
}
