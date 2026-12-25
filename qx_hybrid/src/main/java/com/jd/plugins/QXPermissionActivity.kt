package com.jd.plugins

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * 系统只允许同一 Activity 同时发起一组权限申请。新插件用单独的透明 Activity，
 * 避免让旧蓝牙或扫码收到空授权结果，也不占用宿主的 ClosureRegistry。
 */
internal class QXPermissionActivity : ComponentActivity() {
    companion object {
        const val EXTRA_PERMISSIONS = "com.jd.plugins.permissions"
    }

    private val launcher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // 拒绝也是一次有效决策。由调用方重查实际权限，空回包按取消处理。
        setResult(if (it.isNotEmpty()) RESULT_OK else RESULT_CANCELED)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val permissions = intent.getStringArrayExtra(EXTRA_PERMISSIONS)
        if (permissions.isNullOrEmpty()) {
            finish()
            return
        }
        try {
            launcher.launch(permissions)
        } catch (_: Exception) {
            finish()
        }
    }
}
