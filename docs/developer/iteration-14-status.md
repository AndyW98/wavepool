# Iteration 14 status

Tracker is [#162](https://github.com/AndyW98/wavepool/issues/162). The integration branch is
`iteration-14`. Still Water is the default palette, and existing palette choices are retained.

## Integrated

- #149, #159 and #152 use one sidebar at every width, with Settings at the bottom and one-tap access to local files.
- #153 and #154 provide an environment-labelled terminal and Termux onboarding from **Add host** without an address.
- #157 provides the full set of sandbox settings during creation.
- #158, #161 and #160 update the browser shortcut, composer send button and context-usage breakdown.
- #155 and #156 add a compact new-chat action and chat menus. A deleted sandbox can leave its chats as read-only history.
- #151 shares the file browser across this device, peers and sandboxes, with a visible storage label and actions for each source.
- #150 adds viewport-transition tests for the sidebar and file browser. They cover compact and large phones, Fold portrait and landscape, and tablet dimensions. They verify that the rail stays usable and that resizing preserves the draft, file path and storage label.

## Device review

Physical Fold verification and owner sign-off are pending. The [device review](iteration-14-device-review.md)
covers the Iteration 14 release candidate and outstanding checks from Iterations 11–13, including the environment
terminal and Termux setup. Local UI results are from Robolectric and do not record device frame timing.
