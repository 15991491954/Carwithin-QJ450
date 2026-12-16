package com.example.carwithin

/** Recoverable fallback and empty counters must not replace the real session stop reason. */
internal fun finalInstrumentFailure(message: String): String? = when {
    message.contains("本次投屏改用兼容方式") -> null
    message.contains("失败自动改用兼容") -> null
    message.startsWith("YUV→位图") -> null
    message.contains("次连接失败") || message.contains("重试") -> null
    message.startsWith("✖ ") || listOf("失败", "异常", "超时", "错误", "被占用").any { message.contains(it) } -> message
    else -> null
}
