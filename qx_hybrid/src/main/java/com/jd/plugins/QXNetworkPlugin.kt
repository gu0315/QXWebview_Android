package com.jd.plugins

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference

@Suppress("DEPRECATION")
internal class QXNetworkPlugin : QXStatusPlugin("QXNetworkPlugin", "NetworkStatus", "getNetworkStatus") {
    // 当前监听收到 onLost 的网络。系统先发通知、后更新默认网络，期间 activeNetwork 仍可能返回它。
    private var lost = AtomicReference<Network?>()

    private fun manager(context: Context) =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    override fun snapshot(context: Context): JSONObject {
        val cm = manager(context)
        val type = if (Build.VERSION.SDK_INT >= 23) {
            val caps = cm.activeNetwork?.takeIf { it != lost.get() }?.let { cm.getNetworkCapabilities(it) }
            when {
                caps == null -> "none"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                else -> "other"
            }
        } else {
            when (cm.activeNetworkInfo?.takeIf { it.isConnected }?.type) {
                null -> "none"
                ConnectivityManager.TYPE_WIFI -> "wifi"
                ConnectivityManager.TYPE_MOBILE -> "cellular"
                ConnectivityManager.TYPE_ETHERNET -> "ethernet"
                else -> "other"
            }
        }
        return JSONObject().put("isConnected", type != "none").put("networkType", type)
    }

    override fun observe(context: Context, changed: () -> Unit): () -> Unit {
        if (Build.VERSION.SDK_INT >= 24) {
            val cm = manager(context)
            // 每次订阅独立记录，解绑后迟到的回调不会影响后续查询。
            val lost = AtomicReference<Network?>()
            val listener = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    lost.set(null)
                    changed()
                }
                override fun onLost(network: Network) {
                    lost.set(network)
                    changed()
                }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = changed()
            }
            cm.registerDefaultNetworkCallback(listener)
            this.lost = lost
            return {
                this.lost = AtomicReference()
                cm.unregisterNetworkCallback(listener)
            }
        }
        val listener = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = changed()
        }
        ContextCompat.registerReceiver(context, listener, IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        return { context.unregisterReceiver(listener) }
    }
}
