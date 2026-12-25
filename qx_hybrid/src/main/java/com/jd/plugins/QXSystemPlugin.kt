package com.jd.plugins

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import com.jd.jdbridge.base.IBridgeCallback
import com.jd.jdbridge.base.IBridgeWebView
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.concurrent.thread

internal class QXSystemPlugin : QXPagePlugin("QXSystemPlugin") {
    private var screen: View? = null
    private var saving: IBridgeCallback? = null
    private var unregister: (() -> Unit)? = null
    private val brightnessOwner = Any()
    private var brightnessWindow: Window? = null
    private var sharing: IBridgeCallback? = null
    private var choosing: IBridgeCallback? = null
    private var closeContacts: (() -> Unit)? = null

    override fun handle(webView: IBridgeWebView, context: Context, action: String, params: String?,
                        callback: IBridgeCallback) {
        val input = runCatching { JSONObject(params ?: "{}") }.getOrNull()
        when (action) {
            "setClipboardData" -> {
                val data = input?.opt("data") as? String
                if (data.isNullOrBlank() || data.length > 65536) return invalid(callback)
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("", data))
            }
            "share" -> {
                val text = input?.opt("text") as? String
                if (text.isNullOrBlank() || text.length > 65536) return invalid(callback)
                val activity = findActivity(context)
                if (activity == null || activity.isFinishing || activity.isDestroyed) {
                    callback.onError(QXBridgeError.unsupported("页面无法分享"))
                    return
                }
                val title = input.opt("title") as? String
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                    putExtra(Intent.EXTRA_SUBJECT, title)
                }
                activity.startActivity(Intent.createChooser(intent, title))
            }
            "setKeepScreenOn" -> {
                val keep = input?.opt("keepScreenOn") as? Boolean ?: return invalid(callback)
                val view = webView.view ?: return invalid(callback)
                if (!keep) releaseScreen()
                else if (!view.keepScreenOn) {
                    view.keepScreenOn = true
                    screen = view
                }
            }
            "saveImageToAlbum" -> {
                val data = input?.opt("base64") as? String ?: return invalid(callback)
                if (data.isEmpty() || data.length > 6990540) return invalid(callback)
                if (saving != null) {
                    callback.onError(QXBridgeError.failure("已有图片正在保存"))
                    return
                }
                saving = callback
                save(context, data, callback)
                return
            }
            "getScreenBrightness" -> {
                val window = findActivity(context)?.window ?: return unsupported(callback)
                callback.onSuccess(JSONObject().put("value", QXWindowBrightness.current(window)))
                return
            }
            "setScreenBrightness" -> {
                val value = (input?.opt("value") as? Number)?.toDouble() ?: return invalid(callback)
                if (value != -1.0 && value !in 0.0..1.0) return invalid(callback)
                val window = findActivity(context)?.window ?: return unsupported(callback)
                if (value < 0) releaseBrightness()
                else {
                    QXWindowBrightness.hold(window, brightnessOwner, value.toFloat())
                    brightnessWindow = window
                }
            }
            "vibrate" -> {
                val duration = when (input?.opt("type")) {
                    "short" -> 30L
                    "long" -> 400L
                    else -> return invalid(callback)
                }
                val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                if (vibrator?.hasVibrator() != true) return unsupported(callback)
                if (Build.VERSION.SDK_INT >= 26) {
                    vibrator.vibrate(VibrationEffect.createOneShot(duration, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(duration)
                }
            }
            "shareImage" -> {
                val data = input?.opt("base64") as? String ?: return invalid(callback)
                if (data.isEmpty() || data.length > 6990540) return invalid(callback)
                if (sharing != null) {
                    callback.onError(QXBridgeError.failure("已有图片正在分享"))
                    return
                }
                sharing = callback
                shareImage(context, data, input.opt("title") as? String, callback)
                return
            }
            "chooseContact" -> {
                if (choosing != null) {
                    callback.onError(QXBridgeError.failure("已打开联系人选择"))
                    return
                }
                chooseContact(context, callback)
                return
            }
            else -> {
                callback.onError(QXBridgeError.unsupported())
                return
            }
        }
        success(callback)
    }

