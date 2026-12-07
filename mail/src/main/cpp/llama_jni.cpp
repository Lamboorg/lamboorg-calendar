// JNI bridge to llama.cpp for Lamboorg Mail's on-device writing assistant.
#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <string>
#include <vector>
#include "llama.h"

#define TAG "LamboorgLLM"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {
struct Engine {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    int n_ctx = 0;
    std::atomic<bool> stop{false};
};
bool g_backend = false;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_lamboorg_mail_assistant_LlamaNative_load(JNIEnv * env, jclass, jstring jpath, jint n_ctx, jint n_threads) {
    if (!g_backend) { llama_backend_init(); g_backend = true; }
    const char * path = env->GetStringUTFChars(jpath, nullptr);
    llama_model_params mp = llama_model_default_params();
    mp.use_mmap = true;
    llama_model * model = llama_model_load_from_file(path, mp);
    env->ReleaseStringUTFChars(jpath, path);
    if (!model) { LOGE("model load failed"); return 0; }
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) n_ctx;
    cp.n_batch = (uint32_t) n_ctx;
    cp.n_threads = n_threads;
    cp.n_threads_batch = n_threads;
    llama_context * ctx = llama_init_from_model(model, cp);
    if (!ctx) { LOGE("context failed"); llama_model_free(model); return 0; }
    auto * e = new Engine();
    e->model = model;
    e->ctx = ctx;
    e->vocab = llama_model_get_vocab(model);
    e->n_ctx = n_ctx;
    return reinterpret_cast<jlong>(e);
}

// Returns the number of generated tokens, or a negative error code:
// -1 bad handle, -2 prompt too long, -3 tokenize failed, -4 decode failed.
extern "C" JNIEXPORT jint JNICALL
Java_com_lamboorg_mail_assistant_LlamaNative_generate(JNIEnv * env, jclass, jlong handle, jbyteArray jprompt, jint max_tokens,
                                                      jfloat temp, jfloat top_p, jobject sink) {
    auto * e = reinterpret_cast<Engine *>(handle);
    if (!e) return -1;
    e->stop = false;

    jsize len = env->GetArrayLength(jprompt);
    std::string prompt(len, '\0');
    env->GetByteArrayRegion(jprompt, 0, len, reinterpret_cast<jbyte *>(&prompt[0]));

    llama_memory_clear(llama_get_memory(e->ctx), true);

    int n = -llama_tokenize(e->vocab, prompt.c_str(), (int32_t) prompt.size(), nullptr, 0, true, true);
    if (n <= 0) return -3;
    if (n + max_tokens > e->n_ctx) return -2;
    std::vector<llama_token> tokens(n);
    if (llama_tokenize(e->vocab, prompt.c_str(), (int32_t) prompt.size(), tokens.data(), n, true, true) < 0) return -3;

    llama_sampler * smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(top_p, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(temp));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    jclass cls = env->GetObjectClass(sink);
    jmethodID on_bytes = env->GetMethodID(cls, "onBytes", "([B)Z");

    llama_batch batch = llama_batch_get_one(tokens.data(), (int32_t) tokens.size());
    int generated = 0;
    llama_token tok;
    char buf[256];
    while (generated < max_tokens && !e->stop) {
        if (llama_decode(e->ctx, batch)) { llama_sampler_free(smpl); return -4; }
        tok = llama_sampler_sample(smpl, e->ctx, -1);
        if (llama_vocab_is_eog(e->vocab, tok)) break;
        int m = llama_token_to_piece(e->vocab, tok, buf, sizeof(buf), 0, false);
        if (m > 0) {
            jbyteArray arr = env->NewByteArray(m);
            env->SetByteArrayRegion(arr, 0, m, reinterpret_cast<jbyte *>(buf));
            jboolean go_on = env->CallBooleanMethod(sink, on_bytes, arr);
            env->DeleteLocalRef(arr);
            if (env->ExceptionCheck() || !go_on) break;
        }
        generated++;
        batch = llama_batch_get_one(&tok, 1);
    }
    llama_sampler_free(smpl);
    return generated;
}

extern "C" JNIEXPORT void JNICALL
Java_com_lamboorg_mail_assistant_LlamaNative_stop(JNIEnv *, jclass, jlong handle) {
    auto * e = reinterpret_cast<Engine *>(handle);
    if (e) e->stop = true;
}

extern "C" JNIEXPORT void JNICALL
Java_com_lamboorg_mail_assistant_LlamaNative_free(JNIEnv *, jclass, jlong handle) {
    auto * e = reinterpret_cast<Engine *>(handle);
    if (!e) return;
    llama_free(e->ctx);
    llama_model_free(e->model);
    delete e;
}
