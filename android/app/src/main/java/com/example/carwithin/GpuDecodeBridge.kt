package com.example.carwithin

/**
 * 编码线程发布显卡解码 Surface，CarLife 会话据此重建仪表解码器。
 * onChanged 在调用 attach/detach 的线程上同步执行：detach 返回时，解码器已不再使用旧 Surface，
 * 编码线程随后才能安全释放它。
 */
internal class GpuDecodeBridge<S : Any>(private val onChanged: (S?) -> Unit) {
    @Volatile var surface: S? = null
        private set
    private var failure: String? = null // 由 this 保护

    fun attach(value: S) {
        synchronized(this) { surface = value; failure = null }
        onChanged(value)
    }

    fun detach(value: S) {
        val changed = synchronized(this) { (surface === value).also { if (it) { surface = null; failure = null } } }
        if (changed) onChanged(null)
    }

    /**
     * 仪表解码器在 value 上失败时由 CarLife 接收线程调用。返回 true 表示失败已登记，编码线程下一轮会读到。
     * value 已被撤回，或当前 Surface 已有未读的失败时返回 false。
     */
    fun reportFailure(value: S, message: String): Boolean = synchronized(this) {
        (surface === value && failure == null).also { if (it) failure = message }
    }

    /** 编码线程每轮读取一次，读出后清空。 */
    fun takeFailure(): String? = synchronized(this) { failure.also { failure = null } }
}
