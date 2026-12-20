# Terminal

Wave Pool can give you a terminal for running commands yourself on this phone. It is your own shell: commands
aren't sent to the assistant, don't need an approval, and aren't added to the assistant's task log or a sandbox's
activity log. The assistant's tools and external agent harnesses keep their own approvals and logs, unchanged.

!!! note "Where to find it"
    In the chat header's **⋮** menu, choose **Open terminal** to jump straight to **Code** mode's
    **Terminal** tab. You can also reveal the workspace (swipe down on the chat header or tap
    **Files and browser**), switch it to **Code**, and choose **Terminal**.

## Start a terminal

1. Open the chat's workspace, switch to **Code** and choose **Terminal**. The shell starts in the chat's active
   worktree folder when it has one, otherwise the sandbox folder.
2. Read the header: it shows the host (**This phone**), the sandbox and the folder the shell starts in, and the
   notice *"This terminal is yours: commands run outside the agent's approvals and aren't in the agent's task log."*
3. Tap **Start terminal**. Type a command and press Enter (or tap **Run**). The arrow buttons recall earlier
   commands.

The shell is a separate process from the assistant. It keeps running if you leave the panel, until you tap
**Stop session**, turn the assistant off in Settings, delete the sandbox or choose **Delete all AI data**.

- **Copy** copies everything currently on screen.
- **Clear** clears the screen; the shell keeps running and new output still appears.
- **Stop session** ends the shell. **New session** starts a fresh one in the same folder.

## What the terminal can do

The terminal is yours, so the sandbox's settings don't limit it. It runs with Wave Pool's own permissions in that
sandbox's folder (or the folder the chat's workspace chose), so its commands can create, change and delete files
there. Those changes are real: check what a command will do before you run it.

Output is capped at 2,000 lines or about 200 KiB so a noisy command doesn't slow the app; when earlier output is
dropped, the screen says so.

## What it can't do yet

- **No prompt, colours or Ctrl-C.** The terminal has no PTY yet, so the shell is line-based and resizing has no
  effect (the panel notes this). Use **Stop session** to end a shell.
- **This phone only.** A remote host or Termux host doesn't have a terminal in Wave Pool yet. The terminal follows
  the chat's execution target: if the chat or its sandbox is set to a remote or Termux host, the panel says so
  instead of quietly running a local shell.

See [AI assistant](ai-assistant.md) for the assistant's own tools and approvals, which are separate from this shell.