    private fun success(callback: IBridgeCallback) = callback.onSuccess(JSONObject().put("success", true))
    private fun invalid(callback: IBridgeCallback) = callback.onError(QXBridgeError.invalidParams("参数无效"))
    private fun unsupported(callback: IBridgeCallback) = callback.onError(QXBridgeError.unsupported())

    // 仅释放本页主动设置的标记。View 不可见时 Android 自行撤销亮屏效果。
    private fun releaseScreen() {
        screen?.keepScreenOn = false
        screen = null
    }

    private fun releaseBrightness() {
        brightnessWindow?.let { QXWindowBrightness.release(it, brightnessOwner) }
        brightnessWindow = null
    }

    override fun clear() {
        releaseScreen()
        releaseBrightness()
        sharing = null
        closeContacts?.invoke()
        closeContacts = null
        choosing = null
        unregister?.invoke()
        unregister = null
        saving = null
    }

    private fun finish(callback: IBridgeCallback, error: String? = null) {
        if (saving !== callback) return
        unregister?.invoke()
        unregister = null
        saving = null
        if (error == null) success(callback) else callback.onError(error)
    }

    private class Photo(val bytes: ByteArray, val mime: String) {
        val name = "QX_" + UUID.randomUUID() + if (mime == "image/jpeg") ".jpg" else ".png"
    }

