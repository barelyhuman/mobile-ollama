#include "engine_core.h"

#include "chat.h"
#include "common.h"
#include "ggml-backend.h"
#include "ggml-cpu.h"
#include "json.h"
#include "llama.h"
#include "sampling.h"

#include <fcntl.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <fstream>
#include <mutex>
#include <thread>
#include <vector>

#ifdef __ANDROID__
#include <android/log.h>
#include <android/set_abort_message.h>
#endif

struct kamal_engine {
    llama_model *             model = nullptr;
    llama_context *           ctx   = nullptr;
    common_chat_templates_ptr tmpls;
    int                       n_ctx   = 0;
    int                       n_batch = 512;
    std::atomic<bool>         abort{false};

    // Tokens actually decoded into sequence 0 of the KV cache, in order: what the next call may reuse.
    std::vector<llama_token>  cached;
    bool                      reuse = true;

    ggml_threadpool_t         threadpool = nullptr;
    decltype(ggml_threadpool_free) * threadpool_free = nullptr;

    /** How many layers this load actually put on the GPU (0 when it ran on the CPU, whatever was asked for). */
    int                       gpu_layers = 0;

    /** True when the model has recurrent (Mamba/SSM) layers, which are kept on the CPU even with the GPU switched on. */
    bool                      recurrent = false;
};

// --- native log: ring buffer, optional file, logcat ---

static std::mutex             g_log_mutex;
static std::string            g_backend_log;
static std::deque<std::string> g_recent;
static int                    g_log_fd   = -1;
static size_t                 g_log_size = 0;
static const size_t           LOG_FILE_MAX = 256 * 1024;
static const size_t           LOG_RING_MAX = 200;

static bool is_backend_line(const char * text) {
    static const char * keywords[] = {"offload", "OpenCL", "Adreno", "ggml_opencl", "device", "backend", "GPU", "Vulkan", "CPU buffer", "model buffer"};
    for (const char * k : keywords) if (strstr(text, k)) return true;
    return false;
}

// The number in llama.cpp's "load_tensors: offloaded 41/41 layers to GPU" line, or 0 when there is no such line (the
// model stayed on the CPU). Read back from the backend log, so it says what happened, not what was asked for.
static int offloaded_layers(const std::string & log) {
    static const char * key = "offloaded ";
    const size_t pos = log.rfind(key);
    if (pos == std::string::npos) return 0;
    return atoi(log.c_str() + pos + strlen(key));
}

// --- what kind of model is this: reading general.architecture from the GGUF header ---

// GGUF value type ids (the ones a header can hold).
static size_t gguf_fixed_size(uint32_t type) {
    switch (type) {
        case 0: case 1: case 7: return 1;  // uint8, int8, bool
        case 2: case 3: return 2;          // uint16, int16
        case 4: case 5: case 6: return 4;  // uint32, int32, float32
        case 10: case 11: case 12: return 8; // uint64, int64, float64
        default: return 0;                 // 8 = string, 9 = array: variable
    }
}

static bool gguf_skip_value(FILE * f, uint32_t type, int depth);

static bool gguf_skip(FILE * f, uint64_t n) {
    return n == 0 || fseek(f, (long) n, SEEK_CUR) == 0;
}

static bool gguf_skip_value(FILE * f, uint32_t type, int depth) {
    if (depth > 4) return false;
    const size_t fixed = gguf_fixed_size(type);
    if (fixed > 0) return gguf_skip(f, fixed);
    if (type == 8) { // string: u64 length, then bytes
        uint64_t len = 0;
        if (fread(&len, sizeof(len), 1, f) != 1) return false;
        return gguf_skip(f, len);
    }
    if (type == 9) { // array: u32 element type, u64 count, then values
        uint32_t elem = 0;
        uint64_t n = 0;
        if (fread(&elem, sizeof(elem), 1, f) != 1) return false;
        if (fread(&n, sizeof(n), 1, f) != 1) return false;
        const size_t es = gguf_fixed_size(elem);
        if (es > 0) return gguf_skip(f, n * es);
        for (uint64_t i = 0; i < n; i++) if (!gguf_skip_value(f, elem, depth + 1)) return false;
        return true;
    }
    return false;
}

