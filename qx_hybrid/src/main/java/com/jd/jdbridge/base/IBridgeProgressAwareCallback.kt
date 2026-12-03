package com.jd.jdbridge.base

/**
 * 能区分 H5 本次调用是否传了 progress 回调的 callback。
 * 单独成接口,不改 [IBridgeProgressCallback],避免影响已实现它的业务代码。
 */
internal interface IBridgeProgressAwareCallback : IBridgeProgressCallback {
    /** 对应报文 hasProgress;旧 H5 不带该字段,恒为 false */
    val acceptsProgress: Boolean
}
