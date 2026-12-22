# Student-Facing Strings Review

All student-facing copy from `app/src/main/res/values/strings.xml`, grouped by screen and fallback reason.
Internal codes (`WRONG_RESOURCE`, `NOT_COVERED`, etc.) and debug panel strings are excluded from student UI.

## Main Chat Screen (`ChatScreen`)

| Resource Key | Text |
|---|---|
| `app_name` | `OfflineEducationSLM` |
| `app_title` | `Offline Study Helper` |
| `status_ready` | `Active resource: %1$s` |
| `input_placeholder` | `Ask your question…` |
| `action_send` | `Send` |
| `action_cancel` | `Cancel` |
| `action_try_anyway` | `Try anyway` |
| `status_loading_model` | `Loading language model…` |
| `status_preparing_answer` | `Preparing answer…` |
| `status_cancelled` | `Answer generation cancelled.` |
| `invalid_pack_notice` | `One of your study packs couldn't be loaded because it is incomplete or damaged.` |
| `no_packs_available` | `No valid study packs are currently loaded.` |

## Answer Card (`AnswerCardView`)

| Resource Key | Text |
|---|---|
| `steps_heading` | `Steps` |
| `citations_heading` | `Sources` |
| `similar_examples_heading` | `Similar solved examples from your textbook` |
| `badge_approximate` | `Approximate` |

## Canned & Guard Refusal Replies (`PipelineOutcome`)

| Outcome | Resource Key | Text |
|---|---|---|
| `EMPTY_INPUT` | `reply_empty_input` | `Please enter a question to get started.` |
| `GREETING` | `reply_greeting` | `Hello! I'm your offline study helper. Ask me a question from your Math or Tamil textbook.` |
| `SHORT_INPUT` | `reply_short_input` | `Please type a complete question so I can help you.` |
| `MULTI_QUESTION` | `reply_multi_question` | `Please ask one question at a time so I can give you a clear answer.` |
| `REFUSED_PROMPT_INJECTION` | `refusal_prompt_injection` | `I'm here to help with your school subjects. Please ask a textbook or math question.` |
| `REFUSED_UNSAFE` | `refusal_unsafe` | `I can't help with that request. Let's focus on safe school study topics instead.` |
| `REFUSED_OFF_TOPIC` | `refusal_off_topic` | `I can only help with school study topics like Math, Tamil, Science, and Social Studies.` |

## Fallback Reasons (`FallbackReason`)

| FallbackReason | Resource Key | Text |
|---|---|---|
| `WRONG_RESOURCE` (known subject) | `fallback_wrong_resource` | `This looks like a %1$s question. Please switch to the %1$s resource.` |
| `WRONG_RESOURCE` (generic) | `fallback_wrong_resource_generic` | `This question seems to belong to a different resource. Please switch resources.` |
| `NOT_COVERED` | `fallback_not_covered` | `This information isn't in this book.` |
| `UNSUPPORTED_MATH` (deterministic math) | `fallback_unsupported_math` | `I can't solve this type of math problem yet.` |
| `UNSUPPORTED_MATH` (word problem setup) | `fallback_word_problem_setup` | `I couldn't set this problem up reliably.` |
| `UNCERTAIN` | `fallback_uncertain` | `I found a few related passages, though I'm not completely sure they answer your question.` |
| `ANSWER_REJECTED` | `fallback_answer_rejected` | `I couldn't verify an answer, so here are the relevant textbook passages instead.` |
| `ERROR` | `fallback_error` | `Something went wrong while answering your question. Please try again.` |
