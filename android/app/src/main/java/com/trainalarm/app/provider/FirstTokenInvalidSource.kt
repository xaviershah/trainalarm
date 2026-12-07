package com.trainalarm.app.provider

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Debug switch (spec §4.5): the first data call goes out with an invalid access token, so the field test can watch
 * the 401 recovery (one exchange, one retry) against the real service. Only switched on in debug builds.
 */
class FirstTokenInvalidSource(private val base: AccessTokenSource) : AccessTokenSource {
    private val spent = AtomicBoolean(false)

    override suspend fun token(): String = if (spent.compareAndSet(false, true)) INVALID_TOKEN else base.token()

    override suspend fun invalidate(rejected: String): Boolean {
        base.invalidate(rejected)
        return true   // the next token() goes to the real source, so a retry is worthwhile
    }

    companion object { const val INVALID_TOKEN = "invalid-debug-token" }
}
