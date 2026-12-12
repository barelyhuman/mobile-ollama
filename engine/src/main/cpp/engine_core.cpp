#include "engine_core.h"

#include "chat.h"
#include "common.h"
#include "json.h"
#include "llama.h"
#include "sampling.h"

#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <vector>

struct kamal_engine {
    llama_model *             model = nullptr;
    llama_context *           ctx   = nullptr;
    common_chat_templates_ptr tmpls;
    int                       n_ctx   = 0;
    int                       n_batch = 512;
    std::atomic<bool>         abort{false};
};

static std::mutex g_log_mutex;
static std::string g_backend_log;

static bool is_backend_line(const char * text) {
    static const char * keywords[] = {"offload", "OpenCL", "Adreno", "ggml_opencl", "device", "backend", "GPU", "Vulkan", "CPU buffer", "model buffer"};
    for (const char * k : keywords) if (strstr(text, k)) return true;
    return false;
}

static void log_to_stderr(enum ggml_log_level level, const char * text, void *) {
    // Warnings and errors to stderr: the default info output is very chatty. The few info lines about which
    // device the model went to are kept so the app can show them (bounded, so a long session cannot grow it).
    if (level >= GGML_LOG_LEVEL_WARN) {
        fputs(text, stderr);
    }
    if (level >= GGML_LOG_LEVEL_INFO && is_backend_line(text)) {
        std::lock_guard<std::mutex> lock(g_log_mutex);
        if (g_backend_log.size() < 6000) g_backend_log += text;
    }
}

std::string kamal_backend_log() {
    std::lock_guard<std::mutex> lock(g_log_mutex);
    return g_backend_log;
}

void kamal_backend_init(const std::string & backend_dir, const std::string & cache_dir) {
    static std::once_flag once;
    std::call_once(once, [&] {
        if (!cache_dir.empty()) {
            // Compiling the GPU kernels takes seconds; the driver backend keeps the result in this folder.
            setenv("GGML_OPENCL_KERNEL_CACHE_DIR", cache_dir.c_str(), 1);
        }
        llama_log_set(log_to_stderr, nullptr);
        if (backend_dir.empty()) {
            ggml_backend_load_all();
        } else {
            ggml_backend_load_all_from_path(backend_dir.c_str());
        }
        llama_backend_init();
    });
}

kamal_engine * kamal_load(const std::string & path, int n_ctx, int n_threads, bool use_gpu, std::string & error) {
    auto * e = new kamal_engine();
    llama_model_params mp = llama_model_default_params();
    // The default is "all layers on any GPU there is"; say 0 explicitly when the GPU is switched off.
    mp.n_gpu_layers = use_gpu ? -1 : 0;
    e->model = llama_model_load_from_file(path.c_str(), mp);
    if (!e->model) {
        error = "Could not read the model file (is it a valid GGUF?)";
        delete e;
        return nullptr;
    }
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx           = (uint32_t) n_ctx;
    cp.n_batch         = (uint32_t) e->n_batch;
    cp.n_ubatch        = (uint32_t) e->n_batch;
    cp.n_threads       = n_threads;
    cp.n_threads_batch = n_threads;
    cp.abort_callback      = [](void * flag) { return static_cast<std::atomic<bool> *>(flag)->load(); };
    cp.abort_callback_data = &e->abort;
    e->ctx = llama_init_from_model(e->model, cp);
    if (!e->ctx) {
        error = "Not enough memory for this model with this context size. Lower the context size in Settings or pick a smaller model.";
        llama_model_free(e->model);
        delete e;
        return nullptr;
    }
    e->n_ctx = (int) llama_n_ctx(e->ctx);
    e->tmpls = common_chat_templates_init(e->model, "");
    if (!e->tmpls) {
        error = "This model has no usable chat template.";
        llama_free(e->ctx);
        llama_model_free(e->model);
        delete e;
        return nullptr;
    }
    return e;
}

void kamal_interrupt(kamal_engine * e) {
    if (e) e->abort = true;
}

