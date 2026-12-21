package com.trainalarm.app.planning

import com.trainalarm.app.RttEndpoint
import com.trainalarm.app.provider.StationDirectory

/** Where journey plans come from, decided once at launch. Pure; mirrors `PlannerEndpoint.swift`. */
sealed class PlannerEndpoint {
    /** A planner the developer configured: a valid https URL, or loopback (or the emulator host) in debug. */
    data class Custom(val baseUrl: String) : PlannerEndpoint()
    /** The public Transitous server, developer builds only. */
    data class Public(val baseUrl: String) : PlannerEndpoint()
    data object Unavailable : PlannerEndpoint()

    companion object {
        private const val PLACEHOLDER = "\$(PLANNER_BASE_URL)"

        /**
         * [publicBaseUrl] comes from the debug source set (`PlannerEntry`); the release source set supplies null, so the
         * public server's address is not in a release build at all (the `Public` class exists in every build, but carries no address of its own). No (or placeholder) URL:
         * debug with a public URL gives [Public], anything else [Unavailable]. An invalid URL is [Unavailable].
         */
        fun resolve(baseUrl: String?, isDebug: Boolean, publicBaseUrl: String?): PlannerEndpoint {
            val cleaned = RttEndpoint.parseBuildValue(baseUrl, PLACEHOLDER)
                ?: return if (isDebug && publicBaseUrl != null) Public(publicBaseUrl) else Unavailable
            return RttEndpoint.validatedBaseUrl(cleaned, isDebug, PLACEHOLDER)?.let { Custom(it) } ?: Unavailable
        }

        fun userAgent(version: String, contact: String?): String {
            val text = contact?.trim().orEmpty()
            return if (text.isEmpty()) "TrainAlarm/$version" else "TrainAlarm/$version ($text)"
        }
    }
}

/** The planner this endpoint stands for; null when there is none. */
fun PlannerEndpoint.makePlanner(directory: StationDirectory, userAgent: String): JourneyPlanner? = when (this) {
    is PlannerEndpoint.Custom -> MotisPlanner(baseUrl, directory, userAgent)
    is PlannerEndpoint.Public -> MotisPlanner(baseUrl, directory, userAgent)
    PlannerEndpoint.Unavailable -> null
}
