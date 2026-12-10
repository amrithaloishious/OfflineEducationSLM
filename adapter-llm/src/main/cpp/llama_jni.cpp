#include <jni.h>
#include <android/log.h>
#include <string>
#include <vector>
#include <cstring>
#include <algorithm>
#include "llama.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "LlamaJNI", __VA_ARGS__)

static bool is_valid_utf8(const std::string & s) {
    size_t i = 0;
    while (i < s.size()) {
        unsigned char c = (unsigned char)s[i];
        size_t len = 0;
        if (c <= 0x7F) len = 1;
        else if ((c & 0xE0) == 0xC0) len = 2;
        else if ((c & 0xF0) == 0xE0) len = 3;
        else if ((c & 0xF8) == 0xF0) len = 4;
        else return false;
        if (i + len > s.size()) return false;
        for (size_t j = 1; j < len; ++j) {
            if (((unsigned char)s[i + j] & 0xC0) != 0x80) return false;
        }
        i += len;
    }
    return true;
}

struct LlamaState {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    int n_ctx = 4096;
    int n_threads = 4;
    std::string cached_prefix;
    std::vector<llama_token> cached_prefix_tokens;
};

static std::vector<llama_token> tokenize_text(const llama_vocab * vocab, const std::string & text, bool add_special) {
    int n_est = -(llama_tokenize(vocab, text.c_str(), (int32_t)text.size(), nullptr, 0, add_special, true));
    if (n_est <= 0) return {};
    std::vector<llama_token> tokens(n_est);
    int n_actual = llama_tokenize(vocab, text.c_str(), (int32_t)text.size(), tokens.data(), (int32_t)tokens.size(), add_special, true);
    if (n_actual < 0) return {};
    tokens.resize(n_actual);
    return tokens;
}

static bool eval_tokens(llama_context * ctx, const std::vector<llama_token> & tokens, int start_pos, int n_batch = 256) {
    for (size_t i = 0; i < tokens.size(); i += n_batch) {
        int cur = (int)std::min((size_t)n_batch, tokens.size() - i);
        llama_batch batch = llama_batch_get_one(const_cast<llama_token *>(tokens.data() + i), cur);
        if (llama_decode(ctx, batch) != 0) {
            return false;
        }
    }
    return true;
}

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_education_offlineslm_adapters_llm_LlamaCppGenerator_nativeInit(
        JNIEnv * env, jobject /*thiz*/, jstring jModelPath, jint nCtx, jint nThreads) {
    llama_backend_init();

    const char * modelPath = env->GetStringUTFChars(jModelPath, nullptr);
    llama_model_params mparams = llama_model_default_params();

    llama_model * model = llama_model_load_from_file(modelPath, mparams);
    env->ReleaseStringUTFChars(jModelPath, modelPath);
    if (!model) return 0;

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = (uint32_t)nCtx;
    cparams.n_batch = 512;
    cparams.n_threads = nThreads;
    cparams.n_threads_batch = nThreads;
    LOGI("Loading model %s (ctx=%d, threads=%d)", modelPath, nCtx, nThreads);

    llama_context * ctx = llama_init_from_model(model, cparams);
    if (!ctx) {
        llama_model_free(model);
        return 0;
    }

    auto * state = new LlamaState();
    state->model = model;
    state->ctx = ctx;
    state->vocab = llama_model_get_vocab(model);
    state->n_ctx = nCtx;
    state->n_threads = nThreads;
    return reinterpret_cast<jlong>(state);
}

JNIEXPORT jint JNICALL
Java_com_education_offlineslm_adapters_llm_LlamaCppGenerator_nativeCountTokens(
        JNIEnv * env, jobject /*thiz*/, jlong handle, jstring jText) {
    auto * state = reinterpret_cast<LlamaState *>(handle);
    if (!state) return 0;
    const char * raw = env->GetStringUTFChars(jText, nullptr);
    std::string text(raw);
    env->ReleaseStringUTFChars(jText, raw);
    return (jint)tokenize_text(state->vocab, text, false).size();
}

