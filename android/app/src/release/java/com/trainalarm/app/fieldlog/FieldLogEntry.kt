package com.trainalarm.app.fieldlog

import android.content.Context

/** Release builds never create, share or switch anything: no field log, no token tricks. */
@Suppress("UNUSED_PARAMETER")
object FieldLogEntry {
    fun create(context: Context): FieldLogSink? = null
    fun expireFirstAccessToken(context: Context): Boolean = false
    fun clear(context: Context) {}
    fun share(context: Context) {}
}
