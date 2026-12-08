# Conversation and responsiveness preview

The screenshot regression was a greeting in an existing medical chat with Explain and My library enabled. The old pipeline searched even for `hey`; semantic matches with no topic overlap could become passages, and short follow-ups searched only the latest words. The model consequently saw unrelated medicine as evidence for a greeting.

## Changes

- Exact greetings, thanks, capability questions and small talk respond immediately without model loading or retrieval. A greeting with an actual question still goes through the question pipeline.
- Ordinary conversation and creative requests use the installed model without searching. Relevant factual questions can use the library. Explain controls detail; it no longer starts an embedding-model search.
- Follow-ups retain the last substantive user topic. A missing subject prompts clarification. A greeting starts a new context segment without deleting stored messages.
- History contains complete user/assistant pairs, excluding empty, failed and stopped replies. Reference candidates need topic overlap independently of index scores.
- Prompts have bounded history and references. The process keeps a small cache of exact model-visible prompts, including excerpts, so subsequent turns can reuse llama.cpp's prefix cache. Stored chat content remains readable and unchanged.
- Sending reserves one answer at a time. A token callback belongs to its own coroutine; cancellation and cleanup cannot act on another answer. Switching chats stops the old generation.
- The screen shows first-word delay including retrieval/loading, instead of a misleading token rate that included prefill. Referenced source links are limited to citations actually used.

Reviewed emergency-card routing and confirmed tool actions remain available. Qwen3 thinking was already disabled in the native bridge; this change does not claim otherwise. No model weights, native phone libraries or database schema are changed.

## Installing safely

`Outpost Chat Preview` has package `com.conza.outpost.preview.chat`, separate from regular Outpost and Outpost Preview. It can coexist with both, with its own data and settings. No uninstall or data migration is required. It retains the food/pantry features from the food preview branch.

Download a chat model in **this** installation while connected. Select **On this phone** in Assistant settings; an embedding model is not required. Existing downloads in another app's private storage are not automatically shared. Then turn on airplane mode and test:

1. In Explain with My library enabled, send `hey`. Expect a greeting, no medicine and no source links.
2. Say `My tent is green and named Willow. Remember that.` Then ask `What color is my tent?` Expect green, with no unrelated references.
3. Ask a factual question, then `tell me more` or `how long does that take?`. Expect the same topic, or a clarification if the step is ambiguous.
4. Start a new chat with `how long does that take?`. Expect a clarification, not a random article.
5. Stop a reply and start a new chat. Expect no empty or mixed replies from the old request.

Short limits output and is useful for quicker replies. Explain still generates more text. Model loading, CPU inference, heat and battery conditions can affect actual Pixel 8 performance. No physical Pixel 8 benchmark is claimed.

## Verification

`ConversationTest` covers routing, the supplied screenshot, contextual queries, relevance, whole-pair budgets, cached prompts and citation numbering. `AssistantConversationTest` exercises Room persistence, airplane-mode deterministic replies and a real HTTP streaming pipeline without a hosted AI service. It exports production conversation prompts for the JNI harness.

The Chat Preview workflow tests and lints the optimized build, checks package isolation and bundled assets, then exercises a real Qwen3 1.7B Q4_0 model through the pinned Linux JNI bridge. It checks generated chat, remembered details, follow-ups, non-thinking output and callback stopping. Host timings are diagnostic evidence only, not phone speed measurements. Test logs and native conversation results are workflow artifacts.
