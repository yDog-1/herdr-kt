package jp.ydog.herdr.kt.compat.herdrapp

import jp.ydog.herdr.kt.rpc.generated.Terminal
import kotlinx.serialization.json.JsonElement

/** Whether the framed session can still supply updates. */
public enum class LayoutWatchConnection { CONNECTED, DISCONNECTED }

/** The last read outcome for one of the watcher's two independent sources. */
public sealed interface LayoutWatchSource<out T> {
    /** The first read has not completed. */
    public data object Loading : LayoutWatchSource<Nothing>

    /** The last read succeeded. This does not imply an atomic read with the other source. */
    public data class Fresh<T>(
        public val value: T,
    ) : LayoutWatchSource<T>

    /** The last read failed. [lastKnown] is null only if no read of this source succeeded. */
    public data class Failed<T>(
        public val lastKnown: Fresh<T>?,
        public val cause: Throwable,
    ) : LayoutWatchSource<T>
}

/** Local inventory and layout at one point in a collection of [HerdrAppLayout.watch]. */
public data class LayoutWatchState(
    public val connection: LayoutWatchConnection,
    public val terminals: LayoutWatchSource<List<Terminal>>,
    /** A successful null value means the document is absent or contains JSON null. */
    public val document: LayoutWatchSource<JsonElement?>,
    /** Resolved from the latest successful reads, or null until both sources have succeeded. */
    public val layout: LayoutSnapshot?,
)