    private fun decode(data: String): Photo? {
        val raw = data.removePrefix("data:image/jpeg;base64,").removePrefix("data:image/png;base64,")
        val bytes = Base64.decode(raw, Base64.NO_WRAP)
        if (bytes.size !in 1..(5 * 1024 * 1024)) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 ||
            bounds.outMimeType !in listOf("image/jpeg", "image/png")) return null
        return Photo(bytes, bounds.outMimeType)
    }

    private fun save(context: Context, data: String, callback: IBridgeCallback) {
        val resolver = context.applicationContext.contentResolver
        thread(name = "QXSaveImage") {
            val photo = runCatching { decode(data) }.getOrNull()
            if (photo == null) {
                main.post { finish(callback, QXBridgeError.invalidParams("图片无效或超过 5 MB")) }
            } else if (Build.VERSION.SDK_INT >= 29) {
                write(callback) { insertPhoto(resolver, photo) }
            } else {
                // 旧系统由用户选择目标文件，无需宿主声明外部存储权限。
                main.post {
                    if (saving !== callback) return@post
                    val activity = findActivity(context) as? ComponentActivity
                    if (activity == null || activity.isFinishing || activity.isDestroyed) {
                        finish(callback, QXBridgeError.unsupported("页面无法打开保存对话框"))
                        return@post
                    }
                    try {
                        val launcher = activity.activityResultRegistry.register(
                            "qx-save-" + UUID.randomUUID(), ActivityResultContracts.CreateDocument(photo.mime)
                        ) { uri ->
                            if (saving !== callback) return@register
                            if (uri == null) finish(callback, QXBridgeError.cancelled("已取消保存"))
                            else thread(name = "QXSaveImage") {
                                write(callback) { writeBytes(resolver, uri, photo) }
                            }
                        }
                        unregister = { launcher.unregister() }
                        launcher.launch(photo.name)
                    } catch (_: Exception) {
                        finish(callback, QXBridgeError.failure("无法打开保存对话框"))
                    }
                }
            }
        }
    }

    private fun write(callback: IBridgeCallback, operation: () -> Unit) {
        val error = try {
            operation()
            null
        } catch (_: SecurityException) {
            QXBridgeError.noPermission("没有写入权限")
        } catch (_: Exception) {
            QXBridgeError.failure("保存图片失败")
        }
        main.post { finish(callback, error) }
    }

    private fun shareImage(context: Context, data: String, title: String?, callback: IBridgeCallback) {
        val app = context.applicationContext
        thread(name = "QXShareImage") {
            val photo = runCatching { decode(data) }.getOrNull()
            val uri = photo?.let { runCatching { cacheForShare(app, it) }.getOrNull() }
            main.post {
                if (sharing !== callback) return@post
                sharing = null
                val activity = findActivity(context)
                when {
                    photo == null -> callback.onError(QXBridgeError.invalidParams("图片无效或超过 5 MB"))
                    uri == null -> callback.onError(QXBridgeError.failure("图片写入失败"))
                    activity == null || activity.isFinishing || activity.isDestroyed ->
                        callback.onError(QXBridgeError.unsupported("页面无法分享"))
                    else -> try {
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = photo.mime
                            putExtra(Intent.EXTRA_STREAM, uri)
                            putExtra(Intent.EXTRA_SUBJECT, title)
                            clipData = ClipData.newRawUri("", uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        activity.startActivity(Intent.createChooser(intent, title))
                        success(callback)
                    } catch (_: Exception) {
                        callback.onError(QXBridgeError.failure("系统调用失败"))
                    }
                }
            }
        }
    }

    // 接收方可能在页面关闭后才读取，文件留到之后的分享再清理。
    private fun cacheForShare(context: Context, photo: Photo): Uri {
        val dir = File(context.cacheDir, "qx_share").apply { mkdirs() }
        val expired = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        dir.listFiles()?.forEach { if (it.lastModified() < expired) it.delete() }
        val file = File(dir, photo.name)
        file.writeBytes(photo.bytes)
        return FileProvider.getUriForFile(context, context.packageName + ".qxfileprovider", file)
    }

    private fun chooseContact(context: Context, callback: IBridgeCallback) {
        val activity = findActivity(context) as? ComponentActivity
        if (activity == null || activity.isFinishing || activity.isDestroyed) return unsupported(callback)
        choosing = callback
        val resolver = context.applicationContext.contentResolver
        try {
            val launcher = activity.activityResultRegistry.register(
                "qx-contact-" + UUID.randomUUID(), ActivityResultContracts.StartActivityForResult()
            ) { result ->
                val uri = result.data?.data
                if (result.resultCode != Activity.RESULT_OK || uri == null) {
                    finishContact(callback) { it.onError(QXBridgeError.cancelled("已取消选择")) }
                } else thread(name = "QXReadContact") { readContact(resolver, uri, callback) }
            }
            closeContacts = { launcher.unregister() }
            // 按号码选取时，系统只临时授权读取选中的这一条，无需通讯录权限。
            launcher.launch(Intent(Intent.ACTION_PICK).setType(Phone.CONTENT_TYPE))
        } catch (_: ActivityNotFoundException) {
            finishContact(callback) { unsupported(it) }
        } catch (_: Exception) {
            finishContact(callback) { it.onError(QXBridgeError.failure("无法打开联系人选择")) }
        }
    }

    private fun readContact(resolver: ContentResolver, uri: Uri, callback: IBridgeCallback) {
        var error = QXBridgeError.failure("读取联系人失败")
        val contact = try {
            resolver.query(uri, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), null, null, null)?.use {
                if (!it.moveToFirst()) null
                else JSONObject().put("name", it.getString(0).orEmpty()).put("phone", it.getString(1).orEmpty())
            }
        } catch (_: SecurityException) {
            error = QXBridgeError.noPermission("没有读取权限")
            null
        } catch (_: Exception) {
            null
        }
        main.post {
            finishContact(callback) { if (contact != null) it.onSuccess(contact) else it.onError(error) }
        }
    }

    private fun finishContact(callback: IBridgeCallback, reply: (IBridgeCallback) -> Unit) {
        if (choosing !== callback) return
        closeContacts?.invoke()
        closeContacts = null
        choosing = null
        reply(callback)
    }

    private fun writeBytes(resolver: ContentResolver, uri: Uri, photo: Photo) {
        checkNotNull(resolver.openOutputStream(uri)).use { it.write(photo.bytes) }
    }

    @RequiresApi(29)
    private fun insertPhoto(resolver: ContentResolver, photo: Photo) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, photo.name)
            put(MediaStore.Images.Media.MIME_TYPE, photo.mime)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        try {
            writeBytes(resolver, uri, photo)
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) == 1)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }
}