JNIEXPORT void JNICALL
Java_com_education_offlineslm_adapters_llm_LlamaCppGenerator_nativeFree(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto * state = reinterpret_cast<LlamaState *>(handle);
    if (!state) return;
    if (state->ctx) llama_free(state->ctx);
    if (state->model) llama_model_free(state->model);
    delete state;
}

JNIEXPORT jint JNICALL
Java_com_education_offlineslm_adapters_llm_LlamaCppGenerator_nativeGenerate(
        JNIEnv * env, jobject /*thiz*/, jlong handle,
        jstring jPrefix, jstring jPrompt,
        jint maxNewTokens, jfloat temperature, jfloat topP,
        jobject callback) {
    auto * state = reinterpret_cast<LlamaState *>(handle);
    if (!state) return -1;

    jclass cbClass = env->GetObjectClass(callback);
    jmethodID onTokenMid = env->GetMethodID(cbClass, "onToken", "(Ljava/lang/String;)Z");

    const char * cPrefix = env->GetStringUTFChars(jPrefix, nullptr);
    std::string prefix(cPrefix);
    env->ReleaseStringUTFChars(jPrefix, cPrefix);

    const char * cPrompt = env->GetStringUTFChars(jPrompt, nullptr);
    std::string prompt(cPrompt);
    env->ReleaseStringUTFChars(jPrompt, cPrompt);

    llama_memory_t mem = llama_get_memory(state->ctx);

    // Prefix KV-cache reuse: if prompt starts with the static system prefix, keep its KV entries!
    std::vector<llama_token> suffix_tokens;
    if (!prefix.empty() && prompt.rfind(prefix, 0) == 0) {
        if (state->cached_prefix != prefix) {
            llama_memory_seq_rm(mem, 0, 0, -1);
            state->cached_prefix = prefix;
            state->cached_prefix_tokens = tokenize_text(state->vocab, prefix, true);
            if (!eval_tokens(state->ctx, state->cached_prefix_tokens, 0)) {
                return -2;
            }
        } else {
            // Clear only dynamic tokens after cached prefix
            llama_memory_seq_rm(mem, 0, (llama_pos)state->cached_prefix_tokens.size(), -1);
        }
        std::string rest = prompt.substr(prefix.size());
        suffix_tokens = tokenize_text(state->vocab, rest, false);
    } else {
        llama_memory_seq_rm(mem, 0, 0, -1);
        state->cached_prefix.clear();
        state->cached_prefix_tokens.clear();
        suffix_tokens = tokenize_text(state->vocab, prompt, true);
    }

    int prefix_len = (int)state->cached_prefix_tokens.size();
    int max_prompt_tokens = state->n_ctx - maxNewTokens - 8;
    if (prefix_len + (int)suffix_tokens.size() > max_prompt_tokens && max_prompt_tokens > prefix_len) {
        suffix_tokens.resize(max_prompt_tokens - prefix_len);
    }

    LOGI("Prompt prefill: prefix=%d suffix=%zu", prefix_len, suffix_tokens.size());
    if (!eval_tokens(state->ctx, suffix_tokens, prefix_len, 512)) {
        return -2;
    }
    LOGI("Prefill done, starting generation...");

    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler * smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(topP, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    std::string utf8_buf;
    for (int i = 0; i < maxNewTokens; ++i) {
        llama_token tok = llama_sampler_sample(smpl, state->ctx, -1);
        if (llama_vocab_is_eog(state->vocab, tok)) break;

        char piece[128];
        int n = llama_token_to_piece(state->vocab, tok, piece, sizeof(piece), 0, false);
        if (n > 0) {
            utf8_buf.append(piece, n);
            if (is_valid_utf8(utf8_buf)) {
                jstring jTok = env->NewStringUTF(utf8_buf.c_str());
                if (jTok) {
                    jboolean keepGoing = env->CallBooleanMethod(callback, onTokenMid, jTok);
                    env->DeleteLocalRef(jTok);
                    utf8_buf.clear();
                    if (!keepGoing) break;
                }
            }
        }

        llama_batch next_batch = llama_batch_get_one(&tok, 1);
        if (llama_decode(state->ctx, next_batch) != 0) break;
    }

    llama_sampler_free(smpl);
    return 0;
}

}
