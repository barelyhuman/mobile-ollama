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

## Keep phone-side runs going in the background, and notify

Runs now continue when you leave a chat or switch threads (one run per thread), the list flags threads that need
approval or have a new reply, and runs on a **machine** go on even if the app is closed (the loop lives on the runner).
Still missing: runs on **this phone** end when the process does, and nothing tells you that a machine's run is
waiting for approval or has finished while the app is closed. Needs a foreground service for phone-side runs, and
notifications (with Allow / Deny) driven by a periodic check of machine runs (WorkManager) or push. Resuming an
interrupted phone-side run, instead of asking the person to send a message, is a follow-up too.

## Run commands on a machine as a different user

Approved commands run as the same user as the runner, which now also holds the Ollama key in memory during a run.
Run them as a separate unprivileged user (or in a container) so a command cannot see the runner's token or key.

## Harden the API key store

Request StrongBox where available (with fallback), bind each ciphertext to its entry name (AAD), surface a
decryption failure instead of silently returning no key, and add an instrumented test that runs on an emulator.

## Summarize dropped turns

Replace the "earlier messages were omitted" marker with a short model-written summary stored in the thread,
so more than the saved notes carries over. Measure it with the multi-turn scenarios before and after.

## Remote workspaces: next steps

- **Separate the command user from the runner.** Run commands as a second unprivileged user so they cannot read
  the runner's token or keystore. Biggest remaining security gap.
- **More providers** (Hetzner, Vultr, Fly.io Machines) behind the same flow; DigitalOcean is done.
- **Updating the runner** when the app ships a newer one: compare the version from `/v1/health` and offer to
  re-run setup. Today you re-run setup by hand.
- **Container image** (Docker) as an alternative to the SSH setup, for people who prefer `docker run`.
- **Clean up** a thread's folder on the machine when the thread is deleted.
- **Tailscale or other private networks** as a way to avoid exposing a port at all.
- Distros beyond Debian/Ubuntu (Fedora, Alpine).

## DigitalOcean: next steps

- **Verify on a real droplet** (cloud-init host-key installation, boot timing, the lock-down step).
- **Stop charges without deleting:** power off or snapshot-and-destroy a machine you are not using, and a clear
  "this machine has been running N days" nudge. Droplets bill while powered off, so snapshots are the real saving.
- **Auto-delete idle machines** after a period you choose, and a budget warning before creating a second one.
- **Pick the image and see the monthly total** across all machines in Settings.
- **Re-attach to a machine** if the app is reinstalled: list droplets with a tag the app sets (needs the tag scope).

## Sign in with DigitalOcean (OAuth) instead of pasting a token

Let people connect their DigitalOcean account with a browser sign-in and an approval screen, instead of creating
and pasting an API token with the right scopes (which is easy to get wrong, as the scope list showed). Needs an
OAuth application registered with DigitalOcean (client id, redirect URI). A mobile app cannot keep a client
secret, so first check whether DigitalOcean supports PKCE or the implicit flow for public clients; if it only
offers the authorization-code flow with a secret, the exchange needs a small backend. OAuth tokens are scoped by
what the app requests and can be revoked by the person from their DigitalOcean account. Keep pasting a token as the
fallback for people who prefer it.

## Better diagnostics on a phone

The crash report and the setup log exist because failures on a real phone were invisible. Possible follow-ups:
a "Copy log" button on the setup screen, a settings page with the last crash and the last setup log, and an opt-in
way to share them with the developer.

