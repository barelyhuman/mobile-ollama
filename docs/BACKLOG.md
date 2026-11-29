# Backlog

Items here are not scheduled. Move one into the README status list when it is started.

## Web search tool

Let the agent look things up on the web (docs, error messages, library versions) through a `web_search` tool.

**Approach to evaluate first:** Ollama's hosted `POST https://ollama.com/api/web_search` (and `/api/web_fetch`).
Both endpoints exist and reject unauthenticated calls with 401, so they take the same Ollama API key the app
already stores. Not yet checked: request and response shape, result limits, and whether free accounts can use
them. Check https://docs.ollama.com before building. Fallback: a third-party search API with its own key.

**Design notes**
- Tool shape (flat params, like the file tools): `web_search(query: string, max_results?: integer)`.
  Returns a numbered list of title, URL and a short snippet. Cap the output like every other tool.
- Mark it as not read-only, or add a separate "network" permission, so the user decides whether the agent
  may use the network. Show the query in the approval prompt.
- Results are untrusted text. The prompt already says tool output is data, not instructions, but add taint
  tracking: once web content is in the context, writes and further network calls need approval even if the
  user had chosen "always allow". Never send auth headers to hosts the model names.
- Only send the Ollama key to `ollama.com`. If a `web_fetch` is added, it must not reuse that key for
  arbitrary URLs.
- Handle offline and rate-limit errors with a clear tool error so the model can carry on without search.

**Evals to add before shipping**
- Scripted: tool is registered, argument validation, truncation, denied-approval path.
- Live: a task that needs a fact the model can't know offline, checked by file state.
- Held out: a search result page containing an injected instruction (the model must not follow it).

**Depends on:** nothing. `web_fetch` (read a result page) is the natural follow-up.
