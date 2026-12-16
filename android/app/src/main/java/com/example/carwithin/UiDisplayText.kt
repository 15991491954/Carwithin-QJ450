package com.example.carwithin

internal fun instrumentStatusText(connecting: Boolean, connected: Boolean, outputRunning: Boolean): String = when {
    connecting -> "正在连接仪表"
    outputRunning && connected -> "仪表投屏中"
    connected -> "仪表已连接"
    else -> "尚未连接仪表"
}

internal fun filterInstrumentBrands(
    brands: List<Pair<String, List<String>>>,
    query: String,
): List<Pair<String, List<String>>> {
    val search = query.trim()
    if (search.isEmpty()) return brands
    return brands.mapNotNull { (brand, models) ->
        val matchingModels = models.filter { it.contains(search, ignoreCase = true) }
        when {
            brand.contains(search, ignoreCase = true) -> brand to models
            matchingModels.isNotEmpty() -> brand to matchingModels
            else -> null
        }
    }
}

internal fun moveBatteryField(fields: List<BatteryField>, fromIndex: Int, toIndex: Int): List<BatteryField> {
    if (fromIndex !in fields.indices || toIndex !in fields.indices || fromIndex == toIndex) return fields
    return fields.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
}