// The model's architecture (e.g. "qwen3", "granitehybrid"), read from the GGUF header alone: no model load, no backend,
// about a millisecond. Empty when the file cannot be read, which callers treat as "carry on as usual".
static std::string gguf_arch(const std::string & path) {
    FILE * f = fopen(path.c_str(), "rb");
    if (!f) return "";
    std::string arch;
    char magic[4];
    uint32_t version = 0;
    uint64_t n_tensors = 0, n_kv = 0;
    bool ok = fread(magic, 1, 4, f) == 4 && memcmp(magic, "GGUF", 4) == 0
        && fread(&version, sizeof(version), 1, f) == 1 && (version == 2 || version == 3)
        && fread(&n_tensors, sizeof(n_tensors), 1, f) == 1
        && fread(&n_kv, sizeof(n_kv), 1, f) == 1;
    // The architecture is normally the first key; the cap keeps a damaged file from costing more than a moment.
    for (uint64_t i = 0; ok && i < n_kv && i < 4096 && arch.empty(); i++) {
        uint64_t key_len = 0;
        if (fread(&key_len, sizeof(key_len), 1, f) != 1 || key_len == 0 || key_len > 65536) { ok = false; break; }
        std::string key(key_len, '\0');
        if (fread(key.data(), 1, key_len, f) != key_len) { ok = false; break; }
        uint32_t type = 0;
        if (fread(&type, sizeof(type), 1, f) != 1) { ok = false; break; }
        if (key == "general.architecture" && type == 8) {
            uint64_t len = 0;
            if (fread(&len, sizeof(len), 1, f) != 1 || len == 0 || len > 255) { ok = false; break; }
            std::string value(len, '\0');
            if (fread(value.data(), 1, len, f) == len) arch = value;
            break;
        }
        if (!gguf_skip_value(f, type, 0)) { ok = false; break; }
    }
    fclose(f);
    GGML_UNUSED(n_tensors);
    return arch;
}

// Architectures with layers that run a sequential scan: Mamba/Mamba2, RWKV, and the linear-attention models (Qwen3-Next,
// Kimi Linear, …), whether they are all-scan or mixed with attention layers.
//
// Offloading one of these to OpenCL costs more than it saves. A scan walks the tokens one at a time and carries a state
// between steps, so the GPU gets a stream of tiny dispatches with a barrier after each, where a transformer gets one big
// matrix multiply per layer. Granite 4.0 H (36 Mamba2 + 4 attention) measured 3.8 tok/s on an Adreno 810 against 5.7 on
// the CPU, and its prompt reading 22 tok/s against 34.
//
// Not in this list: LFM2/LFM3. They are hybrids too, but their recurrent part is a 3-tap convolution, which runs in
// parallel over the tokens, so those keep the GPU.
static bool is_scan_arch(const std::string & arch) {
    static const char * archs[] = {
        // all-scan
        "mamba", "mamba2", "rwkv6", "rwkv6qwen2", "rwkv7", "arwkv7",
        // scan layers mixed with attention
        "jamba", "falcon-h1", "plamo2", "granitehybrid", "nemotron_h", "nemotron_h_moe", "qwen3next", "qwen35",
        "qwen35moe", "clover_moe", "zonos3", "kimi-linear", "glm5-next", "minimax-01", "bailingmoe3", "metis16",
        "zaya1", "raon1", "inkling2", "inkling2_loop",
    };
    for (const char * a : archs) if (arch == a) return true;
    return false;
}

// Appends to the log file with plain write(); when it grows past the limit the oldest half is dropped. Caller holds g_log_mutex.
static void log_file_append(const char * data, size_t n) {
    if (g_log_fd < 0 || n == 0) return;
    if (g_log_size + n > LOG_FILE_MAX) {
        std::string all((size_t) g_log_size, '\0');
        const ssize_t got = pread(g_log_fd, all.data(), all.size(), 0);
        if (got > 0) {
            size_t cut = (size_t) got / 2;
            const size_t nl = all.find('\n', cut);
            cut = nl == std::string::npos ? cut : nl + 1;
            if (ftruncate(g_log_fd, 0) == 0) {
                g_log_size = 0;
                const size_t keep = (size_t) got - cut;
                if (keep > 0 && write(g_log_fd, all.data() + cut, keep) == (ssize_t) keep) g_log_size = keep;
            }
        } else {
            if (ftruncate(g_log_fd, 0) == 0) g_log_size = 0;
        }
    }
    const ssize_t w = write(g_log_fd, data, n);
    if (w > 0) g_log_size += (size_t) w;
}

