package dev.catopanel.daemon.http

import dev.catopanel.daemon.PanelJson
import dev.catopanel.daemon.service.Actor
import io.ktor.http.ContentType
import io.ktor.server.response.header
import io.ktor.server.response.respondBytesWriter
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.Job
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

/**
 * Limits how many streams one session can hold open. One too many ends the oldest, because that is often a page
 * that is gone: the panel only finds out when it next writes to it. Refusing the new one would leave whoever
 * reloads a page twice without live data.
 */
class Streams(private val perSession: Int = 12, private val heartbeatMs: Long = 15_000) {
    private val open = HashMap<String, ArrayDeque<Job>>()

    /** [guard] runs the stream and ends it when the user may no longer see it. */
    suspend fun respond(api: ApiCall, guard: suspend (Actor, suspend () -> Unit) -> Unit, block: suspend EventStream.() -> Unit) {
        // Otherwise nginx collects the events and sends them late.
        api.call.response.header("X-Accel-Buffering", "no")
        api.call.respondBytesWriter(ContentType.Text.EventStream) {
            val stream = EventStream(this)
            guard(api.actor) {
                coroutineScope {
                    val following = launch {
                        val beat = launch {
                            while (true) {
                                stream.write(":\n\n")
                                delay(heartbeatMs)
                            }
                        }
                        stream.block()
                        beat.cancel()
                    }
                    add(api.actor.sessionHash, following)
                }
            }
        }
    }

    private fun add(session: String, stream: Job) {
        val tooMany = synchronized(open) {
            val streams = open.getOrPut(session) { ArrayDeque() }
            streams.addLast(stream)
            if (streams.size > perSession) streams.removeFirst() else null
        }
        tooMany?.cancel()
        stream.invokeOnCompletion {
            synchronized(open) {
                val streams = open[session]
                streams?.remove(stream)
                if (streams?.isEmpty() == true) open -= session
            }
        }
    }
}
