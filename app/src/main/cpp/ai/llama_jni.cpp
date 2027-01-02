#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstring>
#include <string>
#include <vector>

#include "llama.h"

#define LOG_TAG "WinlatorLlama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

struct Session {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
};

std::atomic<bool> g_cancel{false};

void throwRuntime(JNIEnv * env, const char * message) {
    jclass clazz = env->FindClass("java/lang/RuntimeException");
    if (clazz != nullptr) env->ThrowNew(clazz, message);
}

std::string applyChatTemplate(JNIEnv * env, Session * session, jobjectArray roles, jobjectArray contents) {
    if (session == nullptr || session->model == nullptr) {
        throwRuntime(env, "模型尚未加载");
        return {};
    }
    if (roles == nullptr || contents == nullptr) {
        throwRuntime(env, "聊天消息为空");
        return {};
    }
    const jsize count = env->GetArrayLength(roles);
    if (count != env->GetArrayLength(contents) || count <= 0) {
        throwRuntime(env, "聊天消息参数无效");
        return {};
    }

    struct Message {
        std::string role;
        std::string content;
    };
    std::vector<Message> storage;
    storage.reserve((size_t)count);
    for (jsize i = 0; i < count; i++) {
        jstring role = (jstring)env->GetObjectArrayElement(roles, i);
        jstring content = (jstring)env->GetObjectArrayElement(contents, i);
        if (role == nullptr || content == nullptr) {
            if (role != nullptr) env->DeleteLocalRef(role);
            if (content != nullptr) env->DeleteLocalRef(content);
            throwRuntime(env, "聊天消息不能为空");
            return {};
        }
        const char * roleChars = env->GetStringUTFChars(role, nullptr);
        const char * contentChars = env->GetStringUTFChars(content, nullptr);
        if (roleChars == nullptr || contentChars == nullptr) {
            if (roleChars != nullptr) env->ReleaseStringUTFChars(role, roleChars);
            if (contentChars != nullptr) env->ReleaseStringUTFChars(content, contentChars);
            env->DeleteLocalRef(role);
            env->DeleteLocalRef(content);
            throwRuntime(env, "聊天消息读取失败");
            return {};
        }
        storage.push_back({std::string(roleChars), std::string(contentChars)});
        env->ReleaseStringUTFChars(role, roleChars);
        env->ReleaseStringUTFChars(content, contentChars);
        env->DeleteLocalRef(role);
        env->DeleteLocalRef(content);
    }

    std::vector<llama_chat_message> messages;
    messages.reserve(storage.size());
    for (const Message & message : storage) {
        messages.push_back({message.role.c_str(), message.content.c_str()});
    }

    const char * tmpl = llama_model_chat_template(session->model, nullptr);
    int32_t needed = llama_chat_apply_template(tmpl, messages.data(), messages.size(), true, nullptr, 0);
    if (needed <= 0) {
        throwRuntime(env, "模型没有可用的聊天模板");
        return {};
    }
    std::vector<char> prompt((size_t)needed + 1, '\0');
    int32_t written = llama_chat_apply_template(tmpl, messages.data(), messages.size(), true,
                                                prompt.data(), needed + 1);
    if (written <= 0) {
        throwRuntime(env, "聊天模板格式化失败");
        return {};
    }
    return std::string(prompt.data());
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_winlator_ai_LlamaBridge_nativeLoadModel(JNIEnv * env, jclass, jstring path, jint contextSize, jint threads, jboolean useMmap) {
    const char * pathChars = env->GetStringUTFChars(path, nullptr);
    if (pathChars == nullptr) {
        throwRuntime(env, "model path is null");
        return 0;
    }
    llama_backend_init();
    llama_model_params modelParams = llama_model_default_params();
    modelParams.n_gpu_layers = 0;
    modelParams.use_mmap = useMmap == JNI_TRUE;
    LOGI("model load path=%s use_mmap=%d", pathChars, useMmap == JNI_TRUE ? 1 : 0);
    llama_model * model = llama_model_load_from_file(pathChars, modelParams);
    env->ReleaseStringUTFChars(path, pathChars);
    if (model == nullptr) {
        LOGE("llama_model_load_from_file failed");
        throwRuntime(env, "模型加载失败（文件损坏、格式不支持或内存不足）");
        return 0;
    }

    llama_context_params contextParams = llama_context_default_params();
    contextParams.n_ctx = contextSize > 0 ? (uint32_t)contextSize : 4096;
    contextParams.n_batch = 256;
    contextParams.n_ubatch = 256;
    contextParams.n_threads = threads > 0 ? threads : 4;
    contextParams.n_threads_batch = contextParams.n_threads;
    llama_context * ctx = llama_init_from_model(model, contextParams);
    if (ctx == nullptr) {
        llama_model_free(model);
        LOGE("llama_init_from_model failed");
        throwRuntime(env, "模型上下文创建失败（内存不足）");
        return 0;
    }

    Session * session = new Session();
    session->model = model;
    session->ctx = ctx;
    session->vocab = llama_model_get_vocab(model);
    LOGI("model loaded n_ctx=%u threads=%d", contextParams.n_ctx, contextParams.n_threads);
    return reinterpret_cast<jlong>(session);
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_ai_LlamaBridge_nativeFreeModel(JNIEnv *, jclass, jlong handle) {
    Session * session = reinterpret_cast<Session *>(handle);
    if (session == nullptr) return;
    if (session->ctx != nullptr) llama_free(session->ctx);
    if (session->model != nullptr) llama_model_free(session->model);
    delete session;
}

extern "C" JNIEXPORT void JNICALL
Java_com_winlator_ai_LlamaBridge_nativeCancel(JNIEnv *, jclass) {
    g_cancel.store(true);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_winlator_ai_LlamaBridge_nativeGenerate(JNIEnv * env, jclass, jlong handle, jstring prompt,
                                                 jint maxTokens, jfloat temperature, jint timeoutMs,
                                                 jobject sink) {
    Session * session = reinterpret_cast<Session *>(handle);
    if (session == nullptr || session->ctx == nullptr || session->vocab == nullptr) {
        throwRuntime(env, "模型尚未加载");
        return nullptr;
    }
    const char * promptChars = env->GetStringUTFChars(prompt, nullptr);
    if (promptChars == nullptr) {
        throwRuntime(env, "prompt is null");
        return nullptr;
    }
    std::string promptText(promptChars);
    env->ReleaseStringUTFChars(prompt, promptChars);

    const int32_t nCtx = (int32_t)llama_n_ctx(session->ctx);
    int32_t nPrompt = llama_tokenize(session->vocab, promptText.c_str(), (int32_t)promptText.size(),
                                     nullptr, 0, true, true);
    if (nPrompt < 0) nPrompt = -nPrompt;
    if (nPrompt <= 0 || nPrompt >= nCtx - 32) {
        throwRuntime(env, "prompt too long for local model context");
        return nullptr;
    }
    std::vector<llama_token> tokens((size_t)nPrompt);
    int32_t tokenCount = llama_tokenize(session->vocab, promptText.c_str(), (int32_t)promptText.size(),
                                        tokens.data(), nPrompt, true, true);
    if (tokenCount <= 0 || tokenCount > nPrompt) {
        throwRuntime(env, "tokenize failed");
        return nullptr;
    }
    tokens.resize((size_t)tokenCount);

    g_cancel.store(false);
    llama_memory_clear(llama_get_memory(session->ctx), true);

    bool failed = false;
    std::string error;
    std::string output;
    jmethodID sinkMethod = nullptr;
    if (sink != nullptr) {
        jclass sinkClass = env->GetObjectClass(sink);
        sinkMethod = env->GetMethodID(sinkClass, "onTokenBytes", "([B)V");
        env->DeleteLocalRef(sinkClass);
        if (sinkMethod == nullptr) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            sink = nullptr;
        }
    }
    llama_sampler * sampler = nullptr;
    int32_t nPast = tokenCount;
    const int32_t batchCapacity = std::min<int32_t>(256, tokenCount);
    llama_batch batch = llama_batch_init(batchCapacity, 0, 1);
    const auto started = std::chrono::steady_clock::now();
    const long long timeout = timeoutMs > 0 ? timeoutMs : 120000LL;

    LOGI("generate start promptTokens=%d maxTokens=%d timeoutMs=%lld", tokenCount, maxTokens, timeout);
    for (int32_t offset = 0; offset < tokenCount && !failed; offset += batchCapacity) {
        long long elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now() - started).count();
        if (elapsed > timeout || g_cancel.load()) {
            failed = true;
            error = g_cancel.load() ? "cancelled" : "timeout";
            break;
        }
        const int32_t chunk = std::min<int32_t>(batchCapacity, tokenCount - offset);
        batch.n_tokens = chunk;
        for (int32_t i = 0; i < chunk; i++) {
            const int32_t tokenIndex = offset + i;
            batch.token[i] = tokens[(size_t)tokenIndex];
            batch.pos[i] = tokenIndex;
            batch.n_seq_id[i] = 1;
            batch.seq_id[i][0] = 0;
            batch.logits[i] = (tokenIndex == tokenCount - 1) ? 1 : 0;
        }
        if (llama_decode(session->ctx, batch) != 0) {
            failed = true;
            error = "prompt decode failed";
        }
    }
    long long promptMs = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - started).count();
    LOGI("prompt decode finished elapsedMs=%lld failed=%d cancel=%d", promptMs, failed ? 1 : 0, g_cancel.load() ? 1 : 0);

    if (!failed) {
        llama_sampler_chain_params samplerParams = llama_sampler_chain_default_params();
        sampler = llama_sampler_chain_init(samplerParams);
        if (temperature <= 0.01f) {
            llama_sampler_chain_add(sampler, llama_sampler_init_greedy());
        }
        else {
            llama_sampler_chain_add(sampler, llama_sampler_init_top_k(40));
            llama_sampler_chain_add(sampler, llama_sampler_init_top_p(0.9f, 1));
            llama_sampler_chain_add(sampler, llama_sampler_init_temp(temperature));
            llama_sampler_chain_add(sampler, llama_sampler_init_dist(0xFFFFFFFFu));
        }
    }

    if (!failed) {
        for (int32_t generated = 0; generated < maxTokens; generated++) {
            auto now = std::chrono::steady_clock::now();
            if (std::chrono::duration_cast<std::chrono::milliseconds>(now - started).count() > timeout || g_cancel.load()) {
                failed = true;
                error = g_cancel.load() ? "cancelled" : "timeout";
                break;
            }
            const llama_token id = llama_sampler_sample(sampler, session->ctx, -1);
            if (llama_vocab_is_eog(session->vocab, id)) {
                llama_sampler_accept(sampler, id);
                break;
            }
            llama_sampler_accept(sampler, id);
            char piece[256];
            const int32_t pieceLen = llama_token_to_piece(session->vocab, id, piece, sizeof(piece), 0, true);
            if (pieceLen > 0) {
                output.append(piece, (size_t)pieceLen);
                if (sink != nullptr) {
                    jbyteArray bytes = env->NewByteArray(pieceLen);
                    if (bytes != nullptr) {
                        env->SetByteArrayRegion(bytes, 0, pieceLen, reinterpret_cast<const jbyte *>(piece));
                        env->CallVoidMethod(sink, sinkMethod, bytes);
                        env->DeleteLocalRef(bytes);
                        if (env->ExceptionCheck()) env->ExceptionClear();
                    }
                }
                size_t endMarker = output.find("<|im_end|>");
                if (endMarker != std::string::npos) {
                    output.erase(endMarker);
                    break;
                }
            }
            if (nPast >= nCtx - 1) break;
            batch.n_tokens = 1;
            batch.token[0] = id;
            batch.pos[0] = nPast;
            batch.n_seq_id[0] = 1;
            batch.seq_id[0][0] = 0;
            batch.logits[0] = 1;
            if (llama_decode(session->ctx, batch) != 0) {
                failed = true;
                error = "token decode failed";
                break;
            }
            nPast++;
        }
    }

    if (sampler != nullptr) llama_sampler_free(sampler);
    llama_batch_free(batch);
    long long totalMs = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - started).count();
    LOGI("generate finished elapsedMs=%lld outputChars=%zu failed=%d error=%s",
         totalMs, output.size(), failed ? 1 : 0, error.c_str());
    if (failed) {
        LOGE("generate failed: %s", error.c_str());
        throwRuntime(env, error.c_str());
        return nullptr;
    }
    return env->NewStringUTF(output.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_winlator_ai_LlamaBridge_nativeApplyChatTemplate(JNIEnv * env, jclass, jlong handle,
                                                         jobjectArray roles, jobjectArray contents) {
    Session * session = reinterpret_cast<Session *>(handle);
    std::string prompt = applyChatTemplate(env, session, roles, contents);
    if (env->ExceptionCheck()) return nullptr;
    return env->NewStringUTF(prompt.c_str());
}
