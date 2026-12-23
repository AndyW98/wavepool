# Iteration 17 status

Tracker is [#179](https://github.com/AndyW98/wavepool/issues/179). The integration branch is `iteration-17`, from
`main` at v1.8.0. Iteration 16 is a separate branch that isn't merged.

## Built

- #164: Code mode's **Changes** and **Tasks** use Git where the chat runs: on the phone, in Termux or on a paired
  computer. **Set up Git** turns the sandbox's folder on the host into a repository.
- #178: a pasted page offers its videos and images in a pick list. More videos are found, including on pages built by
  scripts, and files are asked for with the page they are on.

## What has and hasn't been checked

Git on a host ran end to end against a real OpenCode 1.19.6 on a PC: set up, changes, and creating, merging and removing
a task. It hasn't run in Termux or over a real network. The page reading is tested with a local web server. The hidden
page loader and downloads from real sites have not run at all: they need a phone.

## Phone checklist

Videos and images (#178), in **Add files**:

1. Paste a news article or blog post with pictures and a video. The list should show both, with the video chosen.
2. Choose two pictures and add them. They should get thumbnails and open full size.
3. Paste a gallery page with no video. All pictures should start chosen, without icons or logos.
4. Tap **Look more closely** on a page whose pictures appear while scrolling. More should be listed.
5. Paste a page whose video only appears after loading. Wave Pool should look more closely by itself, without sound.
6. Paste a YouTube link and a playlist. Both should work as before.
7. Paste a private video. The reason should show, not a list of pictures.
8. Note any site that fails, with its message.

Git on Termux (#164), with a sandbox that runs on **Termux on this phone**:

1. In **Code → Changes**, tap **Set up Git**. The files already there should be saved as the first version.
2. Ask the assistant to edit a file. **Changes** should show the edit within about 20 seconds and name Termux.
3. In **Tasks**, start a parallel task and ask it to edit the same file. The first chat's folder shouldn't change.
4. In the task's **Terminal** tab, commit: `git commit -am "Try this"`. Then tap **Merge** in **Tasks**.
5. Stop OpenCode in Termux and open **Changes**. It should say the host can't be reached, and never show phone files.
6. Remove the task. Its branch should stay (`git branch` in the terminal).

Repeat steps 1 to 4 on a paired computer if you use one.
