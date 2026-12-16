#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

#include "llama.h"

#define LOG_TAG "LlamaAndroid"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

struct LlamaInstance {
    llama_model* model = nullptr;
    llama_context* ctx = nullptr;
    const llama_vocab* vocab = nullptr;
    std::atomic<bool> cancelRequested{false};

    ~LlamaInstance() {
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

bool endsWithAny(const std::string& text, const std::vector<std::string>& stops) {
    for (const auto& s : stops) {
        if (!s.empty() && text.size() >= s.size() &&
            text.compare(text.size() - s.size(), s.size(), s) == 0) {
            return true;
        }
    }
    return false;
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
    LOGI("Loaded model %s (n_ctx=%d, threads=%d)", modelPath.c_str(), contextSize, threads);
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
    jobjectArray jStopTokens,
    jobject callback
) {
    auto* instance = reinterpret_cast<LlamaInstance*>(handle);
    if (!instance || !instance->ctx || !instance->vocab) return -1;

    instance->cancelRequested.store(false);
    llama_memory_clear(llama_get_memory(instance->ctx), true);

    const std::string prompt = jstringToStdString(env, jPrompt);
    std::vector<std::string> stopTokens;
    if (jStopTokens) {
        const jsize count = env->GetArrayLength(jStopTokens);
        for (jsize i = 0; i < count; ++i) {
            auto jStop = static_cast<jstring>(env->GetObjectArrayElement(jStopTokens, i));
            stopTokens.push_back(jstringToStdString(env, jStop));
            env->DeleteLocalRef(jStop);
        }
    }

    const int nPrompt = -llama_tokenize(instance->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()), nullptr, 0, true, true);
    if (nPrompt <= 0) return -2;

    std::vector<llama_token> tokens(nPrompt);
    if (llama_tokenize(instance->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()), tokens.data(), nPrompt, true, true) < 0) {
        return -2;
    }

    llama_sampler* sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(sampler, llama_sampler_init_top_p(topP, 1));
    llama_sampler_chain_add(sampler, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    const int nCtx = static_cast<int>(llama_n_ctx(instance->ctx));
    const int nBatch = std::max(1, static_cast<int>(llama_n_batch(instance->ctx)));
    if (nPrompt >= nCtx) {
        LOGE("Prompt too long for context: nPrompt=%d, n_ctx=%d", nPrompt, nCtx);
        llama_sampler_free(sampler);
        return -4;
    }

    jclass cbClass = env->GetObjectClass(callback);
    jmethodID onTokenMethod = env->GetMethodID(cbClass, "onToken", "(Ljava/lang/String;)Z");

    const auto tPrefillStart = std::chrono::steady_clock::now();
    for (int pos = 0; pos < nPrompt; pos += nBatch) {
        if (instance->cancelRequested.load()) {
            llama_sampler_free(sampler);
            return 0;
        }
        const int chunk = std::min(nBatch, nPrompt - pos);
        llama_batch batch = llama_batch_get_one(tokens.data() + pos, chunk);
        if (llama_decode(instance->ctx, batch) != 0) {
            LOGE("llama_decode failed at prompt pos=%d/%d (n_ctx=%d, n_batch=%d)", pos, nPrompt, nCtx, nBatch);
            llama_sampler_free(sampler);
            return -3;
        }
    }
    const auto tPrefillEnd = std::chrono::steady_clock::now();
    const auto prefillMs = std::chrono::duration_cast<std::chrono::milliseconds>(tPrefillEnd - tPrefillStart).count();
    LOGI("Prefill done (%d prompt tokens in %lld ms)", nPrompt, static_cast<long long>(prefillMs));

    const int remainingCtx = std::max(0, nCtx - nPrompt - 1);
    const int effectiveMaxNewTokens = std::min(static_cast<int>(maxNewTokens), remainingCtx);

    std::string generated;
    char pieceBuf[256];
    int generatedCount = 0;

    for (int i = 0; i < effectiveMaxNewTokens; ++i) {
        if (instance->cancelRequested.load()) break;

        llama_token nextToken = llama_sampler_sample(sampler, instance->ctx, -1);
        if (llama_vocab_is_eog(instance->vocab, nextToken)) break;

        int n = llama_token_to_piece(instance->vocab, nextToken, pieceBuf, sizeof(pieceBuf), 0, true);
        if (n > 0) {
            std::string piece(pieceBuf, n);
            generated += piece;
            ++generatedCount;
            if (endsWithAny(generated, stopTokens)) break;

            jstring jPiece = env->NewStringUTF(piece.c_str());
            jboolean keepGoing = env->CallBooleanMethod(callback, onTokenMethod, jPiece);
            env->DeleteLocalRef(jPiece);
            if (!keepGoing) break;
        }

        llama_batch batch = llama_batch_get_one(&nextToken, 1);
        if (llama_decode(instance->ctx, batch) != 0) break;
    }

    const auto tGenEnd = std::chrono::steady_clock::now();
    const auto genMs = std::chrono::duration_cast<std::chrono::milliseconds>(tGenEnd - tPrefillEnd).count();
    LOGI("Generation done (%d tokens in %lld ms)", generatedCount, static_cast<long long>(genMs));

    llama_sampler_free(sampler);
    return 0;
}

} // extern "C"