static void log_callback(enum ggml_log_level level, const char * text, void *) {
    // Warnings and errors to stderr, logcat, the ring buffer and the log file: the default info output is very
    // chatty. The few info lines about which device the model went to are kept so the app can show them (bounded,
    // so a long session cannot grow it).
    //
    // GGML_LOG_LEVEL_CONT is the continuation level (5, above warnings): llama.cpp prints the model loading progress
    // one "." at a time through it. Dropped here, because a log filled with dots hides the lines that matter.
    if (level == GGML_LOG_LEVEL_CONT) return;
    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (level >= GGML_LOG_LEVEL_WARN) {
        fputs(text, stderr);
#ifdef __ANDROID__
        __android_log_print(level >= GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN, "kamal-engine", "%s", text);
#endif
        std::string line(text);
        while (!line.empty() && (line.back() == '\n' || line.back() == '\r')) line.pop_back();
        if (!line.empty()) {
            g_recent.push_back(line);
            while (g_recent.size() > LOG_RING_MAX) g_recent.pop_front();
        }
        log_file_append(text, strlen(text));
        if (!line.empty() && text[strlen(text) - 1] != '\n') log_file_append("\n", 1);
    }
    if (level >= GGML_LOG_LEVEL_INFO && is_backend_line(text)) {
        if (g_backend_log.size() < 6000) g_backend_log += text;
    }
}

std::string kamal_backend_log() {
    std::lock_guard<std::mutex> lock(g_log_mutex);
    return g_backend_log;
}std::string kamal_recent_log() {
    std::lock_guard<std::mutex> lock(g_log_mutex);
    std::string out;
    for (const auto & l : g_recent) { out += l; out += '\n'; }
    return out;
}

