package com.conza.outpost.ai

import com.conza.outpost.data.ChatMessage

/** Routing and context selection happen before retrieval, never from retrieved text. */
object Conversation {
    data class Turn(val user: ChatMessage, val assistant: ChatMessage)
    data class Plan(
        val reply: String? = null,
        val query: String? = null,
        val topic: String? = null,
        val turns: List<Turn> = emptyList(),
        val household: Boolean = false,
    )

    private fun normalized(text: String) = text.lowercase().trim()
        .replace(Regex("[^\\p{L}\\p{N}' ]"), " ").replace(Regex(" +"), " ").trim()

    private val greetings = setOf("hi", "hey", "hello", "hello there", "hey there", "hi there", "yo", "hiya", "good morning", "good afternoon", "good evening", "hey outpost", "hello outpost", "hi outpost")
    private val thanks = setOf("thanks", "thank you", "thanks a lot", "thank you very much", "cheers", "ok thanks", "okay thanks")
    private val capabilities = setOf("help", "what can you do", "what can you help me with", "how do i use this", "who are you", "can you talk", "can we talk", "can we chat")
    private val smallTalk = setOf("how are you", "how are you doing", "what's up", "whats up", "how's it going", "hows it going")
    private val followUps = Regex("^(how (long|much|many)|why|what (about|if|next)|which|is (it|that)|does (it|that)|can (it|that)|and |but |then|tell me more|explain (that|it)|go on|continue|more detail|make (it|that)|say (it|that)).*")
    private val references = Regex("\\b(it|that|those|these|they|them|this|same|longer|shorter)\\b")
    private val creative = Regex("^(write|rewrite|compose|translate|summarize|brainstorm|imagine|roleplay|chat|let's talk|lets talk|i (feel|am|m |think|want|like|love|hate|understand)|i'm)\\b")
    private val conversational = Regex("^(can (we|you) (just |please )?(talk|chat|listen|understand|hear)|help me (think|plan|decide|write|talk)|i (need to talk|need someone|could use)|what do you think|you (misunderstood|are wrong)|that's not|that is not)\\b")
    private val filler = setOf("hey", "hi", "hello", "long", "much", "many", "take", "takes", "time", "then", "next", "more", "less", "also", "still", "just", "really", "need", "want", "help", "work", "works", "way", "make", "give", "good", "bad", "best", "fastest", "quickest", "safest", "better", "thing", "things", "something", "anything", "doing", "going", "doesn", "don", "think")

    fun immediateReply(text: String): String? = when (normalized(text)) {
        in greetings -> "Hey! What would you like to talk about? You can ask a question or just chat."
        in thanks -> "You're welcome! What else is on your mind?"
        in capabilities -> "I'm Outpost. You can chat with me, ask follow-up questions, plan supplies, and ask about your offline guides and notes. With a model downloaded and On-device selected, replies run on your phone without internet. What would you like to talk about?"
        in smallTalk -> "I'm here and ready to help. How are you doing?"
        else -> null
    }

    /** Incomplete, failed, stopped and orphan messages must not become model turns. */
    fun completedTurns(history: List<ChatMessage>): List<Turn> {
        val turns = mutableListOf<Turn>()
        var pending: ChatMessage? = null
        for (m in history) {
            if (m.role == "user") {
                // A fresh greeting starts a conversational segment, without deleting stored chats.
                if (normalized(m.content) in greetings) turns.clear()
                pending = m.takeIf { it.content.isNotBlank() }
            } else if (m.role == "assistant") {
                val user = pending
                if (user != null && validAnswer(m.content)) turns += Turn(user, m)
                pending = null
            }
        }
        return turns
    }

    private fun validAnswer(text: String) = text.isNotBlank() && !text.startsWith("⚠️") &&
        text !in setOf("(stopped)", "(no answer)") && !text.endsWith("\n\n[Stopped]")

    fun topicTerms(text: String): Set<String> = TextTools.terms(text).filter { it !in filler }.toSet()

    private fun isFollowUp(text: String): Boolean {
        val q = normalized(text)
        return q in setOf("why", "how so", "and", "then", "continue", "go on", "tell me more", "explain", "explain that", "explain it") ||
            (followUps.matches(q) && (references.containsMatchIn(q) || topicTerms(q).isEmpty()))
    }

    fun plan(question: String, history: List<ChatMessage>, useSources: Boolean): Plan {
        immediateReply(question)?.let { return Plan(reply = it) }
        val turns = completedTurns(history)
        val followUp = isFollowUp(question)
        val topic = if (followUp) turns.asReversed().map { it.user.content }
            .firstOrNull { immediateReply(it) == null && !isFollowUp(it) } else null
        if (followUp && topic == null) return Plan(
            reply = "What are you referring to? Tell me the topic or step, and I'll help.")
        val subject = topic ?: question
        val intent = normalized(subject).replace(Regex("^(hey|hi|hello) +"), "")
        // Introducing a personal detail is conversation, not a request to look that detail up.
        val personalStatement = Regex("^(i|i'm|my|we|we're|our|you|you're|your|yes|no|okay|ok|right|sure|thanks)\\b").containsMatchIn(intent) &&
            '?' !in subject && !Regex("\\b(how|what|why|when|where|which|who)\\b").containsMatchIn(intent)
        val chat = personalStatement || creative.containsMatchIn(intent) || conversational.containsMatchIn(intent) || topicTerms(subject).isEmpty()
        val query = if (useSources && !chat && (!followUp || topic != null)) subject else null
        val household = Regex("\\b(my|our) (supplies|household|family|inventory|medications|food|water|pantry)|\\b(go bag|checklist|outage plan)\\b", RegexOption.IGNORE_CASE).containsMatchIn(subject)
        return Plan(query = query, topic = topic, turns = turns, household = household)
    }

    /** A semantic score alone cannot establish relevance. Anchor to the actual subject. */
    fun relevant(query: String, title: String, text: String): Boolean {
        val terms = topicTerms(query)
        if (terms.isEmpty()) return false
        val document = TextTools.terms("$title $text").toSet()
        val matches = terms.count { it in document }
        return matches >= if (terms.size > 1) 2 else 1
    }

    /** Whole pairs only. Keep exact model-visible source prompts to reuse llama.cpp's prefix cache. */
    fun messages(system: String, turns: List<Turn>, user: String, memory: PromptMemory,
                 maxPairs: Int, maxChars: Int): List<Pair<String, String>> {
        var budget = maxChars - system.length - user.length
        val kept = mutableListOf<List<Pair<String, String>>>()
        for (turn in turns.takeLast(maxPairs).asReversed()) {
            val pair = listOf("user" to memory.content(turn.user), "assistant" to memory.content(turn.assistant))
            val size = pair.sumOf { it.second.length }
            if (size > budget) break
            kept += pair
            budget -= size
        }
        return listOf("system" to system) + kept.asReversed().flatten() + ("user" to user)
    }
}

/** Process-local and bounded: the native KV cache also disappears on process death. No DB migration. */
class PromptMemory {
    private val entries = linkedMapOf<Long, String>()
    @Synchronized fun remember(id: Long, text: String) {
        entries[id] = text
        while (entries.size > 12 || entries.values.sumOf { it.length } > 40_000) entries.remove(entries.keys.first())
    }
    @Synchronized fun content(message: ChatMessage): String = entries[message.id] ?: message.content
}