void kamal_free(kamal_engine * e) {
    if (!e) return;
    e->tmpls.reset();
    llama_free(e->ctx);
    llama_model_free(e->model);
    delete e;
}

// --- helpers ---

static std::string json_string(const std::string & s) {
    std::string out = "\"";
    for (unsigned char c : s) {
        switch (c) {
            case '"':  out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n";  break;
            case '\r': out += "\\r";  break;
            case '\t': out += "\\t";  break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    snprintf(buf, sizeof buf, "\\u%04x", c);
                    out += buf;
                } else {
                    out += (char) c;
                }
        }
    }
    return out + "\"";
}

static std::string error_json(const std::string & message) {
    return "{\"error\":" + json_string(message) + "}";
}

// Length of the longest prefix of s that is made of whole UTF-8 characters.
static size_t valid_utf8_prefix(const std::string & s) {
    size_t i = 0, ok = 0;
    while (i < s.size()) {
        unsigned char c = s[i];
        size_t n = c < 0x80 ? 1 : (c >> 5) == 0x6 ? 2 : (c >> 4) == 0xE ? 3 : (c >> 3) == 0x1E ? 4 : 0;
        if (n == 0) { i++; ok = i; continue; }          // stray byte: let it through rather than stall
        if (i + n > s.size()) break;                    // incomplete character at the end: hold it back
        i += n;
        ok = i;
    }
    return ok;
}

static bool ends_with(const std::string & s, const std::string & suffix) {
    return !suffix.empty() && s.size() >= suffix.size() && s.compare(s.size() - suffix.size(), suffix.size(), suffix) == 0;
}

// --- chat ---

