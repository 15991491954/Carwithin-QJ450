package com.example.carwithin

/** 赛450 仪表转码方式：自动/显卡 走 SurfaceTexture + OpenGL；兼容 = 1.0.32 的 CPU 位图路径。 */
internal enum class InstrumentTranscodeMode(val title: String) {
    AUTO("自动"), GPU("显卡"), COMPAT("兼容");

    fun next() = entries[(ordinal + 1) % entries.size]

    companion object {
        const val KEY = "instrument_transcode_mode"
        fun decode(value: String?) = entries.find { it.name == value } ?: AUTO
    }
}

/** 只有赛450 启用显卡转码；其他车型始终走原有路径。 */
internal fun usesGpuTranscode(model: InstrumentModel, mode: InstrumentTranscodeMode) =
    model == InstrumentModel.QJ_SAISAI450_5 && mode != InstrumentTranscodeMode.COMPAT

internal fun gpuFallbackMessage(step: String, error: String?) =
    "显卡转码不可用（$step：${error.orEmpty()}），本次投屏改用兼容方式"
