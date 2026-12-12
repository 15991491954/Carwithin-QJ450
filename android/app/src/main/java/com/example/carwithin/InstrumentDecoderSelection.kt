package com.example.carwithin

internal fun <T : Any> decoderForEnabledOutput(enabled: Boolean, factory: () -> T): T? =
    if (enabled) factory() else null
