package com.example.carwithin

/** Short status shown beside the background-activity settings shortcut. */
internal fun backgroundActivityStatusLabel(unrestricted: Boolean): String =
    if (unrestricted) "已不受电池优化限制" else "建议设为不限制"
