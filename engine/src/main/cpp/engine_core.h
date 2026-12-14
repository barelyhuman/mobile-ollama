// The whole native engine, without JNI: load a GGUF, run one chat turn, stop it, free it.
// Everything crossing this boundary is UTF-8 text; messages and tools go in as OpenAI-style JSON
// and the reply comes back as one JSON object. The Android glue (jni.cpp) and a command-line test
// program (cli.cpp) are thin wrappers over this.
#pragma once

#include <functional>
#include <string>

struct kamal_engine;

// Call once before loading. backend_dir: where the ggml backend libraries live (the app's native
// library folder on Android); empty to use the default search path. cache_dir: a folder the process
// may write, where the GPU driver's compiled kernels are kept (empty: none).
void kamal_backend_init(const std::string & backend_dir, const std::string & cache_dir = "");

// What the backends reported while loading (which devices were found, how many layers went to the
// GPU). For the app's log: it is the only way to see from a phone whether the GPU was used.
std::string kamal_backend_log();

// use_gpu: put all layers on the GPU when a GPU backend is available; false keeps everything on the CPU.
// Returns nullptr and sets error if the model cannot be loaded.
// n_threads <= 0 means auto: the number of big CPU cores (2..4) on phones with mixed cores. The compute threads are
// pinned to the big cores whenever that many exist; elsewhere (x86, uniform CPUs) nothing is pinned.
kamal_engine * kamal_load(const std::string & path, int n_ctx, int n_threads, bool use_gpu, std::string & error);

// How many of the model's layers the load actually put on the GPU (0 when it ran on the CPU). Read from the backend
// log rather than assumed, so "the GPU is on" and "the GPU is doing the work" are not confused.
int kamal_gpu_layers(kamal_engine * e);

// 1 when the model has recurrent (Mamba/SSM) layers. Those are kept on the CPU even with use_gpu set: the scan is
// sequential, so the GPU is slower for them.
int kamal_recurrent(kamal_engine * e);

// True when the model file's architecture is one with Mamba/SSM layers, read from the GGUF header alone (no load).
// The engine keeps such models on the CPU even when the GPU is asked for; this is exposed for diagnostics.
bool kamal_model_is_recurrent(const std::string & path);

// Text channels of the stream callback.
enum { KAMAL_CHANNEL_CONTENT = 0, KAMAL_CHANNEL_REASONING = 1 };

// Runs one chat turn. on_piece gets text as it is produced (channel: content or reasoning; always whole UTF-8
// characters); returning false stops generation. The KV cache is kept between calls, so only the part of the prompt
// that differs from the previous call is read again (set KAMAL_NO_KV_REUSE=1 to turn that off). The return value is JSON:
//   {"content","reasoning","tool_calls":[{"id","name","arguments"}],"prompt_tokens","cached_tokens","completion_tokens","prompt_ms","gen_ms","stop"}
// or {"error": "..."}. stop is one of eos, stop, length, abort.
std::string kamal_chat(kamal_engine * e, const std::string & messages_json, const std::string & tools_json,
                       float temperature, int max_tokens, bool think,
                       const std::function<bool(int channel, const std::string &)> & on_piece);

// Size of the prompt kamal_chat would build for these messages and tools, in tokens; -1 if it cannot be built.
int kamal_count_tokens(kamal_engine * e, const std::string & messages_json, const std::string & tools_json, bool think);

// WARN/ERROR lines from the native libraries: the last ~200 are kept in memory, and once a file is set they are
// also appended to it (bounded to ~256 KB) with plain write(), so they survive a native crash. A ggml abort
// writes its message there too.
void kamal_set_log_file(const std::string & path);
std::string kamal_recent_log();

// Asks a kamal_chat running on another thread to stop as soon as it can. Safe to call from any thread.
void kamal_interrupt(kamal_engine * e);

// Forgets an interrupt nobody consumed. kamal_chat does not reset the flag itself (a reset at its start could swallow an
// interrupt that arrived just before it), so the caller clears it between calls, when no interrupt can be in flight.
void kamal_clear_interrupt(kamal_engine * e);

void kamal_free(kamal_engine * e);
