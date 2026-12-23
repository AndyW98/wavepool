# Changelog

## [1.10.0](https://github.com/AndyW98/wavepool/compare/v1.9.0...v1.10.0) (2026-12-23)

### Features

* **ai:** follow changes and run parallel tasks on the chat's host ([7d58911](https://github.com/AndyW98/wavepool/commit/7d58911f0d86c402b6de785f776be61fb4a16908)), closes [#164](https://github.com/AndyW98/wavepool/issues/164)
* **library:** choose videos and images to save from any web page ([1b021a3](https://github.com/AndyW98/wavepool/commit/1b021a38ec13bbd8eefe4428359ef4708f1c03b3)), closes [#178](https://github.com/AndyW98/wavepool/issues/178)
* ship Iteration 17 page videos and images, and Git on the chat's host ([ada67c2](https://github.com/AndyW98/wavepool/commit/ada67c2178e54ef12625a8a895f6f54977da7a55)), closes [#164](https://github.com/AndyW98/wavepool/issues/164) [#178](https://github.com/AndyW98/wavepool/issues/178) [#179](https://github.com/AndyW98/wavepool/issues/179)

### Bug fixes

* **recording:** keep background recording running until the take is saved ([ffd908a](https://github.com/AndyW98/wavepool/commit/ffd908ad985c5765305db3f20301226527bb9be6))

## [1.9.0](https://github.com/AndyW98/wavepool/compare/v1.8.0...v1.9.0) (2026-12-23)

### Features

* **ai:** add Gemma 4 E4B, Qwen3.5 2B and Whisper large v3 turbo for the optimizer to try ([5d78f63](https://github.com/AndyW98/wavepool/commit/5d78f6382eba13d8e726cddbbfc946aa33689c25)), closes [#172](https://github.com/AndyW98/wavepool/issues/172) [#175](https://github.com/AndyW98/wavepool/issues/175)
* **ai:** add Optimize my AI to the top of Settings > AI ([8a71a17](https://github.com/AndyW98/wavepool/commit/8a71a173c8522b27e58b84b80e5bd83b39f730d6))
* **ai:** find and set up the best on-device models for this device ([70ef54b](https://github.com/AndyW98/wavepool/commit/70ef54b83e2630f71598eb9bf52debcdfbd06973)), closes [#173](https://github.com/AndyW98/wavepool/issues/173)
* **ai:** keep Android's own voice when none of the app's suits the device ([22d0d15](https://github.com/AndyW98/wavepool/commit/22d0d15864b528fadd2ee3264a858f35ad2f3ce3))
* **ai:** let each on-device AI use case switch between tested models ([38f0e7b](https://github.com/AndyW98/wavepool/commit/38f0e7b5958d1a33b0d5ae5bc702be3bee6fffb0)), closes [#171](https://github.com/AndyW98/wavepool/issues/171)
* **ai:** ship Iteration 16 one-tap AI optimizer ([280d33d](https://github.com/AndyW98/wavepool/commit/280d33da4626f07aec824e75432fa4d30133bdad))
* **ai:** show Supertonic's full licence and ask to accept it before the download ([392648d](https://github.com/AndyW98/wavepool/commit/392648d6789715a9c38c7806616006702df284ae))
* **ai:** test on-device models in a process of their own ([7614989](https://github.com/AndyW98/wavepool/commit/7614989694bafeafe9c2f799b2f1d6a029c0dbaa)), closes [#172](https://github.com/AndyW98/wavepool/issues/172)

### Bug fixes

* **ai:** keep the optimizer's titles, icons and buttons readable at any text size ([1d553a0](https://github.com/AndyW98/wavepool/commit/1d553a072e4542298685264a08079725c9aedfb5))

### Performance

* **ai:** keep the voice loaded between reads ([ebc0235](https://github.com/AndyW98/wavepool/commit/ebc0235e8a32227d6791dda5aa3d2af2bb950699)), closes [#169](https://github.com/AndyW98/wavepool/issues/169)
* **ai:** use newer Arm instructions for on-device chat and Kokoro where the phone has them ([9e8e1c8](https://github.com/AndyW98/wavepool/commit/9e8e1c80101e83711330419641ae8b0db28daa8c))

## [1.8.0](https://github.com/AndyW98/wavepool/compare/v1.7.0...v1.8.0) (2026-12-22)

### Features

* **ai:** choose and compare voices that read aloud on this device ([fc615af](https://github.com/AndyW98/wavepool/commit/fc615afbbf991d70ada77792e87f3cdf2bf31fec)), closes [#163](https://github.com/AndyW98/wavepool/issues/163)
* **ai:** ship Iteration 15 on-device voices and per-chat screen reads ([fa25f63](https://github.com/AndyW98/wavepool/commit/fa25f63a36376d0116b2a61956e8e0bd8f36a64f)), closes [#163](https://github.com/AndyW98/wavepool/issues/163) [#165](https://github.com/AndyW98/wavepool/issues/165) [#166](https://github.com/AndyW98/wavepool/issues/166)

### Bug fixes

* **ai:** say that phone control can tap and type ([ae3b9d7](https://github.com/AndyW98/wavepool/commit/ae3b9d7bcd7c67678df5db9d4985e3bafa757c71))
* **phone:** keep each chat's last screen read separate ([b8fe3a4](https://github.com/AndyW98/wavepool/commit/b8fe3a4800d1de58826bc50236848d2a3f811a72)), closes [#165](https://github.com/AndyW98/wavepool/issues/165)

## [1.7.0](https://github.com/AndyW98/wavepool/compare/v1.6.0...v1.7.0) (2026-12-21)

### Features

* **ai:** choose a sandbox's settings while creating it ([f2f8958](https://github.com/AndyW98/wavepool/commit/f2f8958bc423e2be5cb751cda346e5071bae52ab))
* **ai:** compact new-chat button beside the chat search; chat options from long-press or the dots button ([f35e9ec](https://github.com/AndyW98/wavepool/commit/f35e9ec7d366e1642831bf1e4f06b348dc5711bd))
* **ai:** connect the terminal to the sandbox's environment ([9a5d667](https://github.com/AndyW98/wavepool/commit/9a5d667d494da9bdfe90cc3402a33ff5ee39dd39)), closes [#153](https://github.com/AndyW98/wavepool/issues/153)
* **ai:** keep or delete a sandbox's chats when deleting it ([e3500e6](https://github.com/AndyW98/wavepool/commit/e3500e63c29827e81eddab83657f3886d156cf84)), closes [#136](https://github.com/AndyW98/wavepool/issues/136)
* **ai:** open the sandbox's browser from a globe in the chat ([e9684bb](https://github.com/AndyW98/wavepool/commit/e9684bb730ff7971d85b46ba214322de5195378e)), closes [#158](https://github.com/AndyW98/wavepool/issues/158) [#161](https://github.com/AndyW98/wavepool/issues/161) [#160](https://github.com/AndyW98/wavepool/issues/160)
* **ai:** set up Termux from Add host without an address ([b17b874](https://github.com/AndyW98/wavepool/commit/b17b8747b3f1f46be192a72d52c8111b518bfd6e)), closes [#154](https://github.com/AndyW98/wavepool/issues/154)
* **android:** ship Iteration 14 unified navigation and GUI polish ([447ca65](https://github.com/AndyW98/wavepool/commit/447ca652619631e290b6cce887616dbe2941e256))
* **ui:** make Still Water the default palette again ([7136359](https://github.com/AndyW98/wavepool/commit/71363590b740070e277328ea86eaf3d0fc481c5e))
* **ui:** merge sandbox chat list actions and retained chat history ([e8c6937](https://github.com/AndyW98/wavepool/commit/e8c69372fc5844d2e765bafe5df038fec2af95b4))
* **ui:** merge the shared file browser and responsive QA ([6c59fe2](https://github.com/AndyW98/wavepool/commit/6c59fe283df082225d5841f3c6cfd22a6f70cdac))
* **ui:** one sidebar for sandboxes, files and settings at every width ([bbc8ab6](https://github.com/AndyW98/wavepool/commit/bbc8ab6f98637e0efa10bd14b79e00337229a1fc)), closes [#149](https://github.com/AndyW98/wavepool/issues/149) [#159](https://github.com/AndyW98/wavepool/issues/159)

## [1.6.0](https://github.com/AndyW98/wavepool/compare/v1.5.0...v1.6.0) (2026-12-20)

### Features

* **ai:** let a sandbox act on the phone with your confirmation ([dbf4592](https://github.com/AndyW98/wavepool/commit/dbf459217331a703dba90212711fa76b464c2995))
* **ai:** let a sandbox read the phone's screen ([7226c02](https://github.com/AndyW98/wavepool/commit/7226c02ad0b25ac774f81a040882587dbb6fb4dd)), closes [#86](https://github.com/AndyW98/wavepool/issues/86)

## [1.5.0](https://github.com/AndyW98/wavepool/compare/v1.4.0...v1.5.0) (2026-12-20)

### Features

* **workspace:** add Iteration 12 project workspace and parallel coding ([754da99](https://github.com/AndyW98/wavepool/commit/754da99747a6e87666b940979824595661e83904)), closes [#133](https://github.com/AndyW98/wavepool/issues/133) [#105](https://github.com/AndyW98/wavepool/issues/105) [#84](https://github.com/AndyW98/wavepool/issues/84) [#104](https://github.com/AndyW98/wavepool/issues/104) [#91](https://github.com/AndyW98/wavepool/issues/91)

## [1.4.0](https://github.com/AndyW98/wavepool/compare/v1.3.0...v1.4.0) (2026-12-20)

### Features

* **ai:** bind each chat to its sandbox for life ([dd18f20](https://github.com/AndyW98/wavepool/commit/dd18f2075d3be2fe44c54c350568e8ee1c78596e)), closes [#136](https://github.com/AndyW98/wavepool/issues/136)
* **ai:** merge sandbox sidebar into Iteration 11 ([8509f0a](https://github.com/AndyW98/wavepool/commit/8509f0aa3912db4e7573bbe3ee167e2e6f9f949d))
* **ai:** open sandboxes from a sidebar (WIP) ([a2756e2](https://github.com/AndyW98/wavepool/commit/a2756e250025fd8a395f07afa56e40fda007454d))
* **ai:** reveal the workspace and review its approvals over chat ([90fc96e](https://github.com/AndyW98/wavepool/commit/90fc96efcf978eb08e7dfad94c1d2197befaf308))
* **android:** ship the Iteration 11 Minimal Pro chat workspace ([77de1ee](https://github.com/AndyW98/wavepool/commit/77de1ee428d7db18ef44f3628d48a59f58b83494))
* **ui:** add Minimal Pro palettes and make Minimal Pro the default ([3191c2d](https://github.com/AndyW98/wavepool/commit/3191c2d5a6ad52531cee6c78b567036cb3ac0015)), closes [#0A7173](https://github.com/AndyW98/wavepool/issues/0A7173)
* **ui:** compact chat chrome and add voice controls to the composer ([d4556dc](https://github.com/AndyW98/wavepool/commit/d4556dcce0e2295dd72a5811a9eee1272502bff1))
* **ui:** merge Minimal Pro colours into Iteration 11 ([dffce40](https://github.com/AndyW98/wavepool/commit/dffce40dfbbcdc0bda55818b684e67c3143ccc50))

### Bug fixes

* **ai:** keep the assistant replying when you leave the app ([6551e3c](https://github.com/AndyW98/wavepool/commit/6551e3c06ede5d72fbaf6f15fc304e39f56d9295)), closes [#146](https://github.com/AndyW98/wavepool/issues/146)
* **ai:** pause long tasks for Continue instead of failing after eight steps ([128b4fc](https://github.com/AndyW98/wavepool/commit/128b4fc180f5d8c125c645fb3eee5fef73fea10b)), closes [#147](https://github.com/AndyW98/wavepool/issues/147)

## [1.3.0](https://github.com/AndyW98/wavepool/compare/v1.2.0...v1.3.0) (2026-12-20)

### Features

* **ai:** set up OpenCode in Termux from Settings ([bf6708d](https://github.com/AndyW98/wavepool/commit/bf6708d0f6a2b503af20eb8173219f81da129404))

## [1.2.0](https://github.com/AndyW98/wavepool/compare/v1.1.0...v1.2.0) (2026-12-19)

### Features

* **assistant:** run sandbox chats in OpenCode on a paired host ([84fbfef](https://github.com/AndyW98/wavepool/commit/84fbfefd07b7ec7b8644f84338ab8230c21ebd31)), closes [#130](https://github.com/AndyW98/wavepool/issues/130) [#76](https://github.com/AndyW98/wavepool/issues/76) [#128](https://github.com/AndyW98/wavepool/issues/128) [#78](https://github.com/AndyW98/wavepool/issues/78) [#77](https://github.com/AndyW98/wavepool/issues/77) [#130](https://github.com/AndyW98/wavepool/issues/130) [#101](https://github.com/AndyW98/wavepool/issues/101)
* **harness:** add harness adapter contract and capability discovery ([98feb1e](https://github.com/AndyW98/wavepool/commit/98feb1e55c30a8790e13fe8f5d4f5bff5c826e1e)), closes [#74](https://github.com/AndyW98/wavepool/issues/74)
* **harness:** drive OpenCode servers through the harness adapter ([dcf7061](https://github.com/AndyW98/wavepool/commit/dcf706131c32149ab57c52cb12e40a8261a944c9)), closes [#75](https://github.com/AndyW98/wavepool/issues/75)

## [1.1.0](https://github.com/AndyW98/wavepool/compare/v1.0.0...v1.1.0) (2026-12-19)

### Features

* **assistant:** configure sandbox model defaults and search model catalogs ([16bd60f](https://github.com/AndyW98/wavepool/commit/16bd60f92fa2cd9717bb217754d31dac37262330))
* **assistant:** merge iteration 9 sandbox and project toggle ([27ab2ca](https://github.com/AndyW98/wavepool/commit/27ab2ca2d94cc1517994f3cd1dee993ee5a09770))
* **assistant:** merge iteration 9 sandbox model settings ([869886c](https://github.com/AndyW98/wavepool/commit/869886cc227758632d3ececd430497a278fdcea7))
* **assistant:** scope and surface sandbox approval decisions ([c28cc7c](https://github.com/AndyW98/wavepool/commit/c28cc7c3b24bbd000458ef22edb75f1e3e1aa572))
* **assistant:** toggle between chat and its sandbox workspace ([667bc57](https://github.com/AndyW98/wavepool/commit/667bc57b3610ce3d17dd124662a425275ad06d31))
* **chat:** merge fenced code panels into iteration 9 ([2ada3fa](https://github.com/AndyW98/wavepool/commit/2ada3fa2fa3b0434dc02f55fba87532fed0bf89f))
* **chat:** render fenced code in expandable highlighted panels ([bb58841](https://github.com/AndyW98/wavepool/commit/bb588417cf51844efd277a2973192979987967cd))
* **sandbox:** complete Iteration 9 environment approvals ([07327ef](https://github.com/AndyW98/wavepool/commit/07327ef1bfe25c6f74b905637a716730a441b962))
* **sandbox:** persist and revoke exact-path read grants ([7e211ab](https://github.com/AndyW98/wavepool/commit/7e211abc9d69d0d7570e8f00f4b679707f312d15))
* **sandbox:** request narrowly scoped file reads in chat ([17f914c](https://github.com/AndyW98/wavepool/commit/17f914c9fc8a10be66b06f4ae89f49462cfdb3fb))

### Bug fixes

* **assistant:** distinguish repeated permission requests ([7de1c71](https://github.com/AndyW98/wavepool/commit/7de1c71af11229128e4112aaf2e72f0ca39915ef))
* **assistant:** enforce sandbox network policy on outbound tools ([db28524](https://github.com/AndyW98/wavepool/commit/db2852461945c0467616a4451893e9cec3c42552))
* **assistant:** keep active voice and files visible in project mode ([10b84d3](https://github.com/AndyW98/wavepool/commit/10b84d3b16a58ba32e25e92c352b68ae7b12e7a9))
* **assistant:** restore the project folder after switching to chat ([1d4c0f6](https://github.com/AndyW98/wavepool/commit/1d4c0f65150b7fe167c599bb9e0fe8e1c22daa41))
* **browser:** check the latest sandbox network setting before closing ([4f5e9df](https://github.com/AndyW98/wavepool/commit/4f5e9dfa6545399bf0574bd95a1df650b0216f22))
* **browser:** revoke service worker network on teardown ([241ab4a](https://github.com/AndyW98/wavepool/commit/241ab4a0608cc4cedcd868eff778cb492223ba24))
* **browser:** stop network loads when closing sandbox sessions ([d359b62](https://github.com/AndyW98/wavepool/commit/d359b624a6142c1c0cf9af83bf0f0962de82b5ce))
* **chat:** keep code collapse control above long blocks ([077dafb](https://github.com/AndyW98/wavepool/commit/077dafb198dc1e97ebe93c52d1a5f96b41b6d5eb))
* **chat:** keep code highlighting bounded on long strings ([0cbb5de](https://github.com/AndyW98/wavepool/commit/0cbb5deaade9860afca419595cea62d862568a5e))
* **chat:** preserve incomplete fenced code from the Markdown syntax tree ([4e18bda](https://github.com/AndyW98/wavepool/commit/4e18bda8dfd4ea9a08ac153ec3a939ae03011f94))
* **sandbox:** bind saved file access to its sandbox lifecycle ([c7c590f](https://github.com/AndyW98/wavepool/commit/c7c590f4717cee0636d8bbce60ab9e947f7c702b))
* **sandbox:** keep unsuccessful revocations available to retry ([71ed463](https://github.com/AndyW98/wavepool/commit/71ed4631e43eb94e3e33b8b43e4f872533e2313c))
* **sandbox:** merge iteration 9 tool network isolation ([bdcbd0b](https://github.com/AndyW98/wavepool/commit/bdcbd0b7589d5f3c8a576a41f5d9451e04cf4feb))
* **sandbox:** merge one-time grant audit safeguards ([544600f](https://github.com/AndyW98/wavepool/commit/544600feebb43fa730d7181ef8eeb4bfd717e34e))
* **sandbox:** revalidate scoped folder grants after locking ([da37e69](https://github.com/AndyW98/wavepool/commit/da37e69d90eaf6af9277ca5189ea0a17aa719966))
* **sandbox:** suspend access when grant removal fails to persist ([1ff83c1](https://github.com/AndyW98/wavepool/commit/1ff83c15164129d73ba56895a25ef3530cbf156a))
* **settings:** keep sandbox expansion dismissible ([4301cdf](https://github.com/AndyW98/wavepool/commit/4301cdf6be3996f680745ecd9d1eca09371ac976))

## 1.0.0 (2026-12-18)

### ⚠ BREAKING CHANGES

* **ai:** the global Python sandbox and sandbox network switches
are gone. Python and its network access are set per sandbox (Run code and
Network in Settings › AI › Sandboxes).
* music groups, instruments and genres are deleted on upgrade, and
PDFs marked as sheet music become Other PDF.
* sheet music can no longer be converted to MusicXML, and MusicXML scores can no longer be viewed,
edited or played back inside the app. Use Open with to view them in a notation app.
* play-along on the original page, the measure play bar,
page following and the metronome are removed.

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_011PQ9DXMxWUNjP3a7STpemV
* concerts, their programmes, Concert Mode, Add to concert
and the "Concert programme" file type are removed. Existing concerts are
deleted by the database migration (their scores stay in the library), and
files marked as concert programmes become "Other PDF".

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_011PQ9DXMxWUNjP3a7STpemV
* new application id, so Wave Pool is a different app from
Stillwater on the device, and it only finds other Wave Pool installs
(_wavepool._tcp, protocol 1).
* **peer:** update Stillwater on every device together.

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_011PQ9DUX4c4xstPYnRhDMrx

### Features

* add Markdown notes as a file kind with text versions ([34897af](https://github.com/AndyW98/wavepool/commit/34897af5bc1a394f2d2453ea19061054e89c1a0b)), closes [#7](https://github.com/AndyW98/wavepool/issues/7)
* add PDFs and other files to the library ([e38f4dd](https://github.com/AndyW98/wavepool/commit/e38f4ddb6352036c8b61e2b252e3273c13e2a20c))
* **ai:** add a clean-session browser for the assistant ([dafd1c9](https://github.com/AndyW98/wavepool/commit/dafd1c931e51cd57e568eb07f496b46c2e5fb5af))
* **ai:** add AI settings switch and storage ([6ae5219](https://github.com/AndyW98/wavepool/commit/6ae5219adfcdbfc0e3b3d5b7d78a8fbefd3ae68b))
* **ai:** add an assistant workspace and plugins ([5297817](https://github.com/AndyW98/wavepool/commit/5297817b94c31f3505272594e52cd2b989bb32b9))
* **ai:** add an on-device model only setting to sandboxes ([301b6e1](https://github.com/AndyW98/wavepool/commit/301b6e1c74f6deb3ad236b10f19778d23edfdaff))
* **ai:** add focused chat and visible message context ([90d1920](https://github.com/AndyW98/wavepool/commit/90d19204c0384d028c8bdc406d572978bd5bf25e))
* **ai:** add model discovery, voice calls, and video context ([2eef7df](https://github.com/AndyW98/wavepool/commit/2eef7df2005c534ddd2bfac687e7dc4b0b7a80d9))
* **ai:** add searchable chat history and conversation branching ([2a6d47b](https://github.com/AndyW98/wavepool/commit/2a6d47b8755409fac1d950cc248a260d3ecd34e7))
* **ai:** approve browser actions per site; drop DuckDuckGo scraping ([43f6d4a](https://github.com/AndyW98/wavepool/commit/43f6d4aa980700384c791bae378d7b6ebf3581fc))
* **ai:** browser follows the sandbox's network setting ([6e1e025](https://github.com/AndyW98/wavepool/commit/6e1e02516d3271b5d7633c4823dccfbac2719d8f))
* **ai:** chat with a model on the phone ([57c01e2](https://github.com/AndyW98/wavepool/commit/57c01e279ada0d20029e4d926a782d7974193e29))
* **ai:** chat with the assistant about what you're viewing ([5b8b12a](https://github.com/AndyW98/wavepool/commit/5b8b12affb8564185182a5a4154d43303b74e8a3))
* **ai:** check every assistant tool call against the chat's sandbox ([a026913](https://github.com/AndyW98/wavepool/commit/a026913fa933be86db8684eb58c624997bcb8a95))
* **ai:** check the on-device model's tool calls and let it correct them ([14daee7](https://github.com/AndyW98/wavepool/commit/14daee7c9e4c9a95a0415313743cc4211f98551e)), closes [#22](https://github.com/AndyW98/wavepool/issues/22)
* **ai:** configure AI connections in Settings ([c832a05](https://github.com/AndyW98/wavepool/commit/c832a050c4516d7620c8fcbe6991a10459e60331))
* **ai:** connect to OpenRouter, Gemini, ChatGPT or Claude in a few taps ([6364b47](https://github.com/AndyW98/wavepool/commit/6364b47a42227750370e9772db8f57c0de3932f9)), closes [#70](https://github.com/AndyW98/wavepool/issues/70) [#69](https://github.com/AndyW98/wavepool/issues/69)
* **ai:** copy files between sandboxes and the library ([b5a1e1e](https://github.com/AndyW98/wavepool/commit/b5a1e1e1dc81471704efa8403a016c604ae5b1a5))
* **ai:** download on-device models from Hugging Face ([d9c1589](https://github.com/AndyW98/wavepool/commit/d9c1589776d4d0dbcb14e288984cf601c5626bf3))
* **ai:** encrypt API keys at rest ([a66118b](https://github.com/AndyW98/wavepool/commit/a66118b250ccd087605e8759452b136287558790))
* **ai:** fit long chats and files into the on-device model's context ([36d3e13](https://github.com/AndyW98/wavepool/commit/36d3e13d0b1da04d98812a01bd361c8482ee6e65))
* **ai:** give each sandbox its own browser profile and site rules ([2ecd4d6](https://github.com/AndyW98/wavepool/commit/2ecd4d6627b71af2b5a0a2c461d8d4d8126d3227))
* **ai:** give the on-device model every tool its sandbox allows ([137cb78](https://github.com/AndyW98/wavepool/commit/137cb785488a58234adbffd4798833d16206345d)), closes [#21](https://github.com/AndyW98/wavepool/issues/21)
* **ai:** keep an activity log for each sandbox ([27704ff](https://github.com/AndyW98/wavepool/commit/27704ff4ffe7b2615ba290572e924195fd5b7438))
* **ai:** keep chats in on-device-only sandboxes off cloud models ([8380725](https://github.com/AndyW98/wavepool/commit/83807256667da4020f4a6c3e745989e8ee8cdc02))
* **ai:** keep real files and folders in sandboxes ([1c22245](https://github.com/AndyW98/wavepool/commit/1c222455539af6249c6706171f79c0346ea582e5))
* **ai:** keep the assistant workspace in sandboxes ([12ccb1d](https://github.com/AndyW98/wavepool/commit/12ccb1d415469862bc4051e400eae88240a17a2d))
* **ai:** let approved Python scripts make web requests ([1142cdb](https://github.com/AndyW98/wavepool/commit/1142cdb9fd5d5ea833da45f00813473fdc5f0776))
* **ai:** let read-write sandboxes create notes and rename, move, tag or trash library files ([e22d8be](https://github.com/AndyW98/wavepool/commit/e22d8be38b3e0b1f02f7aecc680a164a77a55db4)), closes [#18](https://github.com/AndyW98/wavepool/issues/18)
* **ai:** let the assistant add links to the download queue ([b16ecfe](https://github.com/AndyW98/wavepool/commit/b16ecfee8f2f2d1c21796a4399759044c12160e5))
* **ai:** let the assistant browse, read and click with approval ([77d9517](https://github.com/AndyW98/wavepool/commit/77d951725699293006d53e90a7a22319027a0fe3))
* **ai:** log browser downloads in the sandbox activity log ([6635c32](https://github.com/AndyW98/wavepool/commit/6635c321cd08c798baafe07bce569f55f890296c))
* **ai:** make Python follow its chat's sandbox ([495af25](https://github.com/AndyW98/wavepool/commit/495af25bd8f4d60ad626bce6c265912a8ae7003a)), closes [#14](https://github.com/AndyW98/wavepool/issues/14)
* **ai:** open the browser on a configurable home page and keep its tab visible ([dcb4aed](https://github.com/AndyW98/wavepool/commit/dcb4aed94a460296a5a3f69e15f9954c8153f308)), closes [#17](https://github.com/AndyW98/wavepool/issues/17)
* **ai:** pick an on-device voice from a list and test it ([b74e7ef](https://github.com/AndyW98/wavepool/commit/b74e7ef0c1a28099fb5ffa196317eb83d717e585))
* **ai:** put voice ahead of other on-device model work ([02efe77](https://github.com/AndyW98/wavepool/commit/02efe77658f30e5658270f1dc84b561dbc988c7b)), closes [#95](https://github.com/AndyW98/wavepool/issues/95)
* **ai:** read chats and notes aloud on device ([0562c1a](https://github.com/AndyW98/wavepool/commit/0562c1a7095571aee64ac6629cd3dee1792d4af2))
* **ai:** read replies aloud as they stream ([6cac0d4](https://github.com/AndyW98/wavepool/commit/6cac0d41dccd9662309721ce30de8b929106ff86))
* **ai:** run AI actions behind approvals ([f4fa0e3](https://github.com/AndyW98/wavepool/commit/f4fa0e300a4a4db522890c58fc158835830ffdd8))
* **ai:** save browser downloads in the sandbox's Downloads folder ([6fd53d7](https://github.com/AndyW98/wavepool/commit/6fd53d7202fd3ae27f78e016ccd4029298844888))
* **ai:** set network, library, code and browser per sandbox ([bb471a3](https://github.com/AndyW98/wavepool/commit/bb471a34131d617b99ba32ab77258fc7c6be0063)), closes [#12](https://github.com/AndyW98/wavepool/issues/12) [#14](https://github.com/AndyW98/wavepool/issues/14)
* **ai:** set up on-device models from AI settings ([ceda092](https://github.com/AndyW98/wavepool/commit/ceda092ec131f56b6f869be54fd9405dc4796b1c))
* **ai:** show a live waveform while listening and speaking ([a332ede](https://github.com/AndyW98/wavepool/commit/a332ede5a1be97a464ea06f1cebef8023768c18a))
* **ai:** show on-device model only in sandbox settings and the chat ([22b37b4](https://github.com/AndyW98/wavepool/commit/22b37b40d7f5ff05f3fc98590a4e4aafc25d8040))
* **ai:** show the assistant browser beside your files ([539e141](https://github.com/AndyW98/wavepool/commit/539e1414f85ed8f18e98afdd745b0209b0735a8c))
* **ai:** speak to the assistant on the phone ([ad2d560](https://github.com/AndyW98/wavepool/commit/ad2d560c931351216e9b0de7735dc128612c0964))
* **ai:** switch a chat's sandbox from the assistant ([c9e9bb9](https://github.com/AndyW98/wavepool/commit/c9e9bb9aebac9a675a57c4a7d40fd9d7d4f16612))
* **ai:** talk to OpenAI-compatible servers ([1c3e2d8](https://github.com/AndyW98/wavepool/commit/1c3e2d820b287021375516287687fa019db3a9ec))
* **ai:** talk with the assistant hands-free ([0360dd8](https://github.com/AndyW98/wavepool/commit/0360dd8a0cbabe6644a0768baa8bd8c3fb6525d9))
* **ai:** tell the owner when a chat was cut to fit the on-device model ([642ecd0](https://github.com/AndyW98/wavepool/commit/642ecd0760e5c1f71948a099c6ac327aa5f3be3f))
* **ai:** transcribe recordings on the phone ([c6ed46e](https://github.com/AndyW98/wavepool/commit/c6ed46ef2b5ae37c1f7f47b183ac5700d9bc6e5e))
* **assistant:** continue saved replies and guard pending approvals ([8d12c34](https://github.com/AndyW98/wavepool/commit/8d12c34534583a3b292098790ef90bd76f4cd79b))
* **assistant:** keep chat tasks across screens and pause between steps ([e450205](https://github.com/AndyW98/wavepool/commit/e450205dcecc8297720f69bf095807e75cf0fefc))
* **assistant:** merge iteration 8 background execution and recovery ([db97bc5](https://github.com/AndyW98/wavepool/commit/db97bc59626c8354ece6b3b9391506883f242d9a))
* **assistant:** persist execution host and harness per chat ([91374aa](https://github.com/AndyW98/wavepool/commit/91374aaa506c03e9f67a34d0e0221cb33211a050))
* **assistant:** show live task status and a persistent voice-call strip ([eb6cf15](https://github.com/AndyW98/wavepool/commit/eb6cf15fa78bd0db90d70adb009a5a64a0673985)), closes [#93](https://github.com/AndyW98/wavepool/issues/93)
* **backup:** include PDFs and other files in backups ([02932f6](https://github.com/AndyW98/wavepool/commit/02932f6da79be677c12514f9c0b80ed3c2f4d469))
* **backup:** save backups as one compressed file ([9e738ce](https://github.com/AndyW98/wavepool/commit/9e738ce829f0c85b9ca7028c4626498ca9aef233))
* **concerts:** build concert programmes and play them in Concert Mode ([5ea09b9](https://github.com/AndyW98/wavepool/commit/5ea09b9135f981eac9d2ea1e82e4fef2d3666483))
* **concerts:** store concerts and their programmes ([d8cb40e](https://github.com/AndyW98/wavepool/commit/d8cb40e900c0dd7f233299094dae1f6e26720ca5))
* find videos on third-party pages and keep yt-dlp up to date ([c53f008](https://github.com/AndyW98/wavepool/commit/c53f008524bc1d48d10cde1dc8ffbf1e21731dd7))
* **isolation:** add isolated parts to the library, linked to their recording ([76c7069](https://github.com/AndyW98/wavepool/commit/76c7069630549546a8cf1ac97372596dbf1d4faf))
* **isolation:** add PCM resampling, chunking and crossfade ([693764c](https://github.com/AndyW98/wavepool/commit/693764ce3e62fcfd3391818b3297335484b53324))
* **isolation:** add resumable part isolation over separator and codec ports ([88117bd](https://github.com/AndyW98/wavepool/commit/88117bd4a42aeff87381965309d3849445f1706e))
* **isolation:** call it "Isolate a part" everywhere ([fda2c29](https://github.com/AndyW98/wavepool/commit/fda2c2906b7d22dea541896db8a81be66c2f2aaf)), closes [#8](https://github.com/AndyW98/wavepool/issues/8)
* **isolation:** convert MVSep's public checkpoint to GGUF on the phone ([84a79df](https://github.com/AndyW98/wavepool/commit/84a79df19cb294c8b9f45c0cfa801176f7050ce3))
* **isolation:** decode and encode audio with Android media codecs ([ed92b46](https://github.com/AndyW98/wavepool/commit/ed92b462e07a2daf520c9e3b13e5b8eaa93ee3a6))
* **isolation:** isolate a part from the player ([13f8e73](https://github.com/AndyW98/wavepool/commit/13f8e731147ef6e3cbe547b567343f4f9476018a))
* **isolation:** run part isolation as a resumable background job ([4d4e6b1](https://github.com/AndyW98/wavepool/commit/4d4e6b1082e9196f1ddbb2530027bd21d7afcbcc))
* **isolation:** separate a part with MVSep on device ([2c87626](https://github.com/AndyW98/wavepool/commit/2c8762697725cf2dfc0692479a0dfba3538ea603))
* **isolation:** set up the separation model on the phone and use it ([6fb10b0](https://github.com/AndyW98/wavepool/commit/6fb10b024483abc33785baff9e83a6883e879d9a))
* **library:** add a Trash that hides files until they're restored or purged ([3bef1c0](https://github.com/AndyW98/wavepool/commit/3bef1c04b04d975502f3f8782d4a63dc25033ab0))
* **library:** browse, open, share and delete sandbox files in the file manager ([05ad3af](https://github.com/AndyW98/wavepool/commit/05ad3af09fd87d2f4599c33c3298650294a0c35b)), closes [#17](https://github.com/AndyW98/wavepool/issues/17)
* **library:** mark files as sheet music, books or programmes ([a765684](https://github.com/AndyW98/wavepool/commit/a765684ca286e37f073eba516f9568f7069f75bb)), closes [#65](https://github.com/AndyW98/wavepool/issues/65)
* **library:** music groups, instruments and genres for sheet music ([0d8a533](https://github.com/AndyW98/wavepool/commit/0d8a533172ca1afc1b428d43eb76755521b2f524)), closes [#68](https://github.com/AndyW98/wavepool/issues/68)
* **library:** open files in Stillwater on tap, and in other apps only with Open with ([0ca9db7](https://github.com/AndyW98/wavepool/commit/0ca9db7e41272385d8d5bb1c1b5bd8d1f6da5da3))
* **library:** open photos in an in-app image viewer with play-along ([35d64c2](https://github.com/AndyW98/wavepool/commit/35d64c2a38dc9cc30fa3225565928e337258151a))
* **library:** show PDFs and other files with their own badges and filter ([166722f](https://github.com/AndyW98/wavepool/commit/166722f4b0a00ecaa74ed63c79c7c184133570af))
* **peers:** download a peer's PDF or other file on its own ([cf6a487](https://github.com/AndyW98/wavepool/commit/cf6a4870b89edf6480dd73ee4ff22c11e91d5995))
* **peers:** share PDFs and other files between devices ([6768c07](https://github.com/AndyW98/wavepool/commit/6768c078f6595e4fde2a317be73a03b03df67525))
* **reader:** add Concert Mode for distraction-free performance ([24ee73a](https://github.com/AndyW98/wavepool/commit/24ee73a3bb1ee7826b0f407e29064f5d79192b6f))
* **reader:** add stroke and partial eraser modes ([a312745](https://github.com/AndyW98/wavepool/commit/a312745cf0304fdfd6240e5ef1c590cf31fa6fa9))
* **reader:** draw on PDFs and save versions ([ba43396](https://github.com/AndyW98/wavepool/commit/ba43396460dbc055610907cf00506c79e9145fa4))
* **reader:** float the annotation toolbar over the page with an edge handle ([5479f76](https://github.com/AndyW98/wavepool/commit/5479f76a005426f578ec03ca388127257b5dd9ae))
* **reader:** half-page turns and two pages side by side ([21a37cf](https://github.com/AndyW98/wavepool/commit/21a37cf3fd37c7f219b6027a8d07014faf5dcc70))
* **reader:** play along on the original page with a measure play bar ([9fd81f9](https://github.com/AndyW98/wavepool/commit/9fd81f9e867663145093979260bb53fe36e3281e))
* **reader:** print the chosen version ([c6ce37e](https://github.com/AndyW98/wavepool/commit/c6ce37e52ed5739a60278c1a43bceff1dfab8cc8))
* **reader:** read PDF books aloud on the phone ([e9a90d2](https://github.com/AndyW98/wavepool/commit/e9a90d2b2cadcb52a6cd5e8e5d0c851ca2abe592))
* **reader:** read PDFs in Stillwater ([bfdaf1e](https://github.com/AndyW98/wavepool/commit/bfdaf1e36e7689835074bd91c277898b985b47b9))
* **reader:** record yourself while playing ([ff59a73](https://github.com/AndyW98/wavepool/commit/ff59a73e68b5241a4094d00f591c909ea4710b60))
* **reader:** turn pages with a Bluetooth pedal or keyboard ([f5626b2](https://github.com/AndyW98/wavepool/commit/f5626b2215d2d63106e5019849e53defa13f54d3))
* **recording:** crash-safe takes that are recovered on the next launch ([af07a0f](https://github.com/AndyW98/wavepool/commit/af07a0f533eaac47f3f155a74dda53e24acff1cc)), closes [#30](https://github.com/AndyW98/wavepool/issues/30)
* **recording:** keep recording with the screen off ([d254d94](https://github.com/AndyW98/wavepool/commit/d254d94eba4c787d784dd70f8b9d041fda6f646b))
* **recording:** level meter, clipping warning and sound check ([efbff75](https://github.com/AndyW98/wavepool/commit/efbff757cf6ba14645567f07c7c303c54a5dec91)), closes [#27](https://github.com/AndyW98/wavepool/issues/27)
* **recording:** quality setting and microphone choice ([f1b06a4](https://github.com/AndyW98/wavepool/commit/f1b06a4e11dfc6466fe7b89a0b778552416e7450)), closes [#26](https://github.com/AndyW98/wavepool/issues/26)
* **recording:** word recordings for any document, not scores ([7d22bcb](https://github.com/AndyW98/wavepool/commit/7d22bcb5cf2e919eb9e2ea33385a68b61e0f1cba)), closes [#8](https://github.com/AndyW98/wavepool/issues/8)
* remove concerts and Concert Mode ([6590e7b](https://github.com/AndyW98/wavepool/commit/6590e7bce1454e2b2ecc7d1a5ea642858521e3ac)), closes [#4](https://github.com/AndyW98/wavepool/issues/4) [#4](https://github.com/AndyW98/wavepool/issues/4)
* remove music groups, instruments, genres and the sheet music file type ([4e6ac91](https://github.com/AndyW98/wavepool/commit/4e6ac91ad0236fec0ef3434068beda6b69c2234f)), closes [#7](https://github.com/AndyW98/wavepool/issues/7)
* remove play-along, the measure play bar and the metronome ([d72dfb3](https://github.com/AndyW98/wavepool/commit/d72dfb354a5b4c85c6ee62a6495598eb683c7ff1)), closes [#6](https://github.com/AndyW98/wavepool/issues/6) [#5](https://github.com/AndyW98/wavepool/issues/5)
* remove score conversion, the score editor and the MusicXML viewer ([a6635d5](https://github.com/AndyW98/wavepool/commit/a6635d54bd2479117c103d3cc092afbb3bd0b0a4)), closes [#6](https://github.com/AndyW98/wavepool/issues/6)
* rename the app to Wave Pool with its own app id and peer name ([7fb0110](https://github.com/AndyW98/wavepool/commit/7fb01100a9c9479dd260703a921117c077db42b9)), closes [#1](https://github.com/AndyW98/wavepool/issues/1)
* **score:** add a MusicXML editing model ([e220927](https://github.com/AndyW98/wavepool/commit/e220927f5cdbac24f4aa771be7c969fa09dd309e))
* **score:** add the engine that turns sheet music into MusicXML drafts ([3b84415](https://github.com/AndyW98/wavepool/commit/3b844153856f8cfd005f85406c2108bf1dc1d346))
* **score:** convert a PDF score to a MusicXML draft from the reader ([21c8904](https://github.com/AndyW98/wavepool/commit/21c890493bbf2976a8f535c1975015c6abea8951))
* **score:** convert a photo or camera shot of sheet music to MusicXML ([3f1d5f3](https://github.com/AndyW98/wavepool/commit/3f1d5f304aa64462e76cc05b7c59b081bbecbe86))
* **score:** edit every note, measure and score setting from panels ([7e0e8a0](https://github.com/AndyW98/wavepool/commit/7e0e8a034109fb2a967adfd3db4e046c6e98f6c8)), closes [#73](https://github.com/AndyW98/wavepool/issues/73)
* **score:** edit score settings, note properties and measures in the model ([cf16686](https://github.com/AndyW98/wavepool/commit/cf16686a74e8fe3f0d1d4b7eb9f571363703b941))
* **score:** fix notes in the score viewer and save them as versions ([447152c](https://github.com/AndyW98/wavepool/commit/447152c43e3c2970188ddf412a6400753bf001ce))
* **score:** map converted music to where it is on the page ([9267a0c](https://github.com/AndyW98/wavepool/commit/9267a0cf1b615ff1a07edf0cd4a4980defe3bcdc))
* **score:** open a converted draft in a notation app ([abce954](https://github.com/AndyW98/wavepool/commit/abce9542215769aab16e9e586fdcdffdb47d278e))
* **score:** play a score back with a metronome ([dfb6210](https://github.com/AndyW98/wavepool/commit/dfb6210c9fc18e2e169a1ec13b9006e5ac7e656d))
* **score:** play-along session, measure play bar and page following ([3d15e12](https://github.com/AndyW98/wavepool/commit/3d15e12a6ce1686c4251f013c3a1e6815469567b)), closes [#49](https://github.com/AndyW98/wavepool/issues/49)
* **score:** read sheet music photos line by line, straightened and in halves ([39d2edb](https://github.com/AndyW98/wavepool/commit/39d2edb22ff0f95adea450847dabd7feb8772330)), closes [#50](https://github.com/AndyW98/wavepool/issues/50)
* **score:** show MusicXML in Stillwater when no notation app can open it ([2dfac56](https://github.com/AndyW98/wavepool/commit/2dfac569cb6cb3f5722fc01e7a8ae87447c42223)), closes [#48](https://github.com/AndyW98/wavepool/issues/48)
* **score:** skip rest-only bars while practising ([1a3d7d8](https://github.com/AndyW98/wavepool/commit/1a3d7d8cfe08c12a7c224ac49ae268290b2c0e8c))
* **settings:** add a debug mode with browser details ([3ab8383](https://github.com/AndyW98/wavepool/commit/3ab8383d255f826fc2fc3c2e8595ab0715cd0e12)), closes [#17](https://github.com/AndyW98/wavepool/issues/17)
* **settings:** install verified GitHub release updates ([4867beb](https://github.com/AndyW98/wavepool/commit/4867bebaa1ad83d230b632b92224a06f3900811c))
* **settings:** list open-source licences of on-device AI ([c85053d](https://github.com/AndyW98/wavepool/commit/c85053d5c32c2041016d8eab84a8976e6e7fefdb))
* **settings:** organise settings into pages ([a2428f2](https://github.com/AndyW98/wavepool/commit/a2428f2d0daca40f78b32890932f448e35e654a0))
* share files with other apps and receive them from Android's share sheet ([8585f6e](https://github.com/AndyW98/wavepool/commit/8585f6ebfd464d214d1062fb1dbec6301a61fdc2))
* show the app version in Settings and sign release builds ([767bead](https://github.com/AndyW98/wavepool/commit/767bead843805d96ea180775b56dbaa19d874cb8))
* **speech:** add one speech recognition interface and benchmark (WIP) ([6cf0481](https://github.com/AndyW98/wavepool/commit/6cf048131275f4b9f39b47cc7d903780019acb4e))
* **speech:** finish recognition backends, tests and docs ([11b83bb](https://github.com/AndyW98/wavepool/commit/11b83bbb250724ba85e40d77ae168773be7ed2d3)), closes [#72](https://github.com/AndyW98/wavepool/issues/72)
* **speech:** pluggable text-to-speech providers with voice and speed ([f269760](https://github.com/AndyW98/wavepool/commit/f2697600f4d8f66931d4fbd3fe186e4c78cd66e0)), closes [#73](https://github.com/AndyW98/wavepool/issues/73)
* **speech:** read replies aloud with ElevenLabs cloud voices ([380eb0f](https://github.com/AndyW98/wavepool/commit/380eb0fdbdfd3b042284d898beb416f5e99a60e0)), closes [#103](https://github.com/AndyW98/wavepool/issues/103)
* **theme:** add Royal Purple and Royal Blue colour themes ([de38df1](https://github.com/AndyW98/wavepool/commit/de38df14ef104382c9f5af807911be956e477848))
* **ui:** add compact design tokens and AA-contrast text colours ([6b9f6dd](https://github.com/AndyW98/wavepool/commit/6b9f6dde962d46699c82712f19fbea39f70a314a))
* **ui:** add compact select, segmented control, card and setting rows ([fe07017](https://github.com/AndyW98/wavepool/commit/fe0701747fbbb65bf504b38c7850ffa42153c314))
* **ui:** move Files and Browser into a header Tools menu ([5d2f7ac](https://github.com/AndyW98/wavepool/commit/5d2f7aca0880ee8c82a64ad143067708bb187286))
* **ui:** open to the assistant chat when AI is on ([6b9a6db](https://github.com/AndyW98/wavepool/commit/6b9a6db6563e04843e57c39d182dab2f35576b1a)), closes [#89](https://github.com/AndyW98/wavepool/issues/89)
* **ui:** show progress inside action buttons ([037f994](https://github.com/AndyW98/wavepool/commit/037f9948a4e2ff305204a52fac3b3a258c821bba))
* **ui:** use the compact controls in settings and the assistant chat ([3a2a34e](https://github.com/AndyW98/wavepool/commit/3a2a34e513e34e34baff077254d993f923ed3cc5))
* **versions:** keep a version tree for library files ([bc774ac](https://github.com/AndyW98/wavepool/commit/bc774acf62f202e3a99b3f3778fe6733e2935203))
* **versions:** share versions with your other devices and back them up ([55bd27f](https://github.com/AndyW98/wavepool/commit/55bd27fc5d9e02b1fff73a988a9134eb96821ebf))
* **versions:** store PDF ink as layers over the original ([c18bba2](https://github.com/AndyW98/wavepool/commit/c18bba2056233af36768d7bc08a299804130c67e))
* view and edit Markdown notes, saving each edit as a version ([dba2261](https://github.com/AndyW98/wavepool/commit/dba226137e320ca06f71d143699a33391d9a8627)), closes [#4](https://github.com/AndyW98/wavepool/issues/4) [#3](https://github.com/AndyW98/wavepool/issues/3) [#7](https://github.com/AndyW98/wavepool/issues/7)
* **voice:** confirm task cancellation ([726c410](https://github.com/AndyW98/wavepool/commit/726c410a3edf7c4939c86124537dba6b7945fa2c))
* **voice:** keep talking while the assistant works in voice mode ([db94033](https://github.com/AndyW98/wavepool/commit/db94033e8013c2f360c757e2cdead32a751cb26a)), closes [#67](https://github.com/AndyW98/wavepool/issues/67)
* **voice:** steer live tasks and support background calls ([de6dd26](https://github.com/AndyW98/wavepool/commit/de6dd26ac7ee1aca2523fa8f81e2eb1ebe69d59b))
* **voice:** stop speaking without stopping the task ([4da6ffc](https://github.com/AndyW98/wavepool/commit/4da6ffc55140fcac15b70a7d77c6b3e3b6754829)), closes [#68](https://github.com/AndyW98/wavepool/issues/68)

### Bug fixes

* **ai:** bind browser actions to the visible document ([cf39f75](https://github.com/AndyW98/wavepool/commit/cf39f75557a8c899a7bef8655da7b06ac1ce258d))
* **ai:** explain Claude key errors instead of a bare 400 ([d183dbc](https://github.com/AndyW98/wavepool/commit/d183dbc47783db64e6d1914e8a7661c084ad737d))
* **ai:** finish the owner's sign-in after hand-back and keep element numbers steady ([ce9ceae](https://github.com/AndyW98/wavepool/commit/ce9ceae38f065661c344169786c63c64d2caf2a5))
* **ai:** harden model streams and verify backup privacy ([28daf03](https://github.com/AndyW98/wavepool/commit/28daf0327f5fd3b0590d2060f5e345463dd7cd2f))
* **ai:** keep site matching for hosts with ports and paths ([8b82df6](https://github.com/AndyW98/wavepool/commit/8b82df6dfe64e4b51cda9e990dab6669bd87662f))
* **ai:** keep the assistant's browser from leaking typed values or trusting page-reported state ([72ffa10](https://github.com/AndyW98/wavepool/commit/72ffa10f82a05c2949417b5689875d79b4b0aa56))
* **ai:** let the owner's own logins through the assistant browser ([093851b](https://github.com/AndyW98/wavepool/commit/093851b77e7fd970475893f430c5a44944286eff))
* **ai:** match IPv6 sites in approval rules ([2febf01](https://github.com/AndyW98/wavepool/commit/2febf0181baaaba7ed4b0d71aa9ff344aac53042))
* **ai:** match sites the same way everywhere approvals are checked ([3fe3f73](https://github.com/AndyW98/wavepool/commit/3fe3f73339703db7989ad86b97d6724de061aec1))
* **ai:** never act on a page the assistant hasn't seen yet ([5cbff30](https://github.com/AndyW98/wavepool/commit/5cbff3016617ec6c43196019019a7ff73af37776))
* **ai:** never drop streamed reply chunks ([fc048d2](https://github.com/AndyW98/wavepool/commit/fc048d275ff8d300d55fc345e88b0905663a5093))
* **ai:** never give a deleted sandbox's chat the Default sandbox's settings ([4018d19](https://github.com/AndyW98/wavepool/commit/4018d19ffaefd3271d24ea2d6ecb03315cff18e6))
* **ai:** never store the key set unencrypted ([7b845d5](https://github.com/AndyW98/wavepool/commit/7b845d5ece299cf16476d5973a913afa9b298cba))
* **ai:** pick the smaller chat model below 8 GB of RAM ([d243bca](https://github.com/AndyW98/wavepool/commit/d243bca5ef048ecd50422ff30af6e30217ae81cd))
* **ai:** preserve owner logins and block stale browser actions ([41451eb](https://github.com/AndyW98/wavepool/commit/41451eb8561353bfb4f2ff679beb8c800b8a1751))
* **ai:** start each browser session clean in its sandbox's profile ([9b3743f](https://github.com/AndyW98/wavepool/commit/9b3743f584e2df6ee068ec7515569f8bf71a550d)), closes [#25](https://github.com/AndyW98/wavepool/issues/25)
* **ai:** stop an abandoned OpenRouter sign-in after its time-out ([94b3254](https://github.com/AndyW98/wavepool/commit/94b32545cee3706feb869561ab559bf6f83761b1))
* **ai:** store only an encrypted key set ([1db9d59](https://github.com/AndyW98/wavepool/commit/1db9d59721933c9fcc41289133ec5dd8b3709676))
* **ai:** use standard speech control icons ([d630045](https://github.com/AndyW98/wavepool/commit/d63004575bf3fc904ee913dfa7ba31b99ff28478))
* **ai:** verify Whisper downloads and release cancelled models ([e96a80a](https://github.com/AndyW98/wavepool/commit/e96a80a9f95b677b93ca3ffe8488fea543d9b15e))
* **ai:** warn before sending an API key over plain http ([4c94b6f](https://github.com/AndyW98/wavepool/commit/4c94b6f953b3d628b9dc5b8b9d9186fcf12d9a91))
* **backup:** count restored files, not videos ([cbd9f97](https://github.com/AndyW98/wavepool/commit/cbd9f9762862fcac233f6efe04b516fa828f7b64))
* **backup:** free restored media once it is in the library ([6977607](https://github.com/AndyW98/wavepool/commit/69776074820d47bfb071f493621b3bf5310c2ec9))
* **backup:** refuse backup entries with unsafe file ids ([ff63590](https://github.com/AndyW98/wavepool/commit/ff6359079c80a78a3e6cb58d3b537f3054537786))
* **backup:** say how many files were copied in the backup summary ([1555fb4](https://github.com/AndyW98/wavepool/commit/1555fb4d12c71914c7c99d0c76f0ba20b288c50b))
* copy files shared from other apps before importing them ([f07e44a](https://github.com/AndyW98/wavepool/commit/f07e44ae1c74d5783e6766ea3356c8cd0f2af0ca)), closes [#52](https://github.com/AndyW98/wavepool/issues/52) [#68](https://github.com/AndyW98/wavepool/issues/68)
* **isolation:** decode 24- and 32-bit audio for isolation ([5c59d21](https://github.com/AndyW98/wavepool/commit/5c59d21fb86b84f82af119bd8de394adb8590e52))
* **isolation:** delete model data with the rest of the AI data ([9af8566](https://github.com/AndyW98/wavepool/commit/9af856677b493316292292843593939dc93dd188))
* **isolation:** keep resampled audio in sync across decoder buffers ([fb5d345](https://github.com/AndyW98/wavepool/commit/fb5d3454b04c3d8ad06e28f3e55303bd5428240d))
* **isolation:** keep the isolated part until ingest copies it, and resume after system stops ([e6dcef3](https://github.com/AndyW98/wavepool/commit/e6dcef3ad1755e110b68f4f990e0f6fb66ec43db))
* **isolation:** pause for recordings and isolate one part at a time ([e7febd0](https://github.com/AndyW98/wavepool/commit/e7febd07bd7397234a237bf0dc4c07c90315f141))
* **isolation:** resume a short model download and check the config file ([00f6448](https://github.com/AndyW98/wavepool/commit/00f6448cf1d23490b674ca1f0d7908d16401e2ec))
* **isolation:** update the set-up notification in place ([b580a09](https://github.com/AndyW98/wavepool/commit/b580a096d9909bf148ed6c9105678e26faa6c7c5))
* keep peer and generic-typed videos as videos ([355eaa7](https://github.com/AndyW98/wavepool/commit/355eaa73360c173de6383d9c5ec9e8e349d53e09))
* **library:** open JPG and PNG photos in the image viewer ([788e1a1](https://github.com/AndyW98/wavepool/commit/788e1a182418c866c2af8f4b6b51bed0de8e0164)), closes [#75](https://github.com/AndyW98/wavepool/issues/75)
* **library:** trust a video or PDF extension over an unrelated MIME type ([11e6dbb](https://github.com/AndyW98/wavepool/commit/11e6dbba5a4755f86fdd15a31d3e82aca497dc9a))
* **lock:** time the app lock with the elapsed-time clock ([ec5b3bb](https://github.com/AndyW98/wavepool/commit/ec5b3bbe450addd01f67e152d497aec234477d74))
* **peers:** never expose peer PDF copies through the file provider ([56242f3](https://github.com/AndyW98/wavepool/commit/56242f359e752e6e06366c278d9b6c55fb89b42a))
* **player:** send a file that turns out to be a PDF to the reader ([c69e622](https://github.com/AndyW98/wavepool/commit/c69e62260d5703db56976d91d267c2615a48f604))
* point updates and docs at the renamed wavepool repository ([8d8145e](https://github.com/AndyW98/wavepool/commit/8d8145edbac49f7d72a84841337af3b4c963230e)), closes [#96](https://github.com/AndyW98/wavepool/issues/96)
* **reader:** erase saved ink and never lose a drawing silently ([1d28efa](https://github.com/AndyW98/wavepool/commit/1d28efae5318b7fbc233fa935a7b7e36ad7f5aa0))
* **reader:** keep ink where it was drawn when the pen lifts ([f622074](https://github.com/AndyW98/wavepool/commit/f622074f1d6ec46f370ead420baceca9a626cda4)), closes [#61](https://github.com/AndyW98/wavepool/issues/61)
* **reader:** keep unsaved ink on screen when saving fails ([9b72152](https://github.com/AndyW98/wavepool/commit/9b72152a11f68f60ebfe70ad9b5ca696cc542245))
* **reader:** queue recordings as video like their parts ([0b43c97](https://github.com/AndyW98/wavepool/commit/0b43c97173bd2f36d0b9a0e7a81cfd195bb7048e))
* **reader:** reopen PDFs with a fresh renderer ([ba0d190](https://github.com/AndyW98/wavepool/commit/ba0d1909518d6d643cc9253309ff6f7ff6e1b4f3))
* **reader:** start Concert Mode at page one and keep the practice page ([7095ab4](https://github.com/AndyW98/wavepool/commit/7095ab445e9e2aecd7b751662f3c8903b2921b8b))
* **reader:** undo a whole rub of the eraser in one step ([2b397fc](https://github.com/AndyW98/wavepool/commit/2b397fc86231074828df79a89251d78bf8e9c23e)), closes [#62](https://github.com/AndyW98/wavepool/issues/62)
* **recording:** recover unfinished takes without duplicating them ([919e10e](https://github.com/AndyW98/wavepool/commit/919e10e9d96b16f6b8f2029b9db83d6cdaf61988))
* **release:** keep the repository name in changelog links ([81a3c55](https://github.com/AndyW98/wavepool/commit/81a3c55dc1cd06aa0cb265e35c459d805b2ca04b))
* **score:** always show a way out of the score and restore the system bars ([901242b](https://github.com/AndyW98/wavepool/commit/901242bfb22aaa9360eecd758ea62971bc3339f3))
* **score:** open compressed MusicXML in the score viewer ([035b941](https://github.com/AndyW98/wavepool/commit/035b941cb99ad4514044206baf26e1f552ea379a))
* **score:** retry when the AI provider is busy, and say what it said ([3a7add4](https://github.com/AndyW98/wavepool/commit/3a7add4e552273e0b9389f760d1aad1a3e325ffd)), closes [#71](https://github.com/AndyW98/wavepool/issues/71)
* **score:** select the note you tap, by its position in the measure ([b107284](https://github.com/AndyW98/wavepool/commit/b10728484e30e7dd19dee43a3657b96fdd621627)), closes [#72](https://github.com/AndyW98/wavepool/issues/72)
* **score:** show MusicXML in Stillwater instead of handing it to catch-all apps ([ce7ad0e](https://github.com/AndyW98/wavepool/commit/ce7ad0e14d9efd35797874ce1b49d33400a5db38))
* **score:** treat .musicxml files as MusicXML even when Android calls them XML ([84d0c04](https://github.com/AndyW98/wavepool/commit/84d0c0441f7d32b540e439833a28e04cf9da76dc))
* **share:** keep the real name of files shared into the app ([219fd1a](https://github.com/AndyW98/wavepool/commit/219fd1a9eed9bca093702ac9b124c124ee0b7c65)), closes [AndyW98/stillwater#119](https://github.com/AndyW98/stillwater/issues/119)
* **test:** keep view model tests off Dispatchers.Main to stop the resetMain race ([1ab6a90](https://github.com/AndyW98/wavepool/commit/1ab6a90cc22aa0acb927004db86c7b26b6431d3b)), closes [#113](https://github.com/AndyW98/wavepool/issues/113)
* **ui:** name devices and the current rail button for TalkBack ([00a5e9a](https://github.com/AndyW98/wavepool/commit/00a5e9ac41b3a76928d1c540cbf7c51ad4046815))
* **ui:** put the folders sidebar toggle on the sidebar and round the panels consistently ([256e9f3](https://github.com/AndyW98/wavepool/commit/256e9f3fbb5cb6f684102463f67ca6feec498922))
* **versions:** skip offline peers when choosing the default ([7e79559](https://github.com/AndyW98/wavepool/commit/7e79559c85bde9f0fd7135bd725b8f56b8fd6c17))
* **versions:** version the ink file format and reject damaged files ([92c7c67](https://github.com/AndyW98/wavepool/commit/92c7c67204f7bb66ae5e5338622894e64f36b6ff))
* **watch:** don't import old PDFs from folders watched before the upgrade ([9b205ef](https://github.com/AndyW98/wavepool/commit/9b205ef10e9a37e9ae552440a499cc4bab7c79c0))

### Performance

* **isolation:** load only the chosen instrument ([5ac1ecc](https://github.com/AndyW98/wavepool/commit/5ac1ecc2ae738c317adf90bc0338c274142a043c))

### Refactoring

* **peer:** drop the legacy video API and old-peer fallbacks ([9e35f53](https://github.com/AndyW98/wavepool/commit/9e35f53e408265801a13d3eaba2750267561f54c))
