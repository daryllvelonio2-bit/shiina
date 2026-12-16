package com.example.shiina.core.model

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Only a call that has stayed quiet the whole time is cut off: sending a request, receiving a reply, and a line arriving in the stream all count as progress. */
class ModelProgressTest {
    @Test fun aCallThatNeverMovesEndsAfterTheQuietTime() = runTest {
        val started = currentTime
        assertNull(untilQuiet(150_000L) { CompletableDeferred<String>().await() })
        assertEquals(150_000L, currentTime - started)
    }

    @Test fun aCallThatKeepsMovingIsWaitedFor() = runTest {
        val reply = untilQuiet(150_000L) {
            repeat(10) { delay(100_000L); currentCoroutineContext()[ModelProgress]?.tick() }
            "ok"
        }
        assertEquals("ok", reply)
        assertEquals(1_000_000L, currentTime)
    }

    @Test fun aCallThatAnswersInTimeIsUntouched() = runTest {
        assertEquals("ok", untilQuiet(150_000L) { delay(149_000L); "ok" })
    }

    /** An adapter's requests go through HttpSupport: sending a request, receiving a reply, and body bytes arriving all count as progress (non-streaming and streaming alike). */
    @Test fun httpRequestsCountAsProgress() = runBlocking {
        MockWebServer().use { server ->
            val body = buildJsonObject {
                putJsonArray("choices") { add(buildJsonObject { put("finish_reason", "stop"); putJsonObject("message") { put("content", "ok") } }) }
            }.toString()
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(body))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\ndata: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"))
            server.start()
            val model = OpenAiCompatModel(server.url("/v1").toString().trimEnd('/'), "k", "m",
                Capabilities(true, false, 32000, false), OkHttpClient())
            val user = listOf(Message(Role.User, listOf(Part.Text("hi")), Author.User))
            val progress = ModelProgress()
            withContext(progress) { model.complete("s", user, emptyList()) }
            // Sending a request, receiving a reply, at least one body chunk
            val plain = progress.ticks
            assertTrue("$plain", plain >= 3L)
            withContext(progress) { model.completeStreaming("s", user, emptyList()) {} }
            assertTrue("${progress.ticks}", progress.ticks >= plain + 3)
        }
    }

    /**
     * A non-streaming body arriving slowly (a small chunk every 300 milliseconds, over 3 seconds in total), far longer than the quiet window (1 second):
     * every read brings bytes (OkHttp's read timeout does not fire either), so it counts as moving throughout, and the call still waits and gets the complete answer.
     */
    @Test fun aSlowlyArrivingBodyIsNotCut() = runBlocking {
        MockWebServer().use { server ->
            val answer = "good".repeat(120)
            val body = buildJsonObject {
                putJsonArray("choices") { add(buildJsonObject { put("finish_reason", "stop"); putJsonObject("message") { put("content", answer) } }) }
            }.toString()
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(body).throttleBody(40, 300, TimeUnit.MILLISECONDS))
            server.start()
            val model = OpenAiCompatModel(server.url("/v1").toString().trimEnd('/'), "k", "m",
                Capabilities(true, false, 32000, false), OkHttpClient())
            val user = listOf(Message(Role.User, listOf(Part.Text("hi")), Author.User))
            val started = System.nanoTime()
            val reply = untilQuiet(1_000L) { model.complete("s", user, emptyList()) }
            assertTrue("body should take longer than the quiet window", System.nanoTime() - started > 2_000_000_000L)
            assertEquals(answer, (reply!!.parts.single() as Part.Text).text)
        }
    }
}