void kamal_set_log_file(const std::string & path) {
    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (g_log_fd >= 0) { close(g_log_fd); g_log_fd = -1; }
    if (path.empty()) return;
    g_log_fd = open(path.c_str(), O_RDWR | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
    if (g_log_fd < 0) return;
    const off_t end = lseek(g_log_fd, 0, SEEK_END);
    g_log_size = end > 0 ? (size_t) end : 0;
}

// ggml is about to abort(): leave the reason where a post-mortem can find it. Only async-signal-safe-ish calls, no locks.
static void on_ggml_abort(const char * message) {
    if (g_log_fd >= 0 && message) {
        const char head[] = "ggml abort: ";
        if (write(g_log_fd, head, sizeof head - 1) < 0) {}
        if (write(g_log_fd, message, strlen(message)) < 0) {}
        if (write(g_log_fd, "\n", 1) < 0) {}
    }
#ifdef __ANDROID__
    android_set_abort_message(message ? message : "ggml abort");
#endif
}

void kamal_backend_init(const std::string & backend_dir, const std::string & cache_dir) {
    static std::once_flag once;
    std::call_once(once, [&] {
        if (!cache_dir.empty()) {
            // Compiling the GPU kernels takes seconds; the driver backend keeps the result in this folder.
            setenv("GGML_OPENCL_KERNEL_CACHE_DIR", cache_dir.c_str(), 1);
        }
        llama_log_set(log_callback, nullptr);
        ggml_set_abort_callback(on_ggml_abort);
        if (backend_dir.empty()) {
            ggml_backend_load_all();
        } else {
            ggml_backend_load_all_from_path(backend_dir.c_str());
        }
        llama_backend_init();
    });
}

// --- CPU cores ---

static long read_long(const std::string & path) {
    std::ifstream f(path);
    long v = -1;
    if (!(f >> v)) return -1;
    return v;
}

// The CPUs that are "big": capacity (or, failing that, max frequency) at least 80% of the strongest core's.
// Empty when the system does not say, or when all cores are alike (nothing to choose between).
static std::vector<int> big_cores() {
    std::vector<long> cap;
    for (int i = 0; i < GGML_MAX_N_THREADS; i++) {
        const std::string base = "/sys/devices/system/cpu/cpu" + std::to_string(i);
        long v = read_long(base + "/cpu_capacity");
        if (v <= 0) v = read_long(base + "/cpufreq/cpuinfo_max_freq");
        if (v <= 0) {
            // cpuN may be missing only past the last core; offline cores still have the directory.
            if (access(base.c_str(), F_OK) != 0) break;
        }
        cap.push_back(v);
    }
    long mx = 0, mn = -1;
    for (long v : cap) { mx = std::max(mx, v); if (v > 0 && (mn < 0 || v < mn)) mn = v; }
    std::vector<int> big;
    if (mx <= 0 || mn == mx) return big;
    for (size_t i = 0; i < cap.size(); i++) if (cap[i] * 10 >= mx * 8) big.push_back((int) i);
    return big;
}

kamal_engine * kamal_load(const std::string & path, int n_ctx, int n_threads, bool use_gpu, std::string & error) {
    auto * e = new kamal_engine();
    e->reuse = !getenv("KAMAL_NO_KV_REUSE") || !strcmp(getenv("KAMAL_NO_KV_REUSE"), "0");

    const std::vector<int> big = big_cores();
    bool pin = false;
    if (n_threads <= 0) {
        // One core fewer than the fast cores: generation keeps every thread it is given busy, and leaving one free
        // keeps the screen scrolling and typing responsive while the model writes.
        n_threads = big.empty() ? std::max(2, std::min(3, (int) std::thread::hardware_concurrency() - 1))
                                : std::max(2, std::min(3, (int) big.size() - 1));
    }
    pin = (int) big.size() >= n_threads;

    llama_model_params mp = llama_model_default_params();
    // The default is "all layers on any GPU there is"; say 0 explicitly when the GPU is switched off.
    //
    // Hybrid models (Mamba/SSM layers next to attention) are kept on the CPU even when the GPU is on: llama.cpp's scan
    // is sequential, so OpenCL ends up with many small dispatches and measures slower than the CPU (Granite 4.0 H on an
    // Adreno 810: 3.8 tok/s on the GPU against 5.7 on the CPU). Read from the GGUF header, before anything is loaded.
    e->recurrent = kamal_model_is_recurrent(path);
    mp.n_gpu_layers = use_gpu && !e->recurrent ? -1 : 0;
    // What the backends say is kept for the app to show, and it is read back from here: start it empty so it describes
    // this load and not the one before it.
    {
        std::lock_guard<std::mutex> lock(g_log_mutex);
        g_backend_log.clear();
    }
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
    e->gpu_layers = use_gpu ? offloaded_layers(kamal_backend_log()) : 0;

    // Our own thread pool, so the threads are created once and (on phones with mixed cores) stay on the big cores.
    // With dynamically loaded backends the functions come from the CPU backend's registry.
    if (auto * cpu_dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU)) {
        auto * reg = ggml_backend_dev_backend_reg(cpu_dev);
        auto * new_fn = (decltype(ggml_threadpool_new) *) ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_new");
        e->threadpool_free = (decltype(ggml_threadpool_free) *) ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_free");
        if (new_fn && e->threadpool_free) {
            ggml_threadpool_params tpp = ggml_threadpool_params_default(n_threads);
            if (pin) {
                for (int i = 0; i < (int) big.size() && big[i] < GGML_MAX_N_THREADS; i++) tpp.cpumask[big[i]] = true;
                tpp.strict_cpu = true;
            }
            e->threadpool = new_fn(&tpp);
            if (e->threadpool) llama_attach_threadpool(e->ctx, e->threadpool, nullptr);
            else fprintf(stderr, "kamal: could not create a thread pool; using ggml's default threads\n");
        }
    }
    fprintf(stderr, "kamal: %d threads%s (%d big cores found)\n", n_threads, pin && e->threadpool ? ", pinned to the big cores" : "", (int) big.size());

    e->tmpls = common_chat_templates_init(e->model, "");
    if (!e->tmpls) {
        error = "This model has no usable chat template.";
        llama_free(e->ctx);
        if (e->threadpool) e->threadpool_free(e->threadpool);
        llama_model_free(e->model);
        delete e;
        return nullptr;
    }
    return e;
}

void kamal_interrupt(kamal_engine * e) {
    if (e) e->abort = true;
}

void kamal_clear_interrupt(kamal_engine * e) {
    if (e) e->abort = false;
}

int kamal_gpu_layers(kamal_engine * e) {
    return e ? e->gpu_layers : 0;
}

int kamal_recurrent(kamal_engine * e) {
    return e && e->recurrent ? 1 : 0;
}

bool kamal_model_is_recurrent(const std::string & path) {
    return is_scan_arch(gguf_arch(path));
}

