package com.jd.plugins

import android.Manifest
import android.os.Build
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

internal fun bleConnectPermission(sdk: Int): String =
    if (sdk >= Build.VERSION_CODES.S) Manifest.permission.BLUETOOTH_CONNECT
    else Manifest.permission.BLUETOOTH

// Android-BLE 的描述符失败回调只有设备和状态码，每台设备只允许一个在途写入。
internal class BleNotificationWrites<T : Any> {
    private val pending = ConcurrentHashMap<String, Request>()

    inner class Request(
        private val address: String,
        val descriptor: T,
        complete: (Int) -> Unit
    ) {
        private val callback = AtomicReference<((Int) -> Unit)?>(complete)

        // 超时只结束 JS 请求。底层写入无法取消，等结果或断开后才放行同设备的新请求。
        fun timeout(status: Int) {
            callback.getAndSet(null)?.invoke(status)
        }

        fun finish(status: Int) {
            val result = callback.getAndSet(null)
            pending.remove(address, this)
            result?.invoke(status)
        }
    }

    fun begin(address: String, descriptor: T, complete: (Int) -> Unit): Request? {
        val request = Request(address, descriptor, complete)
        return if (pending.putIfAbsent(address, request) == null) request else null
    }

    fun isPending(address: String) = pending.containsKey(address)

    fun succeeded(address: String, descriptor: T) {
        pending[address]?.takeIf { it.descriptor === descriptor }?.finish(0)
    }

    fun failed(address: String, status: Int) {
        pending[address]?.finish(status)
    }
}
