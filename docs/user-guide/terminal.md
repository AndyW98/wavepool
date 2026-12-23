# Terminal

Wave Pool can give you a terminal for running commands yourself, in the environment the chat's sandbox runs in. It
is your own shell: commands aren't sent to the assistant, don't need an approval, and aren't added to the
assistant's task log or a sandbox's activity log. The assistant can't open or use it. The assistant's tools and
external agent harnesses keep their own approvals and logs, unchanged.

!!! note "Where to find it"
    In the chat header's **⋮** menu, choose **Open terminal** to jump straight to **Code** mode's
    **Terminal** tab. You can also reveal the workspace (swipe down on the chat header or tap
    **Files and browser**), switch it to **Code**, and choose **Terminal**. Under **Open terminal** the menu says
    which shell you'll get, or why there's none.

## Which shell you get

The terminal follows where the chat runs (the chat's **Runs on**, or its sandbox's):

| Runs on | Terminal |
|---|---|
| **This phone** | **Phone shell (sh)**: Android's own `sh`, in the sandbox folder (or the chat's worktree). It is *not* your Termux environment and not Bash: no prompt, colours or Ctrl-C. |
| **Termux on this phone** | **Termux shell**: Bash in Wave Pool's Linux in Termux, in this sandbox's folder there (`/root/wavepool/<sandbox>`), or the chat's worktree. A real terminal: prompt, Ctrl-C, and the size follows the panel. |
| **Another computer** | **Shell on *name***: your login shell on that computer, in this sandbox's folder there, over the same pinned, password-protected connection the chats use. |
| A host that was removed | No terminal: **Open terminal** is greyed out and the panel says why. It never falls back to this phone. |

The terminal on Termux or another computer comes from OpenCode's server there, so that host must be set up and
reachable (for Termux, Wave Pool starts OpenCode again by itself if Android stopped it).

## Start a terminal

1. Open the chat's workspace, switch to **Code** and choose **Terminal**.
2. Read the header: what the shell is, the host, the sandbox, the folder it starts in, how Wave Pool reaches it, and
   the notice *"This terminal is yours: commands run outside the agent's approvals and aren't in the agent's task
   log."*
3. Tap **Start terminal**. Type a command and press Enter (or tap **Run**). The arrow buttons recall earlier
   commands. In a Termux or computer shell, **Run** with an empty line sends Enter, and **Ctrl-C** stops the
   running command.

The shell keeps running if you leave the panel, until you tap **Stop session**, turn the assistant off in Settings,
delete the sandbox or choose **Delete all AI data**. If the connection to Termux or a computer drops, the panel
says it's reconnecting and carries on where it was; if that fails, it says why and **New session** starts a fresh
shell. When the shell exits, the panel shows its exit code.

- **Copy** copies everything currently on screen.
- **Clear** clears the screen; the shell keeps running and new output still appears.
- **Stop session** ends the shell (on Termux or a computer, it's ended there too). **New session** starts a fresh one.

## What the terminal can do

The terminal is yours, so the sandbox's settings don't limit it. Its commands can create, change and delete files in
the folder it starts in, and anywhere else that shell's user can: on Termux or a computer, that's the host's user,
not just the sandbox folder. Those changes are real: check what a command will do before you run it.

Output is shown as plain text: colours and cursor movements are dropped, so full-screen programs (editors, `top`)
don't display properly. Output is capped at 2,000 lines or about 200 KiB so a noisy command doesn't slow the app;
when earlier output is dropped, the screen says so.

See [AI assistant](ai-assistant.md) for the assistant's own tools and approvals, which are separate from this shell.
