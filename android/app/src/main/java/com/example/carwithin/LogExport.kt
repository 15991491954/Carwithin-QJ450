package com.example.carwithin

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/** 通过现有的 updates FileProvider 把导出的日志 zip 交给其它应用保存或发送。 */
internal object LogExport {
    fun share(context: Context, file: File) {
        check(file.isFile) { "日志导出文件不存在" }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/zip")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "CarWithin Dev 运行日志")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "导出 CarWithin Dev 日志")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
