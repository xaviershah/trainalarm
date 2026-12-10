package com.trainalarm.app

/**
 * Keeps the app running while a journey is tracked (on Android, a foreground service). The model starts it only
 * when location is allowed, updates its text when the ETA or alarm time changes, and stops it when the journey ends.
 * Every call is safe to repeat. Tests use a recording fake.
 */
interface BackgroundHost {
    fun start(text: String)
    fun update(text: String)
    fun stop()
}

/** The default where there is no background service (the demo, most tests). */
object NoBackgroundHost : BackgroundHost {
    override fun start(text: String) {}
    override fun update(text: String) {}
    override fun stop() {}
}
