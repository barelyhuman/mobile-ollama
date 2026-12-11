# Remote workspaces

On the phone the agent can only read and write files in its sandbox. A **remote workspace** is a machine you
own (a VPS, a cloud VM, a box at home) where it can also run commands: tests, builds, git, scripts.

## Two ways to get a machine

- **DigitalOcean (no SSH details needed).** Settings → "Create a DigitalOcean machine". You paste an API token and
  choose a region and size; the app shows the price and asks you to confirm before it creates anything. The
  token needs only these scopes: **droplet create, read and delete, regions read, sizes read**. Use a custom-scope
  token, not a full-access one. The app keeps the token (encrypted) so it can delete the machine later.
- **Your own server.** Settings → "Use my own server (SSH)", described below.

### How the DigitalOcean path works

1. The app generates a one-time login key and an SSH **host key**, and creates an Ubuntu droplet whose first-boot
   config (cloud-init) installs both. Because the app chose the host key, it knows exactly which key the server
   must present: there is no fingerprint to compare by eye and no trust-on-first-use.
2. It connects over SSH once as a throwaway `setup` user, verifying that exact host key, and runs the same setup
   as for your own server.
3. It then removes the one-time login and stops sshd. The droplet has no SSH access afterwards (the DigitalOcean
   console is still there if you need to get in). From here on it is HTTPS only.
4. **Money safety:** if anything fails after the droplet exists, or you cancel, the app deletes the droplet again.
   If even that fails, the message names the droplet to delete in the dashboard. A machine is only kept once it
   works.
5. **Deleting:** Settings → Delete on a DigitalOcean machine destroys the droplet and stops the charges. "Only
   remove from this app" leaves the droplet running (and billed) and says so.

The default is Ubuntu 24.04 with at least 2 GB of memory (builds and tests need it); the smallest suitable size
is about $12/month, billed by DigitalOcean hourly.

## boxd machines (in progress)

A [boxd](https://boxd.sh) machine needs no runner, SSH or certificate: it is a workspace with a folder
(`/home/boxd/kamal` by default) where agents run. The `bootstrap/.../boxd` package provides the building blocks:

- `BoxdApi`: the narrow interface (whoami, create, get, exec, clear lease, destroy).
- `BoxdGrpcWebClient`: boxd's API is gRPC, also served as grpc-web on `boxd.sh:9443`. An API key is exchanged at
  `app.boxd.sh/api/v1/auth/token` for a one-hour JWT, refreshed before it expires. The few messages used are encoded by
  hand, so there is no protobuf code generation.
- `BoxdMachineSetup`: creates the machine **with a 30-minute delete-after lease that boxd enforces**, waits for
  `running`, creates the folder, then clears the lease. Any failure or cancel destroys the machine; if that fails the
  message names it and `onUndeleted` fires. Even a killed app cannot leave it billing past the lease.

**Regions.** A boxd machine lives in one region for life (Frankfurt `fra`, New York `nyc`), and every call about it goes
to that region's endpoint (`boxd.sh:9443`, `nyc.boxd.sh:9443`); account calls (`whoami`, `ListRegions`) always go to the
home region. `BoxdApi.regions()` lists them with the org's state; `chooseRegion` picks one (the home region by default)
and refuses one the org has not enabled, with a message saying to ask an org admin. `BoxdResult.region` must be stored
with the machine, since deleting it later needs the same endpoint.

**Not done yet:** the Settings screen, storing the machine in `RemoteEnvironmentStore`, and the agent tools that run
commands through `exec` / `boxd agent`. boxd has no size or price catalog call, so the confirmation can only say it is
billed while the machine exists. **Not tested against real boxd:** the framing and message layout follow the published
proto and are tested against a fake server; the `Exec` stream (bidirectional in the proto, sent here as one request
frame) and clearing the lease with an empty `SetDeleteAfter` need a first real run.

## Runs that go on without the app

For a thread on a machine, the agent's loop runs **on the machine**. The app starts a run, then only follows it
(about once a second while the thread is open, every few seconds from the list) and answers approvals. So closing or
killing the app does not end the run, and the next time you open it the app catches up: the thread list shows *New
reply* or *Needs your approval*, and the transcript is saved once, however many times it asks.

- **Stop ends it; closing the app does not.** Stop, and deleting the thread, tell the machine to end the run and kill
  its running command. If the machine cannot be reached for Stop, the app says so and keeps following: the run is
  still going.
- **Approvals wait.** Without "Always allow", a run stops at its first write or command and waits, as long as it takes,
  until you open the app and answer. There are no notifications yet, so for a long unattended task turn "Always allow"
  on (read the risks above first). Turning it on also releases a request that is already waiting.
- **Runs live in the runner's memory.** A finished run's transcript stays until the next run in that thread, so a phone
  that was off overnight still gets all of it. If the runner restarts (a reboot, setting the machine up again), a run
  that was going is lost; the thread then shows *Interrupted*.
- **Out of contact.** If the machine does not answer for about two minutes, the thread shows *Interrupted*; opening it
  asks again, and picks the run back up if it is still there.
- **Older runners** (set up before this) cannot host runs. The app notices, runs the loop on the phone as before, and
  says so; set the machine up again to update it.
- Threads on **this phone** still run in the app and stop when it is closed.

## How it works (own server)

1. **Setup (once, over SSH).** In Settings, "Set up a machine". Give a host, user and a password or private key.
   The app shows the server's host key fingerprint for you to confirm, then installs what the agent needs
   (Java, git, Python, build tools), uploads the runner program it ships with, creates a self-signed
   certificate and a random access token, and starts the runner as an unprivileged systemd service.
2. **Afterwards, HTTPS only.** SSH is not used again and the login is not stored. The app keeps the machine's
   URL, the token (encrypted in the Android Keystore) and the certificate fingerprint it read over SSH.
3. **Per thread.** Starting a thread asks "This phone" or a machine. A thread on a machine gets the same file
   tools plus `run_command`, working in its own folder there (`/var/lib/kamal-runner/workspaces/<thread id>`).
   Memory (notes) and the transcript stay on the phone.

```
phone                                     your machine
 app --SSH, once--------------------->    install runner, certificate, token, systemd unit
 app --HTTPS + token, cert pinned---->    runner (unprivileged user) -> files and bash per thread
```

Requirements: Debian or Ubuntu with systemd and apt, reachable over SSH as root or a user with passwordless
sudo. The runner listens on TCP 8443 by default; if the machine has a firewall or a cloud security group,
allow that port (setup does this for ufw only, and tells you when the phone cannot connect).

Running setup again on the same machine is an update: it replaces the runner, the certificate and the token,
so the app saves the new ones.

## Security model

This is remote code execution on purpose, so:

- **Every command needs your approval** in the app and shows the exact command. Files it writes there too. Settings → "Always allow" turns the prompts off (off by default); then nothing stands between the model, or anything injected into its context, and a shell on the machine, so use it only with a machine that holds nothing you care about.
- **Access:** a 256-bit random token (constant-time compared; failed attempts are slowed) over TLS. The app
  trusts exactly one certificate, identified by its SHA-256 fingerprint, so a stranger's certificate or a
  man-in-the-middle is refused. The trust anchor is the SSH host key you confirm at setup.
- **Secrets stay out of the way:** the token and keystore password reach the machine as uploaded files, never
  on a command line. Commands run with a scrubbed environment (nothing inherited but `PATH`), no stdin, a
  timeout, and the whole process tree is killed on timeout or when you press Stop.
- **Blast radius:** the service runs as `kamal-runner`, not root, with `NoNewPrivileges`, `ProtectSystem=strict`,
  `ProtectHome` and `PrivateTmp`; it can write only under `/var/lib/kamal-runner`.
- **Your Ollama key goes to the machine, for the length of a run.** The agent's loop runs on the machine (see
  "Runs that go on without the app"), so it calls the model itself and needs the key. The app sends it with each run,
  over the pinned TLS connection. The runner keeps it in memory only: it is not written to disk (not in the env file,
  the service unit, or any run record), not logged, and never in any reply. A test starts a run with a known key and
  searches every reply and every file under the runner root for it. Also: the machine must be able to reach your
  Ollama server (`ollama.com`, or your own), since the request now comes from it and not from your phone.

