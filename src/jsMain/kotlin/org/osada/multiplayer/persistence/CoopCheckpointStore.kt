package org.osada.multiplayer.persistence

import org.osada.multiplayer.coop.CoopCheckpoint
import org.osada.multiplayer.sync.MultiplayerSnapshot
import org.osada.save.SaveStatus
import org.osada.storage.BrowserStorage
import org.osada.storage.localStorage

/** Bounded to one latest acknowledged checkpoint per browser; never touches single-player saves. */
internal object CoopCheckpointStore {
    const val KEY = "osada-coop-checkpoint-v1"
    private const val MAX_UNACKNOWLEDGED = 8
    private var memory: CoopCheckpoint? = null
    private val published = linkedMapOf<String, MultiplayerSnapshot>()
    var durable: Boolean = true
        private set

    /** Why the newest checkpoint is not on disk, or null while [durable]. */
    var failureReason: String? = null
        private set

    /**
     * Told once per session when a write first fails (co-op §14.9: "warns with an export"). The
     * previous disk checkpoint is untouched by a failed write; the newest one lives in [memory].
     */
    var onDurabilityLost: ((reason: String) -> Unit)? = null

    /** True while the newest acknowledged checkpoint exists only in this page's memory. */
    val heldInMemoryOnly: Boolean get() = !durable && memory != null

    fun save(snapshot: MultiplayerSnapshot) {
        val checkpoint = CoopCheckpoint.fromSnapshot(snapshot)
        memory = checkpoint
        // A write into the session-memory fallback (site storage denied) succeeds but survives
        // nothing: only a reachable store counts as durable.
        val written = runCatching { localStorage.setItem(KEY, checkpoint.encode()) }
        val wasDurable = durable
        durable = written.isSuccess && BrowserStorage.persistent
        failureReason =
            when {
                durable -> null
                written.isFailure -> written.exceptionOrNull()?.message ?: written.exceptionOrNull().toString()
                else -> SaveStatus.SESSION_ONLY
            }
        if (wasDurable && !durable) onDurabilityLost?.invoke(failureReason ?: SaveStatus.SESSION_ONLY)
    }

    /** A new room: report the next failure again. The in-memory checkpoint stays exportable. */
    fun beginSession() {
        durable = true
        failureReason = null
    }

    fun latest(): CoopCheckpoint? =
        memory ?: runCatching {
            localStorage.getItem(KEY)?.let(CoopCheckpoint::decode)
        }.getOrNull()?.also { memory = it }

    fun stage(snapshot: MultiplayerSnapshot) {
        published[snapshot.stateHash] = snapshot
        // A browser may resolve several AI orders before receipts arrive. Bound unacknowledged memory.
        while (published.size > MAX_UNACKNOWLEDGED ||
            (
                published.size > 1 &&
                    published.values.sumOf { it.gameStateJson.length + (it.multiplayerState.coopJson?.length ?: 0) } >
                    CoopCheckpoint.MAX_CHARS
            )
        ) {
            published.remove(published.keys.first())
        }
    }

    fun acknowledge(hash: String) {
        published.remove(hash)?.let(::save)
    }

    fun clearPending() {
        published.clear()
    }
}