std::string kamal_chat(kamal_engine * e, const std::string & messages_json, const std::string & tools_json,
                       float temperature, int max_tokens, bool think,
                       const std::function<bool(const std::string &)> & on_piece) {
    try {
        e->abort = false;
        const llama_vocab * vocab = llama_model_get_vocab(e->model);

        common_chat_templates_inputs in;
        in.messages            = common_chat_msgs_parse_oaicompat(common_json::parse(messages_json));
        in.use_jinja           = true;
        in.add_generation_prompt = true;
        in.reasoning_format    = COMMON_REASONING_FORMAT_AUTO;
        in.enable_thinking     = think;
        in.parallel_tool_calls = false;
        if (!tools_json.empty() && tools_json != "[]") {
            in.tools       = common_chat_tools_parse_oaicompat(common_json::parse(tools_json));
            in.tool_choice = COMMON_CHAT_TOOL_CHOICE_AUTO;
        }

        common_chat_session session(e->tmpls.get(), vocab, in);

        // Text the app sent (parts marked as input) is tokenized without special tokens, so a message that
        // contains "<|im_start|>" cannot forge a turn. Template text keeps its special tokens.
        std::vector<llama_token> prompt;
        bool first = true;
        for (const auto & part : session.prompt().parts) {
            auto t = common_tokenize(vocab, part.text, /*add_special*/ first, /*parse_special*/ !part.is_input);
            prompt.insert(prompt.end(), t.begin(), t.end());
            first = false;
        }
        const int n_prompt = (int) prompt.size();
        if (n_prompt == 0) return error_json("The prompt came out empty.");
        if (n_prompt + 16 > e->n_ctx) {
            return error_json("This conversation is too long for the context window (" + std::to_string(n_prompt) +
                              " tokens of " + std::to_string(e->n_ctx) + "). Start a new thread or raise the context size in Settings.");
        }
        max_tokens = std::min(max_tokens, e->n_ctx - n_prompt - 1);

        llama_memory_clear(llama_get_memory(e->ctx), true);

        common_params_sampling sp;
        sp.temp = temperature;
        session.apply_sampling(sp);
        common_sampler_ptr smpl(common_sampler_init(e->model, sp));
        if (!smpl) return error_json("Could not set up sampling for this model.");

        using clock = std::chrono::steady_clock;
        const auto t_start = clock::now();

        // Prompt, in chunks the context accepts.
        common_batch batch(e->ctx);
        for (int i = 0; i < n_prompt; i += e->n_batch) {
            const int n = std::min(e->n_batch, n_prompt - i);
            batch.clear();
            for (int j = 0; j < n; j++) batch.add(prompt[i + j], i + j, 0, i + j == n_prompt - 1);
            const int rc = llama_process(e->ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get());
            if (rc == 2 || e->abort) return "{\"content\":\"\",\"reasoning\":\"\",\"tool_calls\":[],\"prompt_tokens\":" + std::to_string(n_prompt) + ",\"completion_tokens\":0,\"stop\":\"abort\"}";
            if (rc != 0) return error_json("The model could not read the conversation (code " + std::to_string(rc) + ").");
        }

        const auto t_prompt_done = clock::now();
        const std::vector<std::string> stops = session.additional_stops();
        std::string raw, sent, pending;
        std::string stop_reason = "length";
        int n_gen = 0;
        int pos = n_prompt;
        bool wanted = true;

        for (; n_gen < max_tokens; n_gen++) {
            if (e->abort) { stop_reason = "abort"; break; }
            llama_token tok = common_sampler_sample(smpl.get(), e->ctx, -1);
            common_sampler_accept(smpl.get(), tok, true);
            if (llama_vocab_is_eog(vocab, tok)) { stop_reason = "eos"; break; }

            const std::string piece = common_token_to_piece(vocab, tok, true);
            raw += piece;
            common_chat_input chunk;
            chunk.append(piece, tok);
            const common_chat_msg & msg = session.feed(chunk);

            // Stream only text that extends what was already sent (the parser may reinterpret earlier text,
            // for example when a tool call starts), and only whole UTF-8 characters.
            if (msg.content.size() > sent.size() + pending.size() && msg.content.compare(0, sent.size() + pending.size(), sent + pending) == 0) {
                pending += msg.content.substr(sent.size() + pending.size());
                const size_t ok = valid_utf8_prefix(pending);
                if (ok > 0) {
                    const std::string out = pending.substr(0, ok);
                    sent += out;
                    pending.erase(0, ok);
                    if (!on_piece(out)) { wanted = false; stop_reason = "abort"; break; }
                }
            }

            bool hit_stop = false;
            for (const auto & s : stops) if (ends_with(raw, s)) { hit_stop = true; break; }
            if (hit_stop) { stop_reason = "stop"; break; }

            batch.clear();
            batch.add(tok, pos++, 0, true);
            const int rc = llama_process(e->ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get());
            if (rc == 2 || e->abort) { stop_reason = "abort"; break; }
            if (rc != 0) return error_json(rc == 1 ? "The context window is full. Start a new thread or raise the context size in Settings."
                                                   : "The model failed while writing (code " + std::to_string(rc) + ").");
        }
        (void) wanted;

        const auto t_end = clock::now();
        auto ms = [](clock::time_point a, clock::time_point b) { return (long long) std::chrono::duration_cast<std::chrono::milliseconds>(b - a).count(); };
        const common_chat_msg & final_msg = session.finish();

        std::string out = "{\"content\":" + json_string(final_msg.content) +
                          ",\"reasoning\":" + json_string(final_msg.reasoning_content) + ",\"tool_calls\":[";
        for (size_t i = 0; i < final_msg.tool_calls.size(); i++) {
            const auto & c = final_msg.tool_calls[i];
            if (i) out += ",";
            out += "{\"id\":" + json_string(c.id) + ",\"name\":" + json_string(c.name) + ",\"arguments\":" + json_string(c.arguments) + "}";
        }
        out += "],\"prompt_tokens\":" + std::to_string(n_prompt) + ",\"completion_tokens\":" + std::to_string(n_gen) +
               ",\"prompt_ms\":" + std::to_string(ms(t_start, t_prompt_done)) + ",\"gen_ms\":" + std::to_string(ms(t_prompt_done, t_end)) +
               ",\"stop\":" + json_string(stop_reason) + "}";
        return out;
    } catch (const std::exception & ex) {
        return error_json(ex.what());
    } catch (...) {
        return error_json("The model engine failed in an unexpected way.");
    }
}
