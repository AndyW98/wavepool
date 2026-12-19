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
call)`, `SubagentStarted`, `SubagentFinished`, `Error(message, recoverable)` and `SessionEnded(reason)`.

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

## Testing

`app/src/test/java/app/stillwater/testing/FakeHarness.kt` has `FakeExecutionHost` (scriptable capabilities,
reachability and failures), `FakeHarnessAdapter` and `FakeHarnessSession` (push numbered events, re-deliver old
ones, record responses, prompts and file calls). `HarnessRegistryTest` and `HarnessRunTest` show their use.
Real hosts, transports and harness processes need a device or a real host: test their wire code behind these ports.
