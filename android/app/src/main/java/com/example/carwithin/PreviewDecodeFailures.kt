package com.example.carwithin

/** 手机预览解码连续失败计数。达到上限后停用预览解码，换新 Surface 时恢复。在会话锁内使用。 */
internal class PreviewDecodeFailures(private val limit: Int = 3) {
    var consecutive = 0
        private set
    val disabled: Boolean get() = consecutive >= limit

    /** 返回 true 表示这次失败使预览解码停用。 */
    fun onFailure(): Boolean = ++consecutive == limit
    fun onSuccess() { consecutive = 0 }

    /**
     * 预览 Surface 变化。移除 Surface（null）时保持计数，停用状态延续到新 Surface 到来。
     * 返回 true 表示新 Surface 到来前预览解码处于停用状态，此时已恢复。
     */
    fun onSurfaceChanged(hasSurface: Boolean): Boolean {
        if (!hasSurface) return false
        val wasDisabled = disabled
        consecutive = 0
        return wasDisabled
    }
}
