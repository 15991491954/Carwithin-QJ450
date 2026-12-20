package com.example.carwithin

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast

internal object CarLifeStore {
    const val SEARCH_URI = "market://search?q=CarLife"
    val STORE_PACKAGES = listOf(
        "com.xiaomi.market",
        "com.heytap.market",
        "com.oppo.market",
        "com.bbk.appstore",
        "com.huawei.appmarket",
        "com.hihonor.appmarket",
        "com.sec.android.app.samsungapps",
        "com.android.vending",
    )

    fun open(activity: Activity) {
        val search = Intent(Intent.ACTION_VIEW, Uri.parse(SEARCH_URI))
        if (runCatching { activity.startActivity(search) }.isSuccess) return
        for (name in STORE_PACKAGES) {
            val intent = activity.packageManager.getLaunchIntentForPackage(name) ?: continue
            if (runCatching { activity.startActivity(intent) }.isSuccess) {
                Toast.makeText(activity, "请在应用商店中搜索 CarLife 并安装", Toast.LENGTH_LONG).show()
                return
            }
        }
        Toast.makeText(activity, "请打开手机应用商店搜索 CarLife 并安装", Toast.LENGTH_LONG).show()
    }
}
