package org.osada.model

import org.w3c.xhr.XMLHttpRequest

/** What one equipment-file request came back with. */
internal sealed interface EquipmentFetch {
    /** A usable response body. Whether it PARSES is the caller's question. */
    class Loaded(
        val text: String,
    ) : EquipmentFetch

    /** No usable body: a non-success status, a network error, a timeout, or an empty response. */
    class Failed(
        val reason: String,
    ) : EquipmentFetch
}

/**
 * Fetches one equipment file and settles it exactly once, unless the returned canceller ran first:
 * a cancelled request settles never. Replaceable so a test can answer requests itself -- the Karma
 * context serves no resources, so a real request there is always a 404.
 */
internal fun interface EquipmentFileTransport {
    fun fetch(
        path: String,
        settle: (EquipmentFetch) -> Unit,
    ): () -> Unit
}

/**
 * The browser's own transport. Asynchronous with a [TIMEOUT_MS] deadline in play; synchronous when
 * [Equipment.asyncLoad] is off, which only tests do (a synchronous request cannot carry a timeout).
 */
internal object XhrEquipmentTransport : EquipmentFileTransport {
    const val TIMEOUT_MS = 20_000

    override fun fetch(
        path: String,
        settle: (EquipmentFetch) -> Unit,
    ): () -> Unit {
        val request = XMLHttpRequest()
        var settled = false

        fun finish(result: EquipmentFetch) {
            if (settled) return
            settled = true
            settle(result)
        }
        if (!Equipment.asyncLoad) {
            finish(sendSynchronously(request, path))
            return {}
        }
        request.timeout = TIMEOUT_MS
        request.onload = { finish(classify(request.status.toInt(), request.responseText)) }
        request.onerror = { finish(EquipmentFetch.Failed("network error")) }
        request.ontimeout = { finish(EquipmentFetch.Failed("timed out after $TIMEOUT_MS ms")) }
        request.open("GET", path, true)
        request.send(null)
        return {
            if (!settled) {
                settled = true
                request.abort()
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun sendSynchronously(
        request: XMLHttpRequest,
        path: String,
    ): EquipmentFetch =
        try {
            request.open("GET", path, false)
            request.send(null)
            classify(request.status.toInt(), request.responseText)
        } catch (e: Throwable) {
            EquipmentFetch.Failed("network error: ${e.message}")
        }

    private fun classify(
        status: Int,
        text: String,
    ): EquipmentFetch =
        when {
            status !in Equipment.httpSuccessRange && status != 0 -> EquipmentFetch.Failed("HTTP $status")
            text.isBlank() -> EquipmentFetch.Failed("empty response (HTTP $status)")
            else -> EquipmentFetch.Loaded(text)
        }
}
