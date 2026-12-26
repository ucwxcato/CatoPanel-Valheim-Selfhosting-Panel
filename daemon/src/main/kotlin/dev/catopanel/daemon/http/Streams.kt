package dev.catopanel.daemon.http

import dev.catopanel.daemon.PanelJson
import dev.catopanel.daemon.service.Actor
import io.ktor.http.ContentType
import io.ktor.server.response.header
import io.ktor.server.response.respondBytesWriter
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One server-sent event stream. Waits when the browser is slow, so senders must not keep a queue of their own. */
class EventStream(val channel: ByteWriteChannel) {
    // The heartbeat comes from another coroutine and must not land inside an event.
    private val writing = Mutex()

    suspend inline fun <reified T> send(event: String, value: T, id: String? = null) = sendText(event, PanelJson.encodeToString(value), id)

    suspend fun sendText(event: String, json: String, id: String?) = write("${if (id == null) "" else "id: $id\n"}event: $event\ndata: $json\n\n")

    suspend fun write(text: String) = writing.withLock {
        channel.writeStringUtf8(text)
        channel.flush()
    }
}

/** Limits how many streams one session can hold open. */
class Streams(private val perSession: Int = 6, private val heartbeatMs: Long = 15_000) {
    private val open = HashMap<String, Int>()

    /** [guard] runs the stream and ends it when the user may no longer see it. */
    suspend fun respond(api: ApiCall, guard: suspend (Actor, suspend () -> Unit) -> Unit, block: suspend EventStream.() -> Unit) {
        val session = api.actor.sessionHash
        val allowed = synchronized(open) { ((open[session] ?: 0) < perSession).also { if (it) open.merge(session, 1, Int::plus) } }
        if (!allowed) throw ProblemException(io.ktor.http.HttpStatusCode.TooManyRequests, "TOO_MANY_STREAMS", "Too many tabs are open. Close one and reload.", retryAfterSeconds = 15)
        try {
            // Otherwise nginx collects the events and sends them late.
            api.call.response.header("X-Accel-Buffering", "no")
            api.call.respondBytesWriter(ContentType.Text.EventStream) {
                val stream = EventStream(this)
                guard(api.actor) {
                    coroutineScope {
                        val beat = launch {
                            while (true) {
                                stream.write(":\n\n")
                                delay(heartbeatMs)
                            }
                        }
                        stream.block()
                        beat.cancel()
                    }
                }
            }
        } finally {
            synchronized(open) { open.computeIfPresent(session) { _, count -> (count - 1).takeIf { it > 0 } } }
        }
    }
}