Known limits (see the backlog):

- A command could try to read the key from the runner's memory, because commands run as the same user. On Ubuntu the
  kernel blocks that by default (`kernel.yama.ptrace_scope=1` stops a child from reading its parent's memory), but that
  is a system setting, not something the app guarantees. Prefer a machine that holds nothing you care about, and an
  Ollama key you can revoke.

- Commands run as the same user as the runner process, so a command could read the runner's own token from
  `/proc`. Anyone who gets approval for a command can act with the runner's power; read commands before allowing.
- The machine can reach the internet, so approved commands can send data out. Use a machine without secrets.
- Prompt injection from files or web content is mitigated by the prompt and by approval, not prevented.
- Deleting a thread or removing a machine in the app leaves files on the machine.

## Testing

- `RunnerServerTest`: auth, isolation between workspaces, cancel kills the remote process, TLS pin match,
  mismatch and missing pin.
- `SshShellTest`: the SSH layer against a real `sshd` (OpenSSH and PEM keys, host-key check, upload, timeouts).
- `RunnerBootstrapperTest`: the setup logic on a fake machine (root vs sudo, unsupported systems, secrets never
  in a command, hardening in the unit file).
- `BootstrapE2ETest` (CI job `bootstrap-e2e`): sets up a **real** Ubuntu VM exactly as the app does, works
  through it over pinned HTTPS, and checks that a second run rotates the credentials.
- `AppViewModelTest`: remote threads against a real runner started in the test, and the whole setup flow.
- `DropletSetupTest`: the DigitalOcean flow with a fake API, a fake machine and a virtual clock: retries while the
  machine boots, a wrong host key is never trusted, a droplet that never starts, a missing token permission,
  cleanup on failure, and cancellation.
- `SshKeyMaterialTest`: the generated keys against `ssh-keygen` and a real `sshd`. `CloudInitTest`: the first-boot
  config parsed as YAML and round-tripped.

**Not tested against real DigitalOcean.** The API shapes follow DigitalOcean's published OpenAPI spec and the
whole flow is exercised with fakes, but nothing has created a real droplet. The first real run is the real test of
cloud-init timing and host-key installation on their images.

## Machines set up under the old name

Before the rename the service was `mobile-ollama-runner` (user `mobile-runner`). Running setup again on such a machine
retires the old service, moves `/var/lib/mobile-ollama-runner` to `/var/lib/kamal-runner` (threads keep their files) and
installs `kamal-runner`. Not tested on a real machine yet; the unit test checks the script's order only. A machine
you do not re-run setup on keeps working as long as the old runner is up, since the app only needs its URL and token.
