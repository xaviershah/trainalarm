package com.trainalarm.app.provider

import java.io.IOException

/** Plays scripted replies in order and records every request. A reply may be a result or an IOException. */
internal class ScriptedTransport(vararg replies: Any) : HttpTransport {
    private val queue = ArrayDeque(replies.toList())
    val requests = mutableListOf<Pair<String, Map<String, String>>>()

    /** Fails the test if scripted replies were left unused (the iOS tests assert the same on `script`). */
    fun assertDrained() = check(queue.isEmpty()) { "unused scripted replies: ${queue.size}" }

    override suspend fun get(url: String, headers: Map<String, String>): HttpResult {
        requests.add(url to headers)
        check(queue.isNotEmpty()) { "ScriptedTransport ran out of replies for $url" }
        return when (val next = queue.removeFirst()) {
            is HttpResult -> next
            is IOException -> throw next
            else -> error("script entries must be HttpResult or IOException")
        }
    }
}
