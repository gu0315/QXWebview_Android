package com.jd.plugins

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import org.json.JSONObject

/** 监听整个应用，宿主内部 Activity 切换不会被误报成回到前台。 */
internal class QXAppStatePlugin : QXStatusPlugin("QXAppStatePlugin", "AppState", "getAppState") {
    private val lifecycle get() = ProcessLifecycleOwner.get().lifecycle

    override fun snapshot(context: Context): JSONObject {
        val active = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        return JSONObject().put("isForeground", active)
            .put("state", if (active) "foreground" else "background")
    }

    override fun observe(context: Context, changed: () -> Unit): () -> Unit {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START || event == Lifecycle.Event.ON_STOP) changed()
        }
        lifecycle.addObserver(observer)
        return { lifecycle.removeObserver(observer) }
    }
}
