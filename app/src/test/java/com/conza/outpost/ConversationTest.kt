package com.conza.outpost

import com.conza.outpost.ai.*
import com.conza.outpost.data.ChatMessage
import org.junit.Assert.*
import org.junit.Test

class ConversationTest {
    private fun user(id: Long, text: String) = ChatMessage(id, 1, "user", text)
    private fun answer(id: Long, text: String) = ChatMessage(id, 1, "assistant", text)
    private val burnHistory = listOf(user(1, "How do I treat a second-degree burn?"), answer(2, "Use the reviewed first-aid checklist [1]."), user(3, "how long does that take?"), answer(4, ""))

    @Test fun screenshotGreetingDoesNotSearchOrCarryMedicalHistory() {
        val plan = Conversation.plan("hey", burnHistory, true)
        assertNotNull(plan.reply)
        assertNull(plan.query)
        assertTrue(plan.turns.isEmpty())
        assertFalse(plan.reply!!.contains("furosemide"))
    }

    @Test fun punctuationAndCaseStillAllowAnInstantGreeting() {
        for (q in listOf("HEY!", " Hello. ", "hey there", "Hi, Outpost!", "How are you?", "Thanks!", "What can you do?")) {
            assertNotNull(q, Conversation.plan(q, burnHistory, true).reply)
        }
        assertNull(Conversation.immediateReply("Hey, how do I treat a burn?"))
        assertNull(Conversation.immediateReply("Thanks, but how do I store rice?"))
    }

    @Test fun followUpUsesThePreviousSubjectRatherThanFillerWords() {
        for (q in listOf("how long does that take?", "Why?", "tell me more", "explain that", "Which is safest?")) {
            val plan = Conversation.plan(q, burnHistory, true)
            assertEquals(q, "How do I treat a second-degree burn?", plan.topic)
            assertEquals(plan.topic, plan.query)
            assertEquals(1, plan.turns.size)
        }
    }

    @Test fun ambiguousFollowUpsAskInsteadOfSearchingRandomly() {
        for (history in listOf(emptyList(), listOf(user(1, "hey"), answer(2, "Hello!")))) {
            val plan = Conversation.plan("how long does that take?", history, true)
            assertNotNull(plan.reply)
            assertNull(plan.query)
        }
    }

    @Test fun anExplicitNewSubjectDoesNotBecomeAnOldFollowUp() {
        for (q in listOf("What about toilet flushing?", "Tell me more about food storage", "How long can dry rice be stored?")) {
            val plan = Conversation.plan(q, burnHistory, true)
            assertNull(q, plan.topic)
            assertEquals(q, plan.query)
        }
    }

    @Test fun ordinaryConversationAndCreativeRequestsUseTheModelWithoutRetrieval() {
        for (q in listOf("I'm a bit nervous about camping", "I understand, but I think I'd rather stay home", "Write a poem about stars", "Let's talk about my day",
            "Can we just chat for a bit?", "Can you understand me?", "Help me think through a weekend camping trip", "I need someone to talk to",
            "My tent is green and named Willow. Remember that.", "Hey, can we just chat for a bit?", "Okay")) {
            val plan = Conversation.plan(q, burnHistory, true)
            assertNull(q, plan.reply)
            assertNull(q, plan.query)
        }
        assertNull(Conversation.plan("How do I store rice?", emptyList(), false).query)
    }

    @Test fun aGreetingStartsAFreshSegmentWithoutChangingStoredMessages() {
        val history = burnHistory + listOf(user(5, "hey"), answer(6, "Hello!"), user(7, "I want to talk about camping"), answer(8, "Where are you going?"))
        val plan = Conversation.plan("tell me more", history, true)
        assertEquals("I want to talk about camping", plan.topic)
        assertEquals(listOf(5L, 7L), plan.turns.map { it.user.id })
        assertEquals(8, history.size)
    }

    @Test fun blanksErrorsStoppedAndOrphanAnswersCannotBecomeContext() {
        val history = listOf(answer(1, "Orphan"), user(2, "Failed"), answer(3, "⚠️ Error"),
            user(4, "Interrupted"), answer(5, "Partial\n\n[Stopped]"), user(6, "Blank"), answer(7, ""),
            user(8, "Older unanswered"), user(9, "Current question"), answer(10, "Current answer"))
        val turns = Conversation.completedTurns(history)
        assertEquals(1, turns.size)
        assertEquals(9, turns.single().user.id.toInt())
        assertEquals(10, turns.single().assistant.id.toInt())
    }

    @Test fun semanticSimilarityCannotAdmitTheUnrelatedFurosemideArticle() {
        val text = "Furosemide is a diuretic used for fluid retention and high blood pressure. Pregnancy, breastfeeding and fertility."
        for (q in listOf("hey", "how long does that take", "How do I treat a second-degree burn?"))
            assertFalse(q, Conversation.relevant(q, "Pregnancy and furosemide", text))
        assertTrue(Conversation.relevant("How do I treat a second-degree burn?", "Burn care", "A second-degree burn needs assessment."))
        assertTrue(Conversation.relevant("What is furosemide?", "Furosemide", text))
    }

    @Test fun promptBudgetsKeepWholeRecentTurnsAndNeverTruncateTheUser() {
        val turns = Conversation.completedTurns(listOf(user(1, "old".repeat(200)), answer(2, "old".repeat(200)), user(3, "Recent"), answer(4, "Reply")))
        val messages = Conversation.messages("System", turns, "My current question", PromptMemory(), 3, 90)
        assertEquals(listOf("system", "user", "assistant", "user"), messages.map { it.first })
        assertEquals("Recent", messages[1].second)
        assertEquals("My current question", messages.last().second)
        assertTrue(messages.sumOf { it.second.length } <= 90)
    }

    @Test fun memoryReusesExactModelVisibleSourcesAndIsBounded() {
        val memory = PromptMemory()
        memory.remember(1, "Reference excerpts: [1] My actual library passage.\nQuestion: original")
        memory.remember(2, "The raw model answer [1].")
        val turns = Conversation.completedTurns(listOf(user(1, "original"), answer(2, "The displayed answer.")))
        val messages = Conversation.messages("System", turns, "follow-up", memory, 2, 1000)
        assertTrue(messages[1].second.contains("My actual library passage"))
        assertEquals("The raw model answer [1].", messages[2].second)
        for (id in 3L..20L) memory.remember(id, "cached")
        assertEquals("original", memory.content(turns.single().user))
    }

    @Test fun citationsOnlyShowUsedSourcesWithConsistentNumbers() {
        val sources = listOf(Source("note", "Unused"), Source("note", "Actual evidence"))
        val (text, cited) = Assistant.citedAnswer("This is supported [2]. Again [2]. Bogus [9].", sources)
        assertEquals(listOf(sources[1]), cited)
        assertEquals("This is supported [1]. Again [1]. Bogus .", text)
        assertTrue(Assistant.citedAnswer("Hello!", sources).second.isEmpty())
    }
}
