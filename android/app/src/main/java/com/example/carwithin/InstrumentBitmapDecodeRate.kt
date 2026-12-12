package com.example.carwithin

/** Bounds only QJ 450's CPU-heavy bitmap conversion to the instrument output frame rate. */
internal fun instrumentBitmapDecodeFps(model: InstrumentModel): Int =
    if (model == InstrumentModel.QJ_SAISAI450_5) model.profile?.fps()?.coerceIn(1, 30) ?: 30 else 60
