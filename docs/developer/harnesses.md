# Harness adapters and execution hosts

A **harness** is the agent runtime that handles a chat's tool calls; an **execution host** is where it runs.
Wave Pool's own tools (`AiAgent`) are the default harness on the built-in Android host. External harnesses
(OpenCode #75, Claude Code #76) on Termux (#77) or a paired desktop or homelab host (#78) plug in through the
contract in `app/src/main/java/app/stillwater/ai/harness/` ([issue #74](https://github.com/AndyW98/wavepool/issues/74)).
The model endpoint is chosen separately.

## Resolving a chat's target

A chat's `ExecutionTarget(hostId, harnessId)` comes from its sandbox and the chat's own overrides (see
[Architecture](architecture.md#chat-execution-targets)). `HarnessRegistry.resolve(target, sandboxSettings)` turns
it into either `HarnessResolution.Available(host, adapter, capabilities, protocol, harnessVersion)` or
`HarnessResolution.Unavailable(reason, message, missing)`. There is no silent fallback: `ChatSession` shows the
message and sends nothing. The checks, in order:

| Check | `UnavailableReason` |
| --- | --- |
| AI master switch on | `AI_OFF` |
| Host and harness ids registered | `UNKNOWN_HOST`, `UNKNOWN_HARNESS` |
| The adapter supports the host's `HostKind` | `HARNESS_NOT_SUPPORTED_ON_HOST` |
| `ExecutionHost.probe()` answers (a throw counts as unreachable) | `HOST_UNREACHABLE` |
| The answer's `HostIdentity.id` is the host's id, and its fingerprint matches `pinnedFingerprint` when one is pinned | `IDENTITY_MISMATCH` |
| The harness is in `HostCapabilities.harnesses` and `adapter.supportsVersion(version)` | `HARNESS_NOT_INSTALLED`, `HARNESS_VERSION_UNSUPPORTED` |
| `adapter.protocol.negotiate(host.protocol)` finds a common version (the highest in both ranges) | `PROTOCOL_UNSUPPORTED` |
| The host enforces every constraint the sandbox needs | `POLICY_NOT_ENFORCEABLE` (with `missing`) |

Hosts are probed on every resolution, so a host that loses a capability stops resolving straight away.

## Enforcement (fail closed)

A host advertises in `HostCapabilities.enforces` only the `HostConstraint`s it enforces itself.
`SandboxEnforcement.required(settings)` lists what a sandbox needs:

| Constraint | Required when |
| --- | --- |
| `TOOL_APPROVAL_ROUTING`: every tool call is reported and waits for Wave Pool | always |
| `FILE_BOUNDARY`: nothing outside the sandbox's working directory | always |
| `NETWORK_DENIAL`: harness tools can't reach the network | Network is Off or Ask each time |
| `NETWORK_APPROVAL`: each request can be held for approval | Network is Ask each time |
| `ON_DEVICE_MODELS`: the harness's model requests stay on the phone | On-device model only |

If any required constraint is missing, the target is unavailable, so none of that harness's tools are offered.
The built-in host enforces all of them in-process (`SandboxPolicy` and the approval card in `AiAgent`).

## Sessions and events

`HarnessAdapter.start(host, SessionRequest)` and `attach(host, sessionId)` return `HarnessStart.Started(session)` or
`HarnessStart.Refused(reason)`. A `HarnessSession` has:

- `events(after: Long): Flow<HarnessEvent>`: events numbered by `seq` from 1, strictly increasing; replays those after
  `after`, then live ones, and completes after `SessionEnded`.
- `send(prompt, requestId)`: idempotent per `requestId`, so a retry after a lost connection does no new work.
- `respond(approvalId, HarnessDecision)`: `ALLOW_ONCE` or `DENY`; there is no standing approval for harness calls.
- `cancel()`: idempotent; the session ends with `EndReason.CANCELLED` exactly once.
- `files: HarnessFiles`: list, read, write and delete relative to the working directory. Wave Pool code uses
  `session.scopedFiles` (`ScopedHarnessFiles`), which applies the sandbox path rules (`SandboxPath`) before the adapter
  sees a path.

Events: `TextDelta`, `ToolCallStarted(callId, call, approvalId)`, `ToolCallFinished`, `ApprovalRequested(approvalId,
call)`, `SubagentStarted`, `SubagentFinished`, `TurnEnded(ok)` (the harness answered the latest prompt and is idle; the
session stays open), `Error(message, recoverable)` and `SessionEnded(reason)`.

`attach(host, sessionId, request)` takes the same `SessionRequest` as `start`, so an adapter can check the sandbox's
current settings again and knows the session's folder.

## Approvals

The adapter classifies each harness tool as a `HarnessToolKind` (`READ_FILE`, `WRITE_FILE`, `SHELL`, `NETWORK`,
`SUBAGENT`, `OTHER`) with the paths it touches. `HarnessToolPolicy` maps kinds to `SandboxCapability`s and asks
`SandboxPolicy`: files, shell and subagents follow Run code; fetches also need Network; `OTHER` and paths that leave the
working directory are denied. `HarnessApprovalGate` then applies the approval tier (reads Allow, everything else Ask by
default) and shows the chat's approval card (`PendingApproval` with a `HarnessToolAction`, never "always"), checking the
sandbox again after the owner answers.

`HarnessRun(session, gate, cursor)` drives a session: it answers each `ApprovalRequested` through the gate and checks
every `ToolCallStarted`. A call that needs approval must name an approval Wave Pool granted and that no call has used.
Otherwise the harness approved itself, so the run cancels the session and ends with an `Error` and
`SessionEnded(FAILED)`.

## Resume without duplicates

`HarnessRun.cursor` (`ResumeCursor`: session id, last handled `seq`, answered approvals, used approvals) moves forward
only after an event is fully handled, and is serializable (`encode`/`decode`). After a lost connection or process
death, attach to the session and start a new `HarnessRun` with the saved cursor. Events at or below the cursor are
dropped, even if the transport re-delivers them. A re-delivered approval gets its recorded answer without asking again.

## The native default

`NativeWavepoolHarness` (id `wavepool`, `isNative = true`) on `AndroidExecutionHost` (id `android`) is always registered
and can't be replaced or removed. It has no external session: `start` and `attach` refuse, and `ChatSession` runs a chat
that resolves to it through `AiAgent` as before. `AppContainer.harnesses` holds the app's registry;
`AppContainer.executionHosts` registers the saved hosts and the OpenCode adapter there.

## Chats on a harness (#128)

A sandbox has a default target (`ai_sandboxes.executionHostId`/`harnessId`, null = This phone) and a chat can override
it (`ai_chats`, null = follow the sandbox). **Runs on** sets both: in a chat (`ChatRunsOn`, shown once a host exists)
and in Settings for a sandbox (`SandboxRunsOn`). Nothing is changed while a chat is replying.

`ChatSession.reply` resolves the target with `ExecutionHosts.resolve`, which first syncs the registry with `ai_hosts`.
An unavailable target shows its message; it never falls back to the native tools. An external adapter goes to
`replyThroughHarness`:

1. Text only: a message with images is refused. The sandbox's **Run code** must be `ON`: OpenCode reads without
   asking (reads are allowed in its config) and `HarnessToolPolicy` counts reads as code, so under `ASK` or `OFF`
   the first read would be a self-approval. The host must have a folder for the sandbox (`workingDirFor`).
2. The chat's session comes from `ai_harness_sessions` (`HarnessSessionEntity`: host, harness, session id, encoded
   `ResumeCursor`, `turnOpen`). It is reattached when it is on the same host and harness and its last turn ended;
   otherwise a new session starts. A turn left open (the app stopped mid-reply) is interrupted first, because its
   remaining events would otherwise land in the new reply.
3. The user message and an empty draft are saved like a native reply. Only the new text is sent
   (`send(text, requestId = user message id)`): the harness keeps the conversation itself.
4. `HarnessRun` follows the events until `TurnEnded` or `SessionEnded`. Approvals go through `HarnessApprovalGate`
   (the sandbox, then the approval tier, then the chat's card via `ChatSession.ask`, with no "always"); `ask` refuses
   once the chat's target differs from the one the reply started on. Text is appended to the draft, tool calls become
   steps of the live task and are written to the sandbox's activity log as `<harness>:<tool>`. The cursor is saved
   after every event.
5. **Stop** cancels the harness. The session has then ended, so the next message starts a new one. A lost connection
   keeps the session: the next message reattaches. Steering and pausing aren't offered (only `AiAgent` has them).

## Hosts (#78, #77, #130)

`ai_hosts` (`ExecutionHostEntity`) holds each host: kind (`REMOTE` or `TERMUX`), name, OpenCode address, workspace
folder, pinned certificate fingerprint (remote only) and the server password, encrypted with `AiKeyStore` under the id
`host:<id>`. `ExecutionHosts`:

- `problem(setup)` checks a setup before anything is sent: a remote host needs `https://` and a confirmed SHA-256
  fingerprint; Termux needs `127.0.0.1`/`localhost`; the folder must be absolute.
- `add(setup)` probes the server and saves the host only if it demands its password, has every operation the adapter
  uses (see [Versions](#versions)) and enforces `BASELINE` (approval routing and the folder boundary; stricter sandboxes are checked per chat).
- `remove(id)` forgets its sessions and password, moves the sandboxes and chats that ran there back to This phone and
  unregisters it. **Delete all AI data** deletes every host and session (`AiDao.wipeAll`), and the key store is
  destroyed.
- `presentedFingerprint(url)` reads the certificate a host shows, for the owner to compare before pairing.

`PinnedTls` (in `ai/harness/remote/`) replaces certificate-authority trust with the pinned fingerprint: any other
certificate fails the handshake, before the password or a prompt is sent. Lint's `CustomX509TrustManager` warning
there is expected. `PinnedTlsTest` checks it with real self-signed certificates (okhttp-tls).

Settings → AI → **Hosts** (`HostsSection`) adds, checks and removes hosts and shows the setup steps (#130) with the
recommended `opencode.json` to copy. A remote host over a real network hasn't been tried yet.

### Set up Termux (#77, #154)

OpenCode publishes no Android build on npm (its platform packages are Linux glibc/musl, macOS and Windows), so
`ai/harness/termux/` installs it in a proot-distro container inside Termux and drives Termux through its
`RUN_COMMAND` service (constants from Termux's `TermuxConstants`, behaviour from its wiki page "RUN_COMMAND Intent"):

- `TermuxBridge` is the port; `AndroidTermuxBridge` starts `com.termux.app.RunCommandService` with Termux's bash,
  `-c <script>`, stdin and a mutable one-shot `PendingIntent` to `TermuxResultReceiver` (not exported), which reads
  the `result` bundle (`stdout`, `stderr`, `exitCode`, `err`/`errmsg`). Termux allows this only with Wave Pool's
  `com.termux.permission.RUN_COMMAND` (a dangerous permission, asked at runtime) and `allow-external-apps = true` in
  `~/.termux/termux.properties`, which the owner sets. The manifest declares the permission and
  `<queries><package android:name="com.termux"/>` (package visibility, Android 11+).
- The bridge only runs `TermuxScript` entries (`TermuxScripts.kt`): install proot-distro and the `wavepool`
  container (`debian`, no tag), install Node.js, npm, git and `opencode-ai@latest` in it, make
  `/root/wavepool` with the recommended `opencode.json` (on stdin), the sign-in terminal (`opencode auth login`,
  foreground), and start the server. Nothing is pinned to a version. No other command can be sent, and the
  assistant's tools have no way to reach the bridge.
- `START_SERVER` reads the password from stdin, stops the container's sessions (`proot-distro kill wavepool`), saves
  the password to a file only root in the container can read and starts `opencode serve --port 4096` with
  `proot-distro login --detach` (without `--detach`, proot-distro kills the session's processes when the command
  exits). The password never appears on a command line.
- `TermuxSetup` runs the steps (`install`/`runStep`, `signIn`, `startServer`, `addHost`, `finish`), makes the
  password (32 random bytes), waits for the server and adds it through `ExecutionHosts.add` with the fixed
  `TermuxLinux.URL` (127.0.0.1:4096) and workspace.
- **One route (#154).** Settings → AI → Hosts → **Add host** preselects **Termux on this phone** when Termux is
  installed and no Termux host exists (`TermuxOnboarding.defaultKind`); the Termux path has no address, folder or
  password fields. After the bootstrap (copy-paste `allow-external-apps`, then the runtime permission),
  `TermuxOnboarding` (`AppContainer.termuxOnboarding`, on the app scope so it survives leaving Settings) runs
  `TermuxStep`s one by one: install Linux, install OpenCode, make the workspace, start, verify (`addHost`, which
  probes). Its `TermuxProgress` holds each step's state and the error; **Retry** carries on from the failed step (a
  failed verify starts the server again). Sign-in comes after the host is added and restarts the server
  (`restartAfterSignIn`). `ui/settings/TermuxSetupCard.kt` (`TermuxSetupFlow`) is the dialog body; the old
  standalone card on the Hosts list is gone. `restart`/`update` serve the host's **Restart** and **Update
  OpenCode** buttons. `ExecutionHosts.resolve` calls `restart(id, onlyIfDown = true)` once when a Termux host is
  unreachable, then resolves again, so a chat survives Android stopping Termux.

Checked here: the proot-distro 5.11 commands and options (`list -q`, `install --name`, `login --detach`, stdin
through `login`, `kill`) on a Linux host, and `MAKE_WORKSPACE` and `START_SERVER` (with a stand-in proot-distro)
against a real OpenCode 1.19.6: the password file is mode 600, the server refuses requests without the password, and
a restart replaces the password. `TermuxSetupTest` covers the setup, the preselection and the onboarding steps
(success, a failed step and Retry from it, a failed check and Retry) with a fake bridge; `ShellRenderTest.
phoneSettingsTermux` renders Add host on the Termux path. **Not checked:** anything on a phone (the permission, `pkg` and `apt` inside
Termux, OpenCode's Linux arm64 binary under proot, Android keeping the server alive).

### Terminal on an OpenCode host (#153)

The owner's terminal (`ai/terminal`, see the architecture page) opens a PTY on the sandbox's OpenCode host when the
sandbox or chat runs on Termux or a paired computer. Checked against a running OpenCode 1.19.6 (`GET /doc` and
`scripts/opencode-live-check.sh`, which also runs `OpenCodePtyLiveTest`):

- `POST /api/pty?location[directory]=<dir>` with `{"cwd","title"}` creates it; with no `command` OpenCode runs the
  user's login shell (`/bin/bash -l` here; in Termux, Bash in the `wavepool` Linux). `OpenCodeApi.createPty`, after
  `ensureFolder` for the sandbox's folder (`OpenCodeHost.workingDirFor`).
- `GET /api/pty/{id}/connect` upgrades to a WebSocket. The same Basic `opencode:<password>` header authenticates it
  (a missing or wrong one gets 401; the `connect-token` ticket isn't needed). Text frames carry output and input;
  after replaying output OpenCode sends a binary frame `0x00` + `{"cursor":N}`. `?cursor=N` replays from N
  (`cursor=0` everything, `-1` nothing). Closing the socket doesn't end the shell; when the shell exits, OpenCode
  closes the socket (1000) and `GET /api/pty/{id}` reports `status: exited` and `exitCode`.
- `PUT /api/pty/{id}` with `{"size":{"rows","cols"}}` resizes (seen by `stty size`); `DELETE` ends it (204).
- `HostShellTerminalBackend` / `OpenCodePtyTerminalSession`: the WebSocket uses the host's client (pinned TLS for a
  paired computer) with no read timeout and a 20 s ping. Output goes through `TerminalTextFilter` (drops escape
  sequences and control characters) into an interactive `TerminalBuffer` (`\r` redraws the line, `\b` deletes). A
  drop (anything but the shell exiting) reconnects up to three times from the counted position; a Termux host that
  doesn't answer is started once (`TermuxSetup.restart(onlyIfDown)`). Stop session deletes the PTY.
- These paths are in `OpenCodeApi.TERMINAL_OPERATIONS`, not `REQUIRED_OPERATIONS`: a host without them still runs
  chats; its terminal says OpenCode doesn't offer terminals.

`HostShellTerminalBackendTest` drives it against a fake server (MockWebServer WebSockets); `OpenCodePtyLiveTest`
against the real one (`pwd`, resize, a dropped connection without repeated output, `exit 3`). **Not checked:** a
PTY in Termux under proot on a phone, and over a real network to a paired computer.

## OpenCode (#75)

`ai/harness/opencode/` drives `opencode serve` over its v2 HTTP API. Everything below was checked against OpenCode
1.19.6 (npm `opencode-ai`), its OpenAPI document (`GET /doc`) and a running server; responses recorded from it are in
`app/src/test/resources/opencode/`.

| Piece | What it does |
| --- | --- |
| `OpenCodeApi` | HTTP calls with the server password (`OPENCODE_SERVER_PASSWORD`, Basic auth as user `opencode`), no redirects, HTTPS unless the server is on 127.0.0.1 |
| `OpenCodeHost` | An `ExecutionHost` (`TERMUX` or `REMOTE`) with a workspace folder; sandbox `id` gets the folder `<workspace>/<id>` |
| `OpenCodePermissions` | Reads the `build` agent's ordered rules (`GET /api/agent`) and says which `HostConstraint`s they enforce |
| `OpenCodeEventMapper` | Durable session events and pending permissions → `HarnessEvent`s, with resumable numbers |
| `OpenCodeSession` | Merges the event stream (`GET /api/session/{id}/event`), permission polling and turn ends; reconnects |
| `OpenCodeAdapter` | Checks the folder's rules, creates the folder and the session, attaches again later |

### What OpenCode enforces, and what it doesn't

- The last permission rule matching a tool and its resource wins, so `"*": "ask"` has to come first.
  `GET /config` returns the keys reordered, so only `GET /api/agent` shows what applies.
- A tool set to `deny` disappears from the model's tool list.
- `external_directory: deny` stops file tools outside the session folder.
- **`bash` runs with the host user's full rights.** OpenCode's own warning says its scan of command paths is "advisory
  only". So a host whose rules allow `bash` enforces nothing at all, and Wave Pool refuses it. OpenCode chats get file
  tools, search and (if allowed) fetches, but no shell.
- `task` (subagents) must be `deny`: a subagent's permission requests belong to a child session that Wave Pool doesn't
  watch yet.
- Writes to `opencode.json` or `.opencode/` are classified `OTHER` and denied, so the harness can't loosen its own rules.
- `OpenCodePermissions.RECOMMENDED_JSON` meets all of these with the network off. With `webfetch`/`websearch` set to
  `ask`, the host enforces network approval but not denial.

The adapter checks the rules for the sandbox folder before every `start` and `attach`, not just at the host probe.

### Folders and sessions

OpenCode can't run a session in a folder that doesn't exist and has no folder API. `ensureFolder` starts a one-off
process through `POST /api/pty` with the fixed argument list `mkdir -p -- <folder>` (no shell), waits until the folder
answers and removes the process. The workspace folder itself must exist and be a git repository holding
`opencode.json`: OpenCode applies a project's config to the folders below it only inside one repository.

Right after start-up `GET /api/agent` returns no agents while OpenCode loads the config; `agentRules` retries.

### Events

| OpenCode | Wave Pool |
| --- | --- |
| `session.next.text.ended` | `TextDelta` with the whole text (deltas aren't durable, so they aren't replayed) |
| `session.next.tool.called` | remembered: the tool and its input |
| permission request for that `callID` (polled; not a durable event) | `ApprovalRequested` |
| first `tool.progress` or `tool.success` | `ToolCallStarted` naming the approval granted for the call, or none |
| `tool.success` / `tool.failed` | `ToolCallFinished` (a call Wave Pool denied only finishes) |
| `step.failed` | `Error(recoverable = true)` |
| session no longer in `GET /api/session/active` after a quiet moment | `TurnEnded` |

OpenCode numbers durable events from 1 and replays them after any number. Durable event `n` becomes `n × 1000` and
anything derived in between takes the next number, so numbers never go backwards. The session replays the stream from
the start on every connection (so tool inputs are known again) and the mapper drops what the client handled.
OpenCode lists a permission only until it is answered: after a process death between an approval and its tool
running, the tool looks unapproved and `HarnessRun` stops the session (fail closed).

Prompts use a message id derived from the request id (`msg_wp…`); OpenCode admits an id once, so a retried send does
no new work. `cancel()` calls `POST /api/session/{id}/interrupt`.

### Versions

Wave Pool doesn't pin an OpenCode version. `OpenCodeHost.probe()` reads the server's OpenAPI document (`GET /doc`)
and refuses a server whose document lacks any of `OpenCodeApi.REQUIRED_OPERATIONS` (each method and path the adapter
calls), naming what's missing; it re-reads it when the version changes. The permission rules are still read for each
folder as above, so a new version that changes them is caught there. Response shapes were recorded from 1.19.6
(`src/test/resources/opencode/`, `doc-paths.json` is its `/doc` paths); run the live check with another version
(`OPENCODE_VERSION=…`) to check it end to end. 1.18.35's `/doc` lists the same paths, but its server didn't answer
`/global/health` here, so it shows as unreachable.

### Live check

`scripts/opencode-live-check.sh` installs OpenCode from npm into a temporary folder, starts a scripted
OpenAI-compatible model (`scripts/opencode-live/mock_model.py`, no network or key), sets up the workspace as above and
runs `OpenCodeLiveTest` against the real server: an approved edit is written, a denied one isn't, file reads stay in
the folder and a wrong password is refused. `OPENCODE_VERSION=… scripts/opencode-live-check.sh` checks another
version. The test is skipped in the normal suite.

## Claude Code (#76): not yet

Checked on 2026-12-19 against `@anthropic-ai/claude-agent-sdk` 0.3.353 (its `sdk.d.ts`): the Agent SDK has what an
adapter needs. `canUseTool` is called before each tool runs, `disallowedTools` removes tools (such as `Bash`) from
the model, `cwd` sets the session folder and `resume` reloads a session by id. But it is a Node library with no
server of its own, and its licence (all rights reserved, Anthropic's legal agreements) doesn't allow bundling it.
Driving it from the phone therefore needs a bridge service that the owner installs on the host next to Claude Code:
the SDK, plus an authenticated HTTP API in the shape of the OpenCode one. Its `canUseTool` would wait for Wave Pool's
answer. That is a new component with its own security review, so it moves to a later iteration. Like OpenCode, the
SDK publishes no Android build (Linux, macOS and Windows packages only).

## Git on an OpenCode host (#84, #104, #164)

Code mode's **Changes** and **Tasks** follow where the chat runs. On this phone they use the phone's `git`
(`ProcessGitRunner`); on Termux or a paired computer they use the host's, in the sandbox's folder there. A `GitPlace`
(`ai/worktree`) is a host, its folder and its `GitRunner`; `HostGit` finds it, and a removed or unreachable host is an
error, never a fallback to the phone.

**The route.** `OpenCodeGitRunner` runs `git` as a one-off PTY process (`OpenCodeApi.runProgram`, the endpoints the
terminal uses). Checked against OpenCode 1.19.6:

- OpenCode's own `/vcs/*`, `/file/status` and `/experimental/worktree` don't fit: their paths are relative to the
  workspace's repository, and its worktrees run start-up scripts and delete branches.
- A program that ends before the socket attaches loses its output (close code 4404). So the PTY runs a constant script
  (`GATE`) that waits for a line from Wave Pool and then `exec`s the program. The program and its arguments are the
  script's positional parameters, so no shell parses them.
- The command is `env sh -c GATE …`, not `sh`: OpenCode adds `-l` to the arguments of a shell.
- A PTY has one output stream and turns `\n` into `\r\n`; the script switches that off with `stty -opost`.
- Only Wave Pool's code calls `runProgram`, with `git`, `test` and `cp`. A chat can't: `bash` stays denied.

**Safety.** Hooks and the file system monitor are off (`-c core.hooksPath=/dev/null -c core.fsmonitor=false`), because a
repository's config can name commands for Git to run. For the same reason `OpenCodeEventMapper` treats a write to any
path inside `.git` as `OTHER`, which is denied. Config that the owner wrote (filters, external diffs) still applies.

**Set up Git** (`OpenCodeGitRunner.setUp`, started by the owner) copies the workspace's `opencode.json` into the
sandbox's folder, then runs `git init -b main` and commits the files there. It sets a name and email for that
repository only when the host has none. The copy matters: a repository inside the workspace **doesn't inherit** the
workspace's `opencode.json`. Its rules fall back to allowing everything, and the adapter then refuses to run. For the
same reason a parallel task needs `opencode.json` to be committed; `worktreeProblem` checks the new worktree's rules
and undoes the worktree when they are missing. OpenCode caches the rules per folder until it restarts.

**Chats and the terminal.** `ai_worktrees.hostId` (schema v32) says where a worktree is. `ChatSession.hostFolderFor`
runs the harness in it, and refuses the message when it can't be found instead of using the shared folder. A folder
change ends the saved OpenCode session. The host terminal starts in the same folder. A chat in OpenCode has no shell,
so it can't commit: the owner commits in the terminal before **Merge**.

`OpenCodeProgramTest` runs the real script and `git` behind a fake server; `OpenCodeGitLiveTest` (part of
`scripts/opencode-live-check.sh`) uses a real OpenCode. **Not checked:** Git in Termux on a phone, and over a real
network. See [AI worktrees](architecture.md#ai-worktrees-84).

## Testing

`app/src/test/java/app/stillwater/testing/FakeHarness.kt` has `FakeExecutionHost` (scriptable capabilities,
reachability, failures and a working folder), `FakeHarnessAdapter` and `FakeHarnessSession` (push numbered events,
re-deliver old ones, record responses, prompts and file calls). `HarnessRegistryTest`, `HarnessRunTest` and
`HarnessChatTest` (chats end to end through `ChatSession`) show their use; `ExecutionHostsTest` adds, resolves and
removes hosts against a scripted OpenCode server.
Real hosts, transports and harness processes need a device or a real host: test their wire code behind these ports.
