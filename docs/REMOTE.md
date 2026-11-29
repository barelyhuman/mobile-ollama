# Remote workspaces

On the phone the agent can only read and write files in its sandbox. A **remote workspace** is a machine you
own (a VPS, a cloud VM, a box at home) where it can also run commands: tests, builds, git, scripts.

## How it works

1. **Setup (once, over SSH).** In Settings, "Set up a machine". Give a host, user and a password or private key.
   The app shows the server's host key fingerprint for you to confirm, then installs what the agent needs
   (Java, git, Python, build tools), uploads the runner program it ships with, creates a self-signed
   certificate and a random access token, and starts the runner as an unprivileged systemd service.
2. **Afterwards, HTTPS only.** SSH is not used again and the login is not stored. The app keeps the machine's
   URL, the token (encrypted in the Android Keystore) and the certificate fingerprint it read over SSH.
3. **Per thread.** Starting a thread asks "This phone" or a machine. A thread on a machine gets the same file
   tools plus `run_command`, working in its own folder there (`/var/lib/mobile-ollama-runner/workspaces/<thread id>`).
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

- **Every command needs your approval** in the app and shows the exact command. Files it writes there too.
- **Access:** a 256-bit random token (constant-time compared; failed attempts are slowed) over TLS. The app
  trusts exactly one certificate, identified by its SHA-256 fingerprint, so a stranger's certificate or a
  man-in-the-middle is refused. The trust anchor is the SSH host key you confirm at setup.
- **Secrets stay out of the way:** the token and keystore password reach the machine as uploaded files, never
  on a command line. Commands run with a scrubbed environment (nothing inherited but `PATH`), no stdin, a
  timeout, and the whole process tree is killed on timeout or when you press Stop.
- **Blast radius:** the service runs as `mobile-runner`, not root, with `NoNewPrivileges`, `ProtectSystem=strict`,
  `ProtectHome` and `PrivateTmp`; it can write only under `/var/lib/mobile-ollama-runner`.
- **Your Ollama key never goes to the machine.**

Known limits (see the backlog):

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
