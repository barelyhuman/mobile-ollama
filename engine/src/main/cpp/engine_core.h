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
kamal_engine * kamal_load(const std::string & path, int n_ctx, int n_threads, bool use_gpu, std::string & error);

// Runs one chat turn. on_piece gets visible text as it is produced (always whole UTF-8 characters);
// returning false stops generation. The return value is JSON:
//   {"content","reasoning","tool_calls":[{"id","name","arguments"}],"prompt_tokens","completion_tokens","prompt_ms","gen_ms","stop"}
// or {"error": "..."}.
std::string kamal_chat(kamal_engine * e, const std::string & messages_json, const std::string & tools_json,
                       float temperature, int max_tokens, bool think,
                       const std::function<bool(const std::string &)> & on_piece);

// Asks a kamal_chat running on another thread to stop as soon as it can. Safe to call from any thread.
void kamal_interrupt(kamal_engine * e);

void kamal_free(kamal_engine * e);
