package com.jd.plugins

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import org.json.JSONObject

/** 只读系统开关，不持有 BLE 连接或修改扫描状态。 */
internal class QXBluetoothStatePlugin :
    QXStatusPlugin("QXBluetoothStatePlugin", "BluetoothAdapterState") {

    companion object {
        fun readState(context: Context): String {
            val permission = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT
                             else Manifest.permission.BLUETOOTH
            if (ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException("Bluetooth permission required")
            }
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            return when (manager?.adapter?.state) {
                null -> "unsupported"
                BluetoothAdapter.STATE_ON -> "on"
                BluetoothAdapter.STATE_OFF -> "off"
                else -> "unknown"
            }
        }
    }

    override fun snapshot(context: Context): JSONObject {
        val state = readState(context)
        return JSONObject().put("state", state).put("available", state == "on")
    }

    override fun observe(context: Context, changed: () -> Unit): () -> Unit {
        val listener = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
                val value = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (value == BluetoothAdapter.STATE_ON || value == BluetoothAdapter.STATE_OFF) changed()
            }
        }
        // 蓝牙广播由独立系统进程发送，只把广播用作刷新信号，实际值重新读取。
        ContextCompat.registerReceiver(context, listener, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED)
        return { context.unregisterReceiver(listener) }
    }
}
