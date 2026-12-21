package com.trainalarm.app

import java.net.URI
import java.net.URISyntaxException

/**
 * Where RTT data comes from, decided once at launch. Pure: no BuildConfig, no intent extras, no build type are read
 * here, so every row of the table in docs/release-prep.md, How the app picks its data source is a unit test.
 * Mirrors the iOS RttEndpoint.swift (same names and table).
 */
sealed class RttEndpoint {
    /** The developer's own refresh token, straight to data.rtt.io (debug builds only). */
    data class Direct(val token: String) : RttEndpoint()

    /** A proxy that holds the RTT token; the app sends no Authorization header. [baseUrl] is already validated and normalised. */
    data class Proxy(val baseUrl: String) : RttEndpoint()

    object Unavailable : RttEndpoint()

    /** The picker's "live data is not set up" notice shows only for [Unavailable]. */
    val liveDataSetUp: Boolean get() = this != Unavailable

    /**
     * Debug builds enter the demo for a scenario, the demo argument, or when no live data source resolved. A debug build
     * with only a proxy URL has an endpoint, so it uses the proxy and not the demo.
     */
    fun entersDemo(hasScenario: Boolean, demoArgument: Boolean): Boolean =
        hasScenario || demoArgument || this == Unavailable

    companion object {
        /**
         * - Release (`isDebug` false): only a valid https [proxyBaseUrl] gives [Proxy]; the token and the override are never read.
         * - Debug: a valid override wins; else a token gives [Direct]; else a valid build-config URL gives [Proxy].
         */
        fun resolve(token: String?, proxyBaseUrl: String?, isDebug: Boolean, debugOverride: String?): RttEndpoint {
            if (!isDebug) return validatedBaseUrl(proxyBaseUrl, isDebug = false)?.let { Proxy(it) } ?: Unavailable
            validatedBaseUrl(debugOverride, isDebug = true)?.let { return Proxy(it) }
            RttToken.parse(token)?.let { return Direct(it) }
            validatedBaseUrl(proxyBaseUrl, isDebug = true)?.let { return Proxy(it) }
            return Unavailable
        }

        /**
         * Composition seam: parses the BuildConfig string and resolves. [readToken] is only called in debug builds, so
         * a release build never reads the token; [overrideExtra] is ignored in release.
         */
        fun fromConfig(buildProxyValue: String?, isDebug: Boolean, readToken: () -> String?, overrideExtra: String?): RttEndpoint =
            resolve(
                token = if (isDebug) readToken() else null,
                proxyBaseUrl = parseBuildValue(buildProxyValue),
                isDebug = isDebug,
                debugOverride = if (isDebug) overrideExtra else null
            )

        private const val PLACEHOLDER = "\$(RTT_PROXY_BASE_URL)"
        private val loopbackHosts = setOf("localhost", "127.0.0.1", "::1", "[::1]")

        /** The Android emulator's alias for the host machine; debug builds only. */
        private const val EMULATOR_HOST = "10.0.2.2"

        /** The value after `-trainalarm-proxy-url` (debug builds only read it; validation happens in [resolve]). */
        fun debugOverride(arguments: List<String>): String? {
            val i = arguments.indexOf("-trainalarm-proxy-url")
            return if (i >= 0 && i + 1 < arguments.size) arguments[i + 1] else null
        }

        /**
         * The normalised base URL, or null if [raw] is not acceptable. https always; http only in debug and only for the
         * exact hosts localhost, 127.0.0.1, [::1] and 10.0.2.2 (the host is read from [URI], never matched as a string
         * prefix, so `127.0.0.1.evil.com` and `http://localhost@evil.com` fail). No userinfo, query or fragment (even an
         * empty `?` or `#`); trailing slashes are stripped; scheme and host are lowercased (path case is kept).
         */
        fun validatedBaseUrl(raw: String?, isDebug: Boolean, placeholder: String = PLACEHOLDER): String? {
            val text = raw?.trim() ?: return null
            if (text.isEmpty() || text == placeholder) return null
            // URI reports an empty query/fragment as absent in some forms, so reject the delimiters outright.
            if (text.contains('?') || text.contains('#')) return null
            val uri = try { URI(text) } catch (e: URISyntaxException) { return null }
            val scheme = uri.scheme?.lowercase() ?: return null
            val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            if (uri.rawUserInfo != null || uri.rawAuthority?.contains('@') == true) return null
            when (scheme) {
                "https" -> Unit
                "http" -> if (!(isDebug && (host in loopbackHosts || host == EMULATOR_HOST))) return null
                else -> return null
            }
            val port = if (uri.port >= 0) ":${uri.port}" else ""
            val path = (uri.rawPath ?: "").trimEnd('/')
            return "$scheme://$host$port$path"
        }

        /** Reads the BuildConfig value: null for nothing, whitespace, or the unexpanded placeholder. */
        fun parseBuildValue(raw: String?, placeholder: String = PLACEHOLDER): String? =
            raw?.trim()?.takeIf { it.isNotEmpty() && it != placeholder }
    }
}
