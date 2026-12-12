// Host test program: kamal_cli MODEL.gguf [--tools TOOLS.json] [--think] "user message"
// Streams the reply to stdout and prints the result JSON to stderr.
#include "engine_core.h"

#include <cstdio>
#include <cstring>
#include <fstream>
#include <iostream>
#include <sstream>

static std::string esc(const std::string & s) {
    std::string o;
    for (char c : s) { if (c == '"' || c == '\\') o += '\\'; if (c == '\n') { o += "\\n"; continue; } o += c; }
    return o;
}

int main(int argc, char ** argv) {
    if (argc < 3) { fprintf(stderr, "usage: %s MODEL.gguf [--tools FILE] [--think] [--ctx N] \"message\"\n", argv[0]); return 2; }
    std::string model = argv[1], tools = "[]", user;
    bool think = false;
    int ctx = 2048;
    for (int i = 2; i < argc; i++) {
        if (!strcmp(argv[i], "--tools") && i + 1 < argc) { std::ifstream f(argv[++i]); std::stringstream ss; ss << f.rdbuf(); tools = ss.str(); }
        else if (!strcmp(argv[i], "--think")) think = true;
        else if (!strcmp(argv[i], "--ctx") && i + 1 < argc) ctx = atoi(argv[++i]);
        else user = argv[i];
    }
    kamal_backend_init("");
    std::string err;
    kamal_engine * e = kamal_load(model, ctx, 4, false, err);
    if (!e) { fprintf(stderr, "load failed: %s\n", err.c_str()); return 1; }
    const std::string messages = "[{\"role\":\"system\",\"content\":\"You are a helpful assistant.\"},{\"role\":\"user\",\"content\":\"" + esc(user) + "\"}]";
    const std::string result = kamal_chat(e, messages, tools, 0.0f, 200, think, [](const std::string & p) { fputs(p.c_str(), stdout); fflush(stdout); return true; });
    fprintf(stderr, "\n--- result ---\n%s\n", result.c_str());
    kamal_free(e);
    return 0;
}
