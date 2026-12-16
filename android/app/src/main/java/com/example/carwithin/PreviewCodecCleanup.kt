package com.example.carwithin

/** Runs both codec cleanup operations and returns their failures without throwing into the caller. */
internal fun cleanupPreviewCodec(stop: () -> Unit, release: () -> Unit): List<Exception> {
    val failures = mutableListOf<Exception>()
    try {
        stop()
    } catch (failure: Exception) {
        failures += failure
    }
    try {
        release()
    } catch (failure: Exception) {
        failures += failure
    }
    return failures
}
