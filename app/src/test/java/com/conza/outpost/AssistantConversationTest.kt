package com.conza.outpost

import android.app.Application
import android.content.Context
import com.conza.outpost.ai.*
import com.conza.outpost.data.ChatMessage
import com.conza.outpost.data.ChatSession
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.net.ServerSocket
import java.util.Properties
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class AssistantConversationTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val c by lazy { AppContainer(context) }
    @After fun close() = runBlocking { c.assistant.stopAndWait(); c.appScope.cancel(); c.db.close() }

    private suspend fun done(): Generation = withTimeout(10_000) {
        while (c.assistant.generation.value?.phase != "Done") delay(10)
        c.assistant.generation.value!!
    }

    @Test fun helloWithAirplaneModeAndStaleMedicalHistoryNeedsNoModelOrNetwork() = runBlocking {
        android.provider.Settings.Global.putInt(context.contentResolver, android.provider.Settings.Global.AIRPLANE_MODE_ON, 1)
        c.settings.useSources = true; c.settings.answerMode = "explain"
        val dao = c.db.chats(); val sid = dao.insertSession(ChatSession(title = "Burn question"))
        dao.insertMessage(ChatMessage(sessionId = sid, role = "user", content = "How do I treat a second-degree burn?"))
        dao.insertMessage(ChatMessage(sessionId = sid, role = "assistant", content = "A previous unrelated furosemide reply [1]."))
        dao.insertMessage(ChatMessage(sessionId = sid, role = "user", content = "how long does that take?"))
        dao.insertMessage(ChatMessage(sessionId = sid, role = "assistant", content = ""))
        c.assistant.send(sid, "hey")
        val generation = done()
        val response = dao.messages(sid).last()
        assertTrue(response.content.startsWith("Hey!"))
        assertNull(response.sourcesJson)
        assertEquals(0L, generation.firstTokenMillis)
        assertNull(c.llm.loadedChatModel)
        assertTrue(c.assistant.retrieve("hey", fast = false).isEmpty())
        assertEquals(6, dao.messages(sid).size)
    }

    @Test fun contextualFollowUpWithoutASubjectAsksAClarificationOffline() = runBlocking {
        val sid = c.assistant.send(null, "how long does that take?")
        done()
        assertTrue(c.db.chats().messages(sid).last().content.contains("referring to"))
        assertNull(c.llm.loadedChatModel)
    }

    @Test fun realStreamingPipelineReservesOneTurnAndPreservesConversation() = runBlocking {
        val requests = LinkedBlockingQueue<String>()
        ServerSocket(0).use { server ->
            val worker = thread(isDaemon = true) {
                repeat(2) { turn ->
                    server.accept().use { socket ->
                        val input = socket.getInputStream().bufferedReader()
                        var length = 0
                        while (true) {
                            val line = input.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", true)) length = line.substringAfter(':').trim().toInt()
                        }
                        val body = CharArray(length); var read = 0
                        while (read < length) { val n = input.read(body, read, length - read); if (n < 0) break; read += n }
                        requests.put(String(body))
                        Thread.sleep(250)
                        val reply = if (turn == 0) "Your tent is green and named Willow." else "It's green and named Willow."
                        val bytes = ("{\"message\":{\"content\":\"$reply\"},\"done\":false}\n{\"done\":true}\n").toByteArray()
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Type: application/x-ndjson\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes); flush()
                        }
                    }
                }
            }
            c.settings.aiBackend = "remote"; c.settings.remoteUrl = "http://127.0.0.1:${server.localPort}"
            c.settings.useSources = false
            val sid = c.assistant.send(null, "My tent is green and named Willow. Remember that.")
            assertTrue(c.assistant.busy)
            assertEquals(sid, c.assistant.send(sid, "Duplicate send while still busy"))
            done()
            assertEquals(2, c.db.chats().messages(sid).size)
            c.assistant.send(sid, "What color is my tent?")
            done()
            val first = requests.poll(1, TimeUnit.SECONDS)!!
            val second = requests.poll(1, TimeUnit.SECONDS)!!
            assertFalse(first.contains("Reference excerpts"))
            assertTrue(second.contains("Your tent is green and named Willow."))
            assertTrue(second.contains("What color is my tent?"))
            assertFalse(second.contains("Duplicate send"))
            assertEquals(4, c.db.chats().messages(sid).size)
            worker.join(1000)
        }
    }

    @Test fun exportProductionConversationPromptsForRealNativeModelVerification() {
        val system = c.assistant.systemPrompt(false, null, tools = false)
        val memory = PromptMemory()
        val first = "My tent is green and named Willow. Remember both details for this chat. Briefly acknowledge them."
        val history = listOf(ChatMessage(1, 1, "user", first), ChatMessage(2, 1, "assistant", "@previous@"))
        val followUp = "What color is my tent and what is it named?"
        val fixture = Properties()
        fun add(name: String, question: String, rows: List<ChatMessage>, expected: String) {
            val plan = Conversation.plan(question, rows, false)
            assertNull(plan.reply)
            val messages = Conversation.messages(system, plan.turns, question, memory, 3, 6400)
            fixture.setProperty("$name.count", messages.size.toString())
            messages.forEachIndexed { i, (role, text) -> fixture.setProperty("$name.role.$i", role); fixture.setProperty("$name.text.$i", text) }
            fixture.setProperty("$name.expected", expected)
        }
        add("memory", first, emptyList(), "green,willow")
        add("followup", followUp, history, "green,willow")
        add("chat", "Write two friendly sentences inviting a friend to watch the stars.", emptyList(), "star")
        val output = File("build/llm-fixtures/conversation.properties")
        output.parentFile.mkdirs(); output.outputStream().use { fixture.store(it, "Production Outpost conversation prompts") }
    }
}
