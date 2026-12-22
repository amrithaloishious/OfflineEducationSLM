#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstring>
#include <exception>
#include <memory>
#include <string>
#include <vector>

#include "llama.h"
#include "chat.h"

#define LOG_TAG "LlamaAndroid"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

struct LlamaInstance {
    llama_model* model = nullptr;
    llama_context* ctx = nullptr;
    const llama_vocab* vocab = nullptr;
    common_chat_templates_ptr chatTemplates;
    std::atomic<bool> cancelRequested{false};
    int lastStopReason = 0; // 0=EOS, 1=MAX_TOKENS, 2=STOP_STRING, 3=CANCEL, 4=ERROR
    int lastGeneratedTokens = 0;

    ~LlamaInstance() {
        chatTemplates.reset();
        if (ctx) llama_free(ctx);
        if (model) llama_model_free(model);
    }
};

std::string jstringToStdString(JNIEnv* env, jstring str) {
    if (!str) return {};
    const char* chars = env->GetStringUTFChars(str, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(str, chars);
    return out;
}

jstring utf8BytesToJString(JNIEnv* env, const char* data, size_t len, jclass stringClass, jmethodID ctor, jstring utf8Name) {
    jbyteArray bytes = env->NewByteArray(static_cast<jsize>(len));
    if (!bytes) return nullptr;
    env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(len), reinterpret_cast<const jbyte*>(data));
    jstring result = static_cast<jstring>(env->NewObject(stringClass, ctor, bytes, utf8Name));
    env->DeleteLocalRef(bytes);
    return result;
}

// Returns the largest prefix length <= maxLen that ends cleanly on a UTF-8 codepoint boundary.
size_t utf8SafePrefixLength(const std::string& s, size_t maxLen) {
    const size_t limit = std::min(maxLen, s.size());
    if (limit == 0) return 0;

    // Scan back up to 3 bytes to see if limit splits a multi-byte UTF-8 sequence.
    size_t start = limit;
    while (start > 0 && (limit - start) < 4) {
        unsigned char b = static_cast<unsigned char>(s[start - 1]);
        if ((b & 0x80) == 0) {
            return limit;
        }
        if ((b & 0xC0) == 0xC0) {
            size_t seqLen = 1;
            if ((b & 0xE0) == 0xC0) seqLen = 2;
            else if ((b & 0xF0) == 0xE0) seqLen = 3;
            else if ((b & 0xF8) == 0xF0) seqLen = 4;
            else return start - 1;

            size_t avail = limit - (start - 1);
            return (avail >= seqLen) ? limit : (start - 1);
        }
        --start;
    }
    return start;
}

size_t findEarliestStop(const std::string& text, const std::vector<std::string>& stops) {
    size_t earliest = std::string::npos;
    for (const auto& s : stops) {
        if (s.empty()) continue;
        size_t pos = text.find(s);
        if (pos != std::string::npos && (earliest == std::string::npos || pos < earliest)) {
            earliest = pos;
        }
    }
    return earliest;
}

// Maximum trailing suffix of `text` that could be a non-empty prefix of any stop token.
size_t maxTrailingStopPrefix(const std::string& text, const std::vector<std::string>& stops) {
    size_t maxMatch = 0;
    for (const auto& s : stops) {
        if (s.empty()) continue;
        const size_t checkMax = std::min(text.size(), s.size() - 1);
        for (size_t k = checkMax; k > maxMatch; --k) {
            if (text.compare(text.size() - k, k, s, 0, k) == 0) {
                maxMatch = k;
                break;
            }
        }
    }
    return maxMatch;
}

