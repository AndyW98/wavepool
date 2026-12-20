# Iteration 11 status

Tracker is [#144](https://github.com/AndyW98/wavepool/issues/144). The
[design checkpoint](iteration-11-design.md) records the approved layouts and interactions.
The integration branch is `iteration-11`.

- #142 Minimal Pro colours and #137 sandbox sidebar were integrated in that order, each after a
  passing local unit and lint run. The three chat screenshots shared by the palette and sandbox
  binding work were regenerated from the combined branch.
- #138 the chat header opens the Files and Browser workspace by gesture or button. The chat bar
  restores the draft and the workspace remembers the browser tab per chat.
- #145 pending requests appear over Files or Browser with the originating chat and sandbox. A
  pending bar brings back a dismissed request. The 400 ms guard applies to each new review sheet.
- #135 the chat home uses a compact title and details sheet. #141 the composer contains the voice
  and attachment controls. #140 the approval and task cards have more top padding.
- #146 background replies, #147 the 25-round pause and Continue flow, and #136 permanent sandbox
  binding are on the integration branch. Deleting a sandbox still cascades to its chats.

Physical phone verification and final sign-off are pending. Before/after renders cover the chat
layout. Device checks still need to cover the approval sheet (#145), background replies (#146),
the tool-round limit (#147), gestures, talkback, and the tap-count and responsiveness evidence
from #139 and #143.
