# Chat and workspace design proposals

Wavepool opens a plain chat when AI is enabled. The new thread receives an active sandbox without requiring the user to create a project or choose a harness. Both proposals keep model, sandbox, attachments, and voice in reach. They differ in how much of the screen the workspace takes over. [Issue #127](https://github.com/AndyW98/wavepool/issues/127)

[Open the mobile wireframes](../design/iteration-9-wireframes.html) to compare default chat, the project workspace, sandbox settings, and the transition between modes in each proposal.

[Header switch image](../design/iteration-9-header-switch.png) · [Project drawer image](../design/iteration-9-project-drawer.png)

| Decision | Header switch | Project drawer |
| --- | --- | --- |
| Discoverability | A single switch labels Chat and Project in a stable location. Both modes are available at a glance. | The Project action is always in the chat header. Opening it reveals workspace options while the thread stays in view. |
| Phone screen space | Chat and project each have the full screen. The switch uses one row in the chat header. | Default chat has more vertical space. The open panel reduces the chat viewport, especially with the keyboard shown. |
| Accessibility | The switch exposes its checked state to screen readers. Visible text labels identify both modes. | On phones the panel takes modal focus and restores focus to Project when closed. On tablets the docked panel and chat have separately labelled regions. |
| Navigation | Switching modes takes one tap. The active thread and sandbox carry over. | Open or Close takes one tap and Android Back closes the panel first. Use a labelled toolbar action in addition to any gesture. |
| Several agents | Tasks gets a full pane with per-agent rows, statuses, and approvals scoped to the relevant task. | Activity and agent state remain adjacent to chat. On phones a long task list needs a link to a full-screen list. |
| Return from Files | Opening a sandbox tab preserves the thread and current mode. Back returns to the preceding screen. | **Open in Files** jumps to the same sandbox tab. Back restores the panel and its focus. |

To find the active sandbox in either proposal, tap its name beside the model in chat. The sandbox settings surface includes the name, model default, file access, tool-network permissions, and grants. The project settings link goes to the same surface. The Files sandbox tabs remain the entry point when starting from file management.

A contrasting, labelled approval card remains visible near the composer. A pending marker opens it from the workspace. The card shows the action, tool, target, sandbox, and duration. Allow and Deny are separate actions. The activity list exposes the decision afterward. Code fences use dedicated cards with optional language, copy, horizontal scrolling, and an expand action for long blocks. Colours are accompanied by visible text labels and state announcements.

## Context and migration

| Entity | Owns or references |
| --- | --- |
| Thread | Owns the conversation, attachments, work status, and optional model override. It references one active sandbox and may belong to a project. |
| Project | Organizes threads and artifacts. A project can use multiple sandboxes, with a visible per-thread active sandbox and no grants inherited across boundaries. |
| Sandbox | Holds execution files and capability policy, its default model, and an optional harness. New ordinary threads get an isolated default context. Opening Project keeps their existing sandbox. Sharing a project or attaching an existing sandbox requires an explicit choice. |
| Harness and host | A harness is the optional execution runtime. A host is where it runs. Wavepool tools remain the default. Model endpoint selection is independent of harness selection. |
| Network policy | The sandbox gate covers tools, shell, browser, and harness execution. The trusted model client uses its configured endpoint separately. The settings surface displays both paths. |

Existing threads keep their identifiers, history, selected provider, and sandbox references. They appear in ordinary chat without a project. Old threads with the existing default sandbox reference retain its files and permissions during migration. The first move into a project keeps the thread and sandbox rather than creating another conversation. Existing Files sandbox tabs open the same sandbox settings and file list. Existing Settings provider controls remain the place to manage credentials and endpoints. When AI is disabled, files and existing device navigation remain available. [Current chat-first navigation](chat-first-migration.md)

## Selected design

The owner selected **Header switch** with a single **Chat / Project** toggle. Chat is the default.
The toggle switches the active thread between the conversation and its sandbox workspace. Back
returns from Project to Chat after going up any open folder. The active model and sandbox stay
with the thread, and context such as the chat draft and pending approval survive the switch.

The Iteration 9 workspace uses existing sandbox files, settings, activity and live task controls.
Dedicated project organization, parallel worktrees, diffs and the terminal are covered by
[Iteration 12](https://github.com/AndyW98/wavepool/issues/133). The Iteration 12 integration (#91) keeps
this chat-first switch and adds a **Standard | Code** mode inside the workspace: Standard keeps Files and
Browser, while Code adds Files, Changes, Tasks and Terminal over the same chat, draft and history
([Workspace modes](architecture.md#workspace-modes-91)).