void appendUniqueStop(std::vector<std::string>& stops, const std::string& s) {
    if (s.empty()) return;
    if (std::find(stops.begin(), stops.end(), s) == stops.end()) {
        stops.push_back(s);
    }
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_education_offlineslm_adapters_llm_LlamaCppNative_nativeLoadModel(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jModelPath,
    jint contextSize,
    jint threads
) {
    llama_backend_init();

    const std::string modelPath = jstringToStdString(env, jModelPath);
    llama_model_params mparams = llama_model_default_params();
    llama_model* model = llama_model_load_from_file(modelPath.c_str(), mparams);
    if (!model) {
        LOGE("Failed to load GGUF model: %s", modelPath.c_str());
        return 0L;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(contextSize);
    cparams.n_threads = threads;
    cparams.n_threads_batch = threads;

    llama_context* ctx = llama_init_from_model(model, cparams);
    if (!ctx) {
        LOGE("Failed to create llama_context (n_ctx=%d)", contextSize);
        llama_model_free(model);
        return 0L;
    }

    auto* instance = new LlamaInstance();
    instance->model = model;
    instance->ctx = ctx;
    instance->vocab = llama_model_get_vocab(model);
    try {
        instance->chatTemplates = common_chat_templates_init(model, "");
    } catch (const std::exception& e) {
        LOGW("Failed to initialize GGUF Jinja chat templates: %s", e.what());
    }
    LOGI("Loaded model %s (n_ctx=%d, threads=%d, jinja=%s)",
         modelPath.c_str(), contextSize, threads,
         instance->chatTemplates ? "ready" : "fallback");
    return reinterpret_cast<jlong>(instance);
}

JNIEXPORT void JNICALL
Java_com_education_offlineslm_adapters_llm_LlamaCppNative_nativeUnloadModel(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    auto* instance = reinterpret_cast<LlamaInstance*>(handle);
    delete instance;
}

JNIEXPORT jint JNICALL
Java_com_education_offlineslm_adapters_llm_LlamaCppNative_nativeCountTokens(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jstring jText
) {
    auto* instance = reinterpret_cast<LlamaInstance*>(handle);
    if (!instance || !instance->vocab) return 0;

    const std::string text = jstringToStdString(env, jText);
    if (text.empty()) return 0;
    const int n = -llama_tokenize(instance->vocab, text.c_str(), static_cast<int32_t>(text.size()), nullptr, 0, true, true);
    return n > 0 ? n : 0;
}

JNIEXPORT void JNICALL
Java_com_education_offlineslm_adapters_llm_LlamaCppNative_nativeCancel(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    auto* instance = reinterpret_cast<LlamaInstance*>(handle);
    if (instance) {
        instance->cancelRequested.store(true);
    }
}

JNIEXPORT jint JNICALL
Java_com_education_offlineslm_adapters_llm_LlamaCppNative_nativeGenerate(
    JNIEnv* env,
    jobject /* thiz */,
    jlong handle,
    jstring jPrompt,
    jint maxNewTokens,
    jfloat temperature,
    jfloat topP,
    jint topK,
    jobjectArray jStopTokens,
    jobjectArray jMsgRoles,
    jobjectArray jMsgContents,
    jboolean enableThinking,
    jstring jGrammar,
    jobject callback
) {
    auto* instance = reinterpret_cast<LlamaInstance*>(handle);
    if (!instance || !instance->ctx || !instance->vocab) return -1;
    if (maxNewTokens <= 0 || !callback) return -2;

    instance->cancelRequested.store(false);
    llama_memory_clear(llama_get_memory(instance->ctx), true);

    std::vector<std::string> stopTokens;
    if (jStopTokens) {
        const jsize count = env->GetArrayLength(jStopTokens);
        for (jsize i = 0; i < count; ++i) {
            auto jStop = static_cast<jstring>(env->GetObjectArrayElement(jStopTokens, i));
            appendUniqueStop(stopTokens, jstringToStdString(env, jStop));
            env->DeleteLocalRef(jStop);
        }
    }

    std::string prompt;
    if (instance->chatTemplates && jMsgRoles && jMsgContents) {
        const jsize nRoles = env->GetArrayLength(jMsgRoles);
        const jsize nContents = env->GetArrayLength(jMsgContents);
        if (nRoles > 0 && nRoles == nContents) {
            std::vector<common_chat_msg> allMsgs;
            allMsgs.reserve(static_cast<size_t>(nRoles));
            for (jsize i = 0; i < nRoles; ++i) {
                auto jRole = static_cast<jstring>(env->GetObjectArrayElement(jMsgRoles, i));
                auto jContent = static_cast<jstring>(env->GetObjectArrayElement(jMsgContents, i));
                common_chat_msg msg;
                msg.role = jstringToStdString(env, jRole);
                msg.content = jstringToStdString(env, jContent);
                allMsgs.push_back(std::move(msg));
                env->DeleteLocalRef(jRole);
                env->DeleteLocalRef(jContent);
            }

            // If the final turn is an incomplete assistant continuation prefix, format preceding
            // system/user turns with Jinja (add_generation_prompt = true) and append the prefix.
            std::string assistantPrefix;
            if (!allMsgs.empty() && allMsgs.back().role == "assistant") {
                assistantPrefix = std::move(allMsgs.back().content);
                allMsgs.pop_back();
            }

            if (!allMsgs.empty()) {
                common_chat_templates_inputs inputs;
                inputs.messages = std::move(allMsgs);
                inputs.use_jinja = true;
                inputs.add_generation_prompt = true;
                inputs.enable_thinking = (enableThinking == JNI_TRUE);
                try {
                    common_chat_params chatParams = common_chat_templates_apply(instance->chatTemplates.get(), inputs);
                    prompt = chatParams.prompt.str();
                    prompt += assistantPrefix;
                    for (const auto& stop : chatParams.additional_stops) {
                        appendUniqueStop(stopTokens, stop);
                    }
                } catch (const std::exception& e) {
                    LOGW("Jinja chat template apply failed (%s); using fallback prompt.", e.what());
                }
            }
        }
    }

    if (prompt.empty()) {
        prompt = jstringToStdString(env, jPrompt);
    }
    if (prompt.empty()) return -2;

    const int nPrompt = -llama_tokenize(instance->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()), nullptr, 0, true, true);
    if (nPrompt <= 0) {
        LOGE("Prompt tokenization failed (nPrompt=%d)", nPrompt);
        return -2;
    }

    std::vector<llama_token> tokens(nPrompt);
    if (llama_tokenize(instance->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()), tokens.data(), nPrompt, true, true) < 0) {
        LOGE("Prompt tokenization buffer fill failed");
        return -2;
    }

    const int nCtx = static_cast<int>(llama_n_ctx(instance->ctx));
    const int nBatch = std::max(1, static_cast<int>(llama_n_batch(instance->ctx)));
    if (nPrompt >= nCtx) {
        LOGE("Prompt too long for context: nPrompt=%d, n_ctx=%d", nPrompt, nCtx);
        return -4;
    }

    llama_sampler* sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (jGrammar) {
        const std::string grammarStr = jstringToStdString(env, jGrammar);
        if (!grammarStr.empty()) {
            llama_sampler* grm = llama_sampler_init_grammar(instance->vocab, grammarStr.c_str(), "root");
            if (grm) {
                llama_sampler_chain_add(sampler, grm);
            } else {
                LOGW("Failed to parse GBNF grammar; proceeding unconstrained.");
            }
        }
    }
    if (topK > 0) {
        llama_sampler_chain_add(sampler, llama_sampler_init_top_k(topK));
    }
    if (topP > 0.0f && topP < 1.0f) {
        llama_sampler_chain_add(sampler, llama_sampler_init_top_p(topP, 1));
    }
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(sampler, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(sampler, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }

    jclass cbClass = env->GetObjectClass(callback);
    jmethodID onTokenMethod = cbClass ? env->GetMethodID(cbClass, "onToken", "(Ljava/lang/String;)Z") : nullptr;
    jclass stringClass = env->FindClass("java/lang/String");
    jmethodID stringCtor = stringClass ? env->GetMethodID(stringClass, "<init>", "([BLjava/lang/String;)V") : nullptr;
    jstring utf8Name = env->NewStringUTF("UTF-8");
    if (!onTokenMethod || !stringCtor || !utf8Name) {
        llama_sampler_free(sampler);
        if (utf8Name) env->DeleteLocalRef(utf8Name);
        if (stringClass) env->DeleteLocalRef(stringClass);
        if (cbClass) env->DeleteLocalRef(cbClass);
        return -5;
    }

    const auto tPrefillStart = std::chrono::steady_clock::now();
    for (int pos = 0; pos < nPrompt; pos += nBatch) {
        if (instance->cancelRequested.load()) {
            llama_sampler_free(sampler);
            env->DeleteLocalRef(utf8Name);
            env->DeleteLocalRef(stringClass);
            env->DeleteLocalRef(cbClass);
            return 0;
        }
        const int chunk = std::min(nBatch, nPrompt - pos);
        llama_batch batch = llama_batch_get_one(tokens.data() + pos, chunk);
        if (llama_decode(instance->ctx, batch) != 0) {
            LOGE("llama_decode failed at prompt pos=%d/%d (n_ctx=%d, n_batch=%d)", pos, nPrompt, nCtx, nBatch);
            llama_sampler_free(sampler);
            env->DeleteLocalRef(utf8Name);
            env->DeleteLocalRef(stringClass);
            env->DeleteLocalRef(cbClass);
            return -3;
        }
    }
    const auto tPrefillEnd = std::chrono::steady_clock::now();
    const auto prefillMs = std::chrono::duration_cast<std::chrono::milliseconds>(tPrefillEnd - tPrefillStart).count();
    LOGI("Prefill done (%d prompt tokens in %lld ms)", nPrompt, static_cast<long long>(prefillMs));

    const int remainingCtx = std::max(0, nCtx - nPrompt - 1);
    const int effectiveMaxNewTokens = std::min(static_cast<int>(maxNewTokens), remainingCtx);

    std::string pending;
    char pieceBuf[512];
    int generatedCount = 0;
    int status = 0;
    int stopReason = 1; // default MAX_TOKENS if loop finishes

    auto emitChunk = [&](const std::string& chunk) -> bool {
        if (chunk.empty()) return true;
        jstring jPiece = utf8BytesToJString(env, chunk.data(), chunk.size(), stringClass, stringCtor, utf8Name);
        if (!jPiece) {
            status = -5;
            stopReason = 4;
            return false;
        }
        jboolean keepGoing = env->CallBooleanMethod(callback, onTokenMethod, jPiece);
        env->DeleteLocalRef(jPiece);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            status = -5;
            stopReason = 4;
            return false;
        }
        return keepGoing == JNI_TRUE;
    };

    for (int i = 0; i < effectiveMaxNewTokens; ++i) {
        if (instance->cancelRequested.load()) {
            stopReason = 3;
            break;
        }

        llama_token nextToken = llama_sampler_sample(sampler, instance->ctx, -1);
        if (llama_vocab_is_eog(instance->vocab, nextToken)) {
            stopReason = 0;
            break;
        }

        int n = llama_token_to_piece(instance->vocab, nextToken, pieceBuf, sizeof(pieceBuf), 0, true);
        if (n > 0) {
            pending.append(pieceBuf, static_cast<size_t>(n));
            ++generatedCount;

            size_t stopPos = findEarliestStop(pending, stopTokens);
            if (stopPos != std::string::npos) {
                pending.resize(stopPos);
                stopReason = 2;
                break;
            }

            const size_t holdback = maxTrailingStopPrefix(pending, stopTokens);
            const size_t candidateLen = pending.size() > holdback ? pending.size() - holdback : 0;
            const size_t safeLen = utf8SafePrefixLength(pending, candidateLen);
            if (safeLen > 0) {
                if (!emitChunk(pending.substr(0, safeLen))) {
                    if (instance->cancelRequested.load()) stopReason = 3;
                    break;
                }
                pending.erase(0, safeLen);
            }
        }

        llama_batch batch = llama_batch_get_one(&nextToken, 1);
        if (llama_decode(instance->ctx, batch) != 0) {
            LOGE("llama_decode failed during token generation at step %d", i);
            status = -4;
            stopReason = 4;
            break;
        }
    }

    instance->lastStopReason = stopReason;
    instance->lastGeneratedTokens = generatedCount;

    if (status == 0 && !instance->cancelRequested.load() && !pending.empty()) {
        size_t stopPos = findEarliestStop(pending, stopTokens);
        if (stopPos != std::string::npos) {
            pending.resize(stopPos);
        }
        const size_t safeLen = utf8SafePrefixLength(pending, pending.size());
        if (safeLen > 0) {
            emitChunk(pending.substr(0, safeLen));
        }
    }

    const auto tGenEnd = std::chrono::steady_clock::now();
    const auto genMs = std::chrono::duration_cast<std::chrono::milliseconds>(tGenEnd - tPrefillEnd).count();
    LOGI("Generation done (%d tokens in %lld ms)", generatedCount, static_cast<long long>(genMs));

    llama_sampler_free(sampler);
    env->DeleteLocalRef(utf8Name);
    env->DeleteLocalRef(stringClass);
    env->DeleteLocalRef(cbClass);
    return status;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_education_offlineslm_adapters_llm_LlamaCppNative_nativeLastStopReason(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    auto* instance = reinterpret_cast<LlamaInstance*>(handle);
    return instance ? static_cast<jint>(instance->lastStopReason) : 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_education_offlineslm_adapters_llm_LlamaCppNative_nativeLastGeneratedTokens(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle
) {
    auto* instance = reinterpret_cast<LlamaInstance*>(handle);
    return instance ? static_cast<jint>(instance->lastGeneratedTokens) : 0;
}

} // extern "C"
