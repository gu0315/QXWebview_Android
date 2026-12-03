package com.jd.plugins

/**
 * 宿主代理的增量扩展:自定义方法支持多次回传中间状态(如 进行中 → 已完成 的状态流转)。
 *
 * 兼容说明:
 * - 新增接口,[QXWebViewHostDelegate] 不变;只实现旧接口的宿主行为完全不变。
 * - 宿主实现本接口后,H5 调用时传了 progress 的自定义方法(除 openPage)走
 *   [webViewRequestCustomMethodWithProgress];没传 progress 的(含旧 H5)仍走 [webViewRequestCustomMethod]。
 * - H5 需用回调式 JDBridge.callNative({ ..., progress, success, error }),
 *   且 JDBridge.js 为会上报 hasProgress 的新版,才能收到中间状态。
 */
interface QXWebViewHostProgressDelegate : QXWebViewHostDelegate {

    /**
     * SDK 请求调用宿主 APP 的自定义方法(支持回传中间状态)
     *
     * @param methodName 方法名
     * @param params 方法参数(可选)
     * @param progress 回传中间状态,可调用多次,H5 的 progress 回调收到;completion 之后再调会被忽略
     * @param completion 最终结果,只认第一次调用,调用后本次调用结束
     *
     * progress / completion 均可在任意线程调用,SDK 内部切主线程执行 JS。
     */
    fun webViewRequestCustomMethodWithProgress(
        methodName: String,
        params: Map<String, Any?>?,
        progress: (Any?) -> Unit,
        completion: (Any?) -> Unit
    )
}
