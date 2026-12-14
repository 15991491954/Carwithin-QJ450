package com.example.carwithin

/**
 * 编码线程发布显卡解码 Surface，CarLife 会话据此重建仪表解码器。
 * onChanged 在调用 attach/detach 的线程上同步执行：detach 返回时，解码器已不再使用旧 Surface，
 * 编码线程随后才能安全释放它。
 */
internal class GpuDecodeBridge<S : Any>(private val onChanged: (S?) -> Unit) {
    @Volatile var surface: S? = null
        private set

    fun attach(value: S) {
        synchronized(this) { surface = value }
        onChanged(value)
    }

    fun detach(value: S) {
        val changed = synchronized(this) { (surface === value).also { if (it) surface = null } }
        if (changed) onChanged(null)
    }
}
