package jp.ydog.herdr.kt.compat.herdrapp

import jp.ydog.herdr.kt.events.CreatedEvent
import jp.ydog.herdr.kt.events.DocEvent
import jp.ydog.herdr.kt.events.EventSubscription
import jp.ydog.herdr.kt.events.Events
import jp.ydog.herdr.kt.events.FinishedEvent
import jp.ydog.herdr.kt.events.KeepEvent
import jp.ydog.herdr.kt.events.LabelsEvent
import jp.ydog.herdr.kt.events.LostEvent
import jp.ydog.herdr.kt.events.MissedNotification
import jp.ydog.herdr.kt.events.RemovedEvent
import jp.ydog.herdr.kt.events.RestartedEvent
import jp.ydog.herdr.kt.events.TitleEvent
import jp.ydog.herdr.kt.rpc.generated.DocGetRpc
import jp.ydog.herdr.kt.rpc.generated.HelloRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.session.SessionException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.SelectBuilder
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull

private const val DOCUMENT = "herdr-app"
private const val INITIAL_RETRY_MS = 250L
private const val MAX_RETRY_MS = 5_000L

internal fun watchLayout(session: HerdrSession): Flow<LayoutWatchState> =
    channelFlow {
        require(HelloRpc.result(session).framed) { "Watching Herdr App layout requires a framed session" }
        val reads = LayoutReads(session)
        var state = reads.snapshot()
        send(state)
        var subscription: EventSubscription? = null
        try {
            // Keep the handle if cancellation races Core opening the channel.
            withContext(NonCancellable) { subscription = Events.subscribe(session) }
            val events = checkNotNull(subscription)
            coroutineScope {
                launch {
                    try {
                        reads.drain(events)
                    } catch (failure: TimeoutCancellationException) {
                        currentCoroutineContext().ensureActive()
                        throw SessionException("Timed out draining Herdr App layout events", failure)
                    }
                }
                reads.refresh(this) {
                    val next = reads.snapshot()
                    if (next != state) {
                        state = next
                        send(state)
                    }
                }
            }
        } catch (failure: SessionException) {
            if (!session.isClosed) throw failure
            send(state.copy(connection = LayoutWatchConnection.DISCONNECTED))
        } finally {
            withContext(NonCancellable) { subscription?.close() }
        }
    }.buffer(Channel.RENDEZVOUS)

private class LayoutReads(
    session: HerdrSession,
) {
    private val terminals =
        WatchRead(session) {
            TerminalListRpc.list(session, all = Optional.Value(true)).terminals.filter { '/' !in it.address }
        }
    private val document = WatchRead(session) { DocGetRpc.get(session, DOCUMENT).value.takeUnless { it == JsonNull } }

    fun snapshot(): LayoutWatchState {
        val list = terminals.state.lastKnown()
        val doc = document.state.lastKnown()
        val layout = if (list != null && doc != null) HerdrAppLayout.resolve(list.value, doc.value) else null
        return LayoutWatchState(LayoutWatchConnection.CONNECTED, terminals.state, document.state, layout)
    }

    suspend fun drain(subscription: EventSubscription) {
        while (true) {
            when (val event = subscription.receive()) {
                is MissedNotification -> {
                    terminals.invalidate()
                    document.invalidate()
                }

                is DocEvent -> {
                    if (event.machine == null && event.name == DOCUMENT) document.invalidate()
                }

                is CreatedEvent, is LostEvent, is RestartedEvent, is KeepEvent,
                is FinishedEvent, is RemovedEvent, is LabelsEvent, is TitleEvent,
                -> {
                    if ('/' !in event.terminal) terminals.invalidate()
                }

                else -> {
                    continue
                }
            }
        }
    }

    suspend fun refresh(
        scope: CoroutineScope,
        publish: suspend () -> Unit,
    ) {
        var first: WatchRead<*> = terminals
        var second: WatchRead<*> = document
        while (true) {
            val ready =
                select {
                    first.onReady(this)
                    second.onReady(this)
                }
            ready.refresh(scope)
            publish()
            // Alternate priority when both sources are ready, even under a steady stream of events.
            if (ready === first) {
                first = second
                second = ready
            }
        }
    }
}

private class WatchRead<T>(
    private val session: HerdrSession,
    private val read: suspend () -> T,
) {
    private val invalidated = Channel<Unit>(Channel.CONFLATED).also { it.trySend(Unit) }
    private var retry: Job? = null
    private var retryMs = INITIAL_RETRY_MS

    var state: LayoutWatchSource<T> = LayoutWatchSource.Loading
        private set

    fun invalidate() {
        invalidated.trySend(Unit)
    }

    fun onReady(select: SelectBuilder<WatchRead<*>>) {
        val waiting = retry
        if (waiting == null) {
            select.run { invalidated.onReceive { this@WatchRead } }
        } else {
            select.run {
                waiting.onJoin {
                    invalidated.tryReceive()
                    this@WatchRead
                }
            }
        }
    }

    suspend fun refresh(scope: CoroutineScope) {
        state = readState()
        retry =
            if (state is LayoutWatchSource.Failed) {
                val pause = retryMs
                retryMs = (retryMs * 2).coerceAtMost(MAX_RETRY_MS)
                scope.launch { delay(pause) }
            } else {
                retryMs = INITIAL_RETRY_MS
                null
            }
    }

    private suspend fun readState(): LayoutWatchSource<T> =
        try {
            LayoutWatchSource.Fresh(read())
        } catch (failure: RpcException) {
            LayoutWatchSource.Failed(state.lastKnown(), failure)
        } catch (failure: SessionException) {
            if (session.isClosed) throw failure
            LayoutWatchSource.Failed(state.lastKnown(), failure)
        } catch (failure: IllegalArgumentException) {
            LayoutWatchSource.Failed(state.lastKnown(), failure)
        } catch (failure: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            LayoutWatchSource.Failed(state.lastKnown(), failure)
        }
}

private fun <T> LayoutWatchSource<T>.lastKnown(): LayoutWatchSource.Fresh<T>? =
    when (this) {
        is LayoutWatchSource.Fresh -> this
        is LayoutWatchSource.Failed -> lastKnown
        LayoutWatchSource.Loading -> null
    }
