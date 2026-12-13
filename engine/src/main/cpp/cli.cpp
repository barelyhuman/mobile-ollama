// Host test program for the native engine.
//
//   kamal_cli MODEL.gguf [options] "user message"     one turn; streams the reply to stdout, result JSON to stderr
//   kamal_cli MODEL.gguf [options] --turns [FILE]     a conversation on ONE engine: FILE is a JSON array of user
//                                                     messages (default: a scripted 3-turn conversation). A tool call
//                                                     in a reply is answered with a canned tool result and the model
//                                                     is called again. Prints, per model call:
//                                                       OUT  n {content, reasoning, tool_calls, stop, completion_tokens}
//                                                       STAT n prompt_tokens cached_tokens prompt_ms gen_ms
//
// Options: --tools FILE  --think  --ctx N  --max N (max new tokens)  --threads N (0 = auto)  --temp X
// Environment: KAMAL_NO_KV_REUSE=1 re-reads the whole prompt on every call (the old behaviour).
#include "engine_core.h"

#include "json.h"

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iostream>
#include <sstream>

static std::string esc(const std::string & s) {
    std::string o;
    for (char c : s) { if (c == '"' || c == '\\') o += '\\'; if (c == '\n') { o += "\\n"; continue; } o += c; }
    return o;
}

static std::string slurp(const char * path) {
    std::ifstream f(path);
    std::stringstream ss;
    ss << f.rdbuf();
    return ss.str();
}

int main(int argc, char ** argv) {
    if (argc < 3) {
        fprintf(stderr, "usage: %s MODEL.gguf [--tools FILE] [--think] [--ctx N] [--max N] [--threads N] [--temp X] [--turns [FILE]] \"message\"\n", argv[0]);
        return 2;
    }
    std::string model = argv[1], tools = "[]", user;
    bool think = false, turns = false;
    std::string turns_json;
    int ctx = 2048, max_tokens = 200, threads = 4;
    float temp = 0.0f;
    for (int i = 2; i < argc; i++) {
        if (!strcmp(argv[i], "--tools") && i + 1 < argc) tools = slurp(argv[++i]);
        else if (!strcmp(argv[i], "--think")) think = true;
        else if (!strcmp(argv[i], "--ctx") && i + 1 < argc) ctx = atoi(argv[++i]);
        else if (!strcmp(argv[i], "--max") && i + 1 < argc) max_tokens = atoi(argv[++i]);
        else if (!strcmp(argv[i], "--threads") && i + 1 < argc) threads = atoi(argv[++i]);
        else if (!strcmp(argv[i], "--temp") && i + 1 < argc) temp = (float) atof(argv[++i]);
        else if (!strcmp(argv[i], "--turns")) {
            turns = true;
            if (i + 1 < argc && argv[i + 1][0] != '-') turns_json = slurp(argv[++i]);
        }
        else user = argv[i];
    }
    kamal_backend_init("");
    // Which loader path this model needs, from its header alone: useful when a model behaves unlike its name suggests.
    fprintf(stderr, "model: recurrent (Mamba/SSM) layers: %s\n", kamal_model_is_recurrent(model) ? "yes" : "no");
    std::string err;
    kamal_engine * e = kamal_load(model, ctx, threads, false, err);
    if (!e) { fprintf(stderr, "load failed: %s\n", err.c_str()); return 1; }

    if (!turns) {
        const std::string messages = "[{\"role\":\"system\",\"content\":\"You are a helpful assistant.\"},{\"role\":\"user\",\"content\":\"" + esc(user) + "\"}]";
        const std::string result = kamal_chat(e, messages, tools, temp, max_tokens, think,
                                              [](int channel, const std::string & p) { fputs(p.c_str(), channel == KAMAL_CHANNEL_REASONING ? stderr : stdout); fflush(stdout); return true; });
        fprintf(stderr, "\n--- result ---\n%s\ntokens in prompt (count): %d\n", result.c_str(), kamal_count_tokens(e, messages, tools, think));
        kamal_free(e);
        return 0;
    }

    using json = common_json;
    json users = json::array({
        "Hi! My name is Sam and I like green tea. Answer in one short sentence.",
        "What is the weather in Paris right now? Use the tool if you have one.",
        "What is my name, and what do I like to drink? One sentence.",
    });
    if (!turns_json.empty()) users = json::parse(turns_json);

    json messages = json::array({ {{"role", "system"}, {"content", "You are a helpful assistant. Be brief."}} });
    int call_no = 0;
    for (const auto & u : users) {
        messages.push_back({{"role", "user"}, {"content", u.get<std::string>()}});
        for (int round = 0; round < 3; round++) {
            const std::string result = kamal_chat(e, messages.dump(), tools, temp, max_tokens, think,
                                                  [](int, const std::string &) { return true; });
            call_no++;
            json r;
            try { r = json::parse(result); } catch (...) { r = json::object({{"error", "unparseable"}}); }
            if (r.contains("error")) { printf("ERROR %d %s\n", call_no, result.c_str()); kamal_free(e); return 1; }
            json out = {{"content", r["content"]}, {"reasoning", r["reasoning"]}, {"tool_calls", r["tool_calls"]}, {"stop", r["stop"]}, {"completion_tokens", r["completion_tokens"]}};
            printf("OUT %d %s\n", call_no, out.dump().c_str());
            printf("STAT %d prompt_tokens=%d cached_tokens=%d prompt_ms=%lld gen_ms=%lld\n", call_no, r["prompt_tokens"].get<int>(), r["cached_tokens"].get<int>(),
                   r["prompt_ms"].get<long long>(), r["gen_ms"].get<long long>());
            fflush(stdout);
            if (r["tool_calls"].empty()) {
                messages.push_back({{"role", "assistant"}, {"content", r["content"]}});
                break;
            }
            json calls = json::array();
            for (const auto & c : r["tool_calls"]) {
                calls.push_back({{"type", "function"}, {"function", {{"name", c["name"]}, {"arguments", c["arguments"]}}}});
            }
            messages.push_back({{"role", "assistant"}, {"content", r["content"]}, {"tool_calls", calls}});
            for (const auto & c : r["tool_calls"]) {
                messages.push_back({{"role", "tool"}, {"name", c["name"]}, {"content", "{\"temp_c\":14,\"sky\":\"cloudy\",\"wind_kmh\":9}"}});
            }
        }
    }
    kamal_free(e);
    return 0;
}
