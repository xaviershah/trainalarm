package com.trainalarm.app.fieldlog

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/** Debug builds only: the field log lives in `filesDir/field-log.txt`. */
object FieldLogEntry {
    @Volatile private var instance: FieldLog? = null

    private fun log(context: Context): FieldLog = instance ?: synchronized(this) {
        instance ?: FieldLog(File(context.applicationContext.filesDir, "field-log.txt")).also { instance = it }
    }

    fun create(context: Context): FieldLogSink? = log(context)

    /** True when the file `filesDir/expire-access-token` exists (`adb shell run-as com.trainalarm.app touch files/expire-access-token`). */
    fun expireFirstAccessToken(context: Context): Boolean = File(context.filesDir, "expire-access-token").exists()

    fun clear(context: Context) = log(context).clear()

    fun share(context: Context) {
        val file = log(context).file
        if (!file.exists()) file.writeText("")
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fieldlog", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share field log").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