void kamal_free(kamal_engine * e) {
    if (!e) return;
    e->tmpls.reset();
    llama_free(e->ctx);
    if (e->threadpool) e->threadpool_free(e->threadpool);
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

namespace {

// Whole-UTF-8 streaming of one text channel: only text that extends what was already sent goes out (the parser may
// reinterpret earlier text, for example when a tool call starts).
struct stream_channel {
    std::string sent, pending;
    // Returns the new text that can be sent now (possibly empty).
    std::string advance(const std::string & full) {
        std::string out;
        if (full.size() > sent.size() + pending.size() && full.compare(0, sent.size() + pending.size(), sent + pending) == 0) {
            pending += full.substr(sent.size() + pending.size());
            const size_t ok = valid_utf8_prefix(pending);
            if (ok > 0) {
                out = pending.substr(0, ok);
                sent += out;
                pending.erase(0, ok);
            }
        }
        return out;
    }
};

} // namespace

static common_chat_templates_inputs make_inputs(const std::string & messages_json, const std::string & tools_json, bool think) {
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
    return in;
}

// Text the app sent (parts marked as input) is tokenized without special tokens, so a message that
// contains "<|im_start|>" cannot forge a turn. Template text keeps its special tokens.
static std::vector<llama_token> tokenize_session(const common_chat_session & session, const llama_vocab * vocab) {
    std::vector<llama_token> prompt;
    bool first = true;
    for (const auto & part : session.prompt().parts) {
        auto t = common_tokenize(vocab, part.text, /*add_special*/ first, /*parse_special*/ !part.is_input);
        prompt.insert(prompt.end(), t.begin(), t.end());
        first = false;
    }
    return prompt;
}

int kamal_count_tokens(kamal_engine * e, const std::string & messages_json, const std::string & tools_json, bool think) {
    try {
        const llama_vocab * vocab = llama_model_get_vocab(e->model);
        common_chat_templates_inputs in = make_inputs(messages_json, tools_json, think);
        common_chat_session session(e->tmpls.get(), vocab, in);
        return (int) tokenize_session(session, vocab).size();
    } catch (...) {
        return -1;
    }
}

// After a failed or interrupted decode: make `cached` describe what is really in the KV cache.
static void resync_cache(kamal_engine * e) {
    llama_memory_t mem = llama_get_memory(e->ctx);
    const llama_pos top = llama_memory_seq_pos_max(mem, 0);
    if (top < 0 || (size_t) top + 1 > e->cached.size()) {
        // Empty, or holds something we did not record: unsure, so start over.
        llama_memory_clear(mem, true);
        e->cached.clear();
    } else {
        e->cached.resize((size_t) top + 1);
    }
}

static void reset_cache(kamal_engine * e) {
    llama_memory_clear(llama_get_memory(e->ctx), true);
    e->cached.clear();
}

std::string kamal_chat(kamal_engine * e, const std::string & messages_json, const std::string & tools_json,
                       float temperature, int max_tokens, bool think,
                       const std::function<bool(int, const std::string &)> & on_piece) {
    try {
        const llama_vocab * vocab = llama_model_get_vocab(e->model);

        common_chat_templates_inputs in = make_inputs(messages_json, tools_json, think);
        common_chat_session session(e->tmpls.get(), vocab, in);
        const std::vector<llama_token> prompt = tokenize_session(session, vocab);
        const int n_prompt = (int) prompt.size();
        if (n_prompt == 0) return error_json("The prompt came out empty.");
        if (n_prompt + 16 > e->n_ctx) {
            return error_json("This conversation is too long for the context window (" + std::to_string(n_prompt) +
                              " tokens of " + std::to_string(e->n_ctx) + "). Start a new thread or raise the context size in Settings.");
        }
        max_tokens = std::min(max_tokens, e->n_ctx - n_prompt - 1);

        // Reuse what the cache already holds: the longest common prefix of the previous sequence and this prompt.
        // At least one prompt token is always decoded, because the logits for the first new token come from it.
        llama_memory_t mem = llama_get_memory(e->ctx);
        int n_past = 0;
        if (!e->reuse) {
            reset_cache(e);
        } else {
            const size_t lim = std::min(e->cached.size(), prompt.size());
            while ((size_t) n_past < lim && e->cached[n_past] == prompt[n_past]) n_past++;
            if (n_past == n_prompt) n_past--;
            if ((size_t) n_past < e->cached.size()) {
                // Models with recurrent state (Granite 4.0 H, LFM2, Qwen3.5, ...) cannot drop just a tail: then everything is read again.
                // TODO: state checkpoints would let those models reuse a prefix too.
                if (!llama_memory_seq_rm(mem, 0, n_past, -1)) {
                    llama_memory_clear(mem, true);
                    e->cached.clear();
                    n_past = 0;
                }
            }
            e->cached.resize((size_t) n_past);
        }

        common_params_sampling sp;
        sp.temp = temperature;
        session.apply_sampling(sp);
        common_sampler_ptr smpl(common_sampler_init(e->model, sp));
        if (!smpl) return error_json("Could not set up sampling for this model.");

        using clock = std::chrono::steady_clock;
        const auto t_start = clock::now();
        auto ms = [](clock::time_point a, clock::time_point b) { return (long long) std::chrono::duration_cast<std::chrono::milliseconds>(b - a).count(); };

        // The part of the prompt not cached yet, in chunks the context accepts.
        common_batch batch(e->ctx);
        for (int i = n_past; i < n_prompt; i += e->n_batch) {
            const int n = std::min(e->n_batch, n_prompt - i);
            batch.clear();
            for (int j = 0; j < n; j++) batch.add(prompt[i + j], i + j, 0, i + j == n_prompt - 1);
            const int rc = llama_process(e->ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get());
            if (rc == 2 || e->abort) {
                resync_cache(e);
                return "{\"content\":\"\",\"reasoning\":\"\",\"tool_calls\":[],\"prompt_tokens\":" + std::to_string(n_prompt) + ",\"cached_tokens\":" + std::to_string(n_past) +
                       ",\"completion_tokens\":0,\"prompt_ms\":" + std::to_string(ms(t_start, clock::now())) + ",\"gen_ms\":0,\"stop\":\"abort\"}";
            }
            if (rc != 0) { resync_cache(e); return error_json("The model could not read the conversation (code " + std::to_string(rc) + ")."); }
            e->cached.insert(e->cached.end(), prompt.begin() + i, prompt.begin() + i + n);
        }

        const auto t_prompt_done = clock::now();
        const std::vector<std::string> stops = session.additional_stops();
        std::string raw;
        stream_channel content_ch, reasoning_ch;
        std::string stop_reason = "length";
        int n_gen = 0;
        int pos = n_prompt;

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

            const std::string r = reasoning_ch.advance(msg.reasoning_content);
            if (!r.empty() && !on_piece(KAMAL_CHANNEL_REASONING, r)) { stop_reason = "abort"; break; }
            const std::string c = content_ch.advance(msg.content);
            if (!c.empty() && !on_piece(KAMAL_CHANNEL_CONTENT, c)) { stop_reason = "abort"; break; }

            bool hit_stop = false;
            for (const auto & s : stops) if (ends_with(raw, s)) { hit_stop = true; break; }
            if (hit_stop) { stop_reason = "stop"; break; }

            batch.clear();
            batch.add(tok, pos++, 0, true);
            const int rc = llama_process(e->ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get());
            if (rc == 2 || e->abort) { resync_cache(e); stop_reason = "abort"; break; }
            if (rc != 0) {
                resync_cache(e);
                return error_json(rc == 1 ? "The context window is full. Start a new thread or raise the context size in Settings."
                                          : "The model failed while writing (code " + std::to_string(rc) + ").");
            }
            e->cached.push_back(tok);
        }

        const auto t_end = clock::now();
        const common_chat_msg & final_msg = session.finish();

        std::string out = "{\"content\":" + json_string(final_msg.content) +
                          ",\"reasoning\":" + json_string(final_msg.reasoning_content) + ",\"tool_calls\":[";
        for (size_t i = 0; i < final_msg.tool_calls.size(); i++) {
            const auto & c = final_msg.tool_calls[i];
            if (i) out += ",";
            out += "{\"id\":" + json_string(c.id) + ",\"name\":" + json_string(c.name) + ",\"arguments\":" + json_string(c.arguments) + "}";
        }
        out += "],\"prompt_tokens\":" + std::to_string(n_prompt) + ",\"cached_tokens\":" + std::to_string(n_past) + ",\"completion_tokens\":" + std::to_string(n_gen) +
               ",\"prompt_ms\":" + std::to_string(ms(t_start, t_prompt_done)) + ",\"gen_ms\":" + std::to_string(ms(t_prompt_done, t_end)) +
               ",\"stop\":" + json_string(stop_reason) + "}";
        return out;
    } catch (const std::exception & ex) {
        reset_cache(e);
        return error_json(ex.what());
    } catch (...) {
        reset_cache(e);
        return error_json("The model engine failed in an unexpected way.");
    }
}
