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
that resolves to it through `AiAgent` as before. A chat that resolves to an external adapter is refused with a message
until #128 wires `HarnessRun` into chats. `AppContainer.harnesses` holds the app's registry; later tickets
`register` their hosts and adapters there.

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

Only versions matching `OpenCodeAdapter.TESTED_VERSIONS` (1.19.x) are accepted. To support another version, run the
live check with it and widen the pattern.

### Live check

`scripts/opencode-live-check.sh` installs OpenCode from npm into a temporary folder, starts a scripted
OpenAI-compatible model (`scripts/opencode-live/mock_model.py`, no network or key), sets up the workspace as above and
runs `OpenCodeLiveTest` against the real server: an approved edit is written, a denied one isn't, file reads stay in
the folder and a wrong password is refused. `OPENCODE_VERSION=… scripts/opencode-live-check.sh` checks another
version. The test is skipped in the normal suite.

## Testing

`app/src/test/java/app/stillwater/testing/FakeHarness.kt` has `FakeExecutionHost` (scriptable capabilities,
reachability and failures), `FakeHarnessAdapter` and `FakeHarnessSession` (push numbered events, re-deliver old
ones, record responses, prompts and file calls). `HarnessRegistryTest` and `HarnessRunTest` show their use.
Real hosts, transports and harness processes need a device or a real host: test their wire code behind these ports.
