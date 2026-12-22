# Model licences

Which downloadable models Wave Pool may offer to people other than the owner (#170). Read on 2026-12-22 from the
sources linked here.

!!! warning "Not legal advice"
    This is a reading of the licences and model pages by an AI assistant. It isn't legal advice, and the owner
    hasn't approved it yet.

**Status** means:

- **Allowed:** keep the licence and copyright notice where people can read it.
- **Allowed with conditions:** the app has to do more, listed under [What the app must show](#what-the-app-must-show).
- **Left out until settled:** don't offer it to other people until the [open point](#open-points) is decided.

Wave Pool doesn't host the files: each phone downloads them from the publisher or from sherpa-onnx's releases. Whether
that makes the app a distributor isn't settled here, so the requirements below assume it does.

## Models

| Model | Licence | What it requires of an app offered to other people | Status | Source |
|---|---|---|---|---|
| Kokoro 82M: `Kokoro_no_espeak_Q8.gguf` from mmwillet2 | Weights Apache-2.0; the GGUF repository says MIT | Both notices. The file's built-in pronunciation data was generated with eSpeak NG ([open point 2](#open-points)) | Allowed with conditions | [hexgrad](https://huggingface.co/hexgrad/Kokoro-82M), [GGUF](https://huggingface.co/mmwillet2/Kokoro_GGUF) |
| KittenTTS Nano and Mini 0.8 | Apache-2.0 | The notice. Reads English through `lexicon-en-us.txt` | Left out until settled (the lexicon) | [Nano](https://huggingface.co/KittenML/kitten-tts-nano-0.8-int8), [Mini](https://huggingface.co/KittenML/kitten-tts-mini-0.8) |
| Piper Kristin medium | Repository MIT; recordings public domain | The notice. Reads English through `lexicon-en-us.txt` | Left out until settled (the lexicon) | [card](https://huggingface.co/rhasspy/piper-voices/blob/main/en/en_US/kristin/medium/MODEL_CARD), [repository](https://huggingface.co/rhasspy/piper-voices) |
| `lexicon-en-us.txt` (sherpa-onnx `tts-models` release) | None stated | Unknown | Left out until settled | [release](https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models) |
| `english-tn` text rules (same release) | Apache-2.0 (`LICENSE` inside the archive) | The notice | Allowed | [release](https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models) |
| Supertonic 3 | BigScience Open RAIL-M (model), MIT (sample code) | Pass the use restrictions on as enforceable terms, and give a copy of the licence | Allowed with conditions (acceptance) | [licence](https://huggingface.co/Supertone/supertonic-3/blob/main/LICENSE) |
| Pocket TTS | CC BY 4.0 | Credit, licence link, say it was converted | Allowed with conditions (credit) | [card](https://huggingface.co/kyutai/pocket-tts) |
| Alba McKenna voice clip (`alba-mackenna/casual.wav`) | CC BY 4.0 | Credit and licence link | Allowed with conditions (credit) | [voices](https://huggingface.co/kyutai/tts-voices) |
| Whisper base, small and large v3 turbo (ggml) | MIT | The notice | Allowed | [ggml files](https://huggingface.co/ggerganov/whisper.cpp), [OpenAI](https://github.com/openai/whisper) |
| Streaming Zipformer English 20M | Apache-2.0 | The notice | Allowed | [model](https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17) |
| Gemma 4 E2B and E4B (QAT GGUF) | Apache-2.0 | The notice | Allowed | [E2B](https://huggingface.co/google/gemma-4-E2B-it-qat-q4_0-gguf), [E4B](https://huggingface.co/google/gemma-4-E4B-it-qat-q4_0-gguf), [licence](https://ai.google.dev/gemma/docs/gemma_4_license) |
| Qwen3.5 0.8B and 2B (unsloth GGUF) | Apache-2.0 | The notice | Allowed | [0.8B](https://huggingface.co/Qwen/Qwen3.5-0.8B), [2B](https://huggingface.co/Qwen/Qwen3.5-2B) |
| LFM2.5 2.6B | LFM Open License v1.0 | Give a copy of the licence, keep notices. No commercial use by an entity with $10 million or more in yearly revenue | Left out until settled | [licence](https://huggingface.co/LiquidAI/LFM2.5-2.6B/blob/main/LICENSE) |
| Nemotron speech streaming English 0.6B | NVIDIA Open Model License (modified 2025-10-24) | Give a copy of the agreement and a `Notice` file line; see below | Allowed with conditions | [card](https://huggingface.co/nvidia/nemotron-speech-streaming-en-0.6b), [agreement](https://www.nvidia.com/en-us/agreements/enterprise-software/nvidia-open-model-license/) |
| MVSep Mega 53 Stems | MIT, code and weights | The notice | Allowed | [code licence](https://github.com/ZFTurbo/Music-Source-Separation-Training/blob/main/LICENSE), [weights](https://github.com/ZFTurbo/Music-Source-Separation-Training/issues/245) |

LFM2.5, Nemotron, Gemma 4 E4B, Qwen3.5 2B and Whisper large v3 turbo are candidates (#175), not in the app yet. Check the
exact converted file's page again when one is pinned.

## The sentences that decide

| Model | Quoted from its source |
|---|---|
| Kokoro | "With Apache-licensed weights, Kokoro can be deployed anywhere from production environments to personal projects." |
| Kokoro GGUF | The repository's metadata is "License: mit". How its phonemizer was built: "using a preexisting phonemizer (in this case espeak) and deterministically matching its behavior" ([TTS.cpp](https://github.com/mmwillet/TTS.cpp/blob/c04c77a/phonemization_training/README.md)) |
| KittenTTS | "License: apache-2.0" |
| Piper Kristin | The card gives the dataset (LibriVox) licence as "public domain" and says "Trained from scratch"; the repository says "License: mit" |
| Lexicon | Its header: "Single-word exceptions (CMUDict + en_list + compounds)" |
| Supertonic 3 | "Use-based restrictions as referenced in paragraph 5 MUST be included as an enforceable provision by You" |
| Pocket TTS | "The model weights are licensed under CC-BY-4.0" (README in the sherpa-onnx archive) |
| Alba clip | "Released under the CC BY 4.0 licence." |
| Whisper | "Whisper's code and model weights are released under the MIT License." |
| Zipformer | "license: apache-2.0" (README in the release archive) |
| Gemma 4, Qwen3.5 | "License: apache-2.0" |
| LFM2.5 | "The rights granted under this License for Commercial Use are conditioned upon You or Your Legal Entity" not reaching the $10,000,000 threshold |
| Nemotron | "Use of the model is governed by the NVIDIA Open Model License Agreement." |
| MVSep | The author: "I have released the model weights for 53-stem model under the MIT License." They give no guarantee about the training data |

## Where the lexicon comes from

`lexicon-en-us.txt` (6,305,773 bytes, SHA-256 `8b67ae54…`, the file the app pins) **comes from eSpeak NG and CMUdict,
not from Misaki**:

- Its header reads `Generated by build_lexicon.py` and `CMUDict + en_list + compounds`.
  [`en_list`](https://github.com/espeak-ng/espeak-ng/blob/master/dictsource/en_list) is an eSpeak NG dictionary
  source, and eSpeak NG is [GPL 3 or later](https://github.com/espeak-ng/espeak-ng#license-information).
- A sherpa-onnx maintainer wrote of it that it "is produced by piper phonemize (not misaki)"
  ([pull request 4350](https://github.com/k2-fsa/sherpa-onnx/pull/4350)). piper-phonemize runs eSpeak NG.
- `build_lexicon.py` wasn't found, and neither the file nor the release states a licence.

The same pull request added
[a script and workflow](https://github.com/k2-fsa/sherpa-onnx/blob/master/scripts/piper/en/run.sh) that build a new
file from Misaki's word list (Apache-2.0), phonemized by eSpeak NG again, and **overwrite the release file**. When that
runs, the app's size and checksum pin fails and KittenTTS and Piper can't be downloaded.

### A replacement

A lexicon made from [CMUdict](https://github.com/cmusphinx/cmudict/blob/master/LICENSE) (BSD 2-clause style, notice
required) is the clear candidate. One ready conversion to IPA is `en-cmudict` in
[voicegarden-lexicons](https://github.com/AACTools/voicegarden-lexicons) v0.7.0.

Checked here:

- Every symbol it uses is in the token list of KittenTTS Nano and of Piper Kristin.
- Its lines are `word<TAB>phones`. They must become `word || phones`: sherpa-onnx 2.0.4 reads a Piper lexicon without
  `||` another way, and the app's `SpokenWords` needs it too. sherpa-onnx splits `oʊ` and similar into single symbols.
- It has 135,166 entries, against 168,654 in the current file, and lacks 50,982 of the current single words. It has
  no multi-word entries (the current file has 690).

Not checked: **how it sounds.** It wasn't run through either engine. The models learned from eSpeak NG's
pronunciations and CMUdict's differ (it gives "the" as `ð ʌ` and "read" as `ɹ ˈ ɛ d`). Expect to listen to both and to
compare words it lacks. voicegarden's other English list (`en`) is CC BY-SA 4.0 and uses a tie mark neither model has.

The KittenTTS and Piper archives also contain `espeak-ng-data`. The app downloads it with the archive and doesn't
install it.

## What the app must show

For a later issue. Today **Settings → About → Open-source licences** lists each model's licence name and a link.

| For | The app needs |
|---|---|
| Every model | Name, licence, copyright holder and source, with the licence text readable (Apache-2.0 and MIT ask for a copy, not only a link) |
| Pocket TTS | "Pocket TTS by Kyutai, CC BY 4.0", link to the [licence](https://creativecommons.org/licenses/by/4.0/), and that it was converted and quantised to ONNX |
| Alba clip | "Voice: Alba McKenna, from Kyutai's tts-voices, CC BY 4.0", with the licence link. **This credit is missing today** |
| Pocket TTS use | Kyutai's page also forbids unlawful use and cloning or impersonating a voice without consent; show it |
| Supertonic 3 | Before download: the full licence including the Attachment A restrictions, an explicit **Accept**, and a record of it (date and licence version). The archive the app downloads carries only the MIT code licence, so the app must supply the Open RAIL-M text. Attachment A includes not publishing generated content without saying it's machine-generated, no impersonation without consent, and no medical advice |
| CMUdict lexicon, if adopted | Its copyright notice and disclaimer |
| Nemotron, if added | A copy of the agreement and "Licensed by NVIDIA Corporation under the NVIDIA Open Model License". Use must follow NVIDIA's Trustworthy AI terms and trade law; rights end if a safety guardrail is bypassed without a replacement, or on suing over the model |
| LFM2.5, if added | A copy of the licence and the revenue limit in plain words before download |

## Test clips that may ship

The LJ Speech clips are in the app (#172); their transcripts were checked with speech recognition, not by ear. Nothing
else is added yet. Hugging Face, openslr, Zenodo and Wikimedia downloads are blocked where this was written, so listen
to each clip before adding it.

| Use | Clip | Licence | Notes |
|---|---|---|---|
| Speech, with transcripts | `test_wavs/0.wav`, `1.wav`, `8k.wav` in the [Zipformer release](https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17.tar.bz2) | [LibriSpeech, CC BY 4.0](https://www.openslr.org/12) | Already on phones that have live speech. Downloadable here. The archive doesn't license the clips itself: they are taken to be LibriSpeech from the model's name and `trans.txt` |
| Speech, with transcripts (**in the app**) | 18 clips of the [LJ Speech Dataset](https://keithito.com/LJ-Speech-Dataset/), in `assets/model-test-clips` | Public domain in the USA and, its author says, most likely elsewhere | A LibriVox reading. Copied from the test data of [coqui-ai/TTS](https://github.com/coqui-ai/TTS/tree/dev/tests/data/ljspeech). LibriSpeech is also made from LibriVox; whether the reader is in it wasn't checked |
| Speech | `voice-zero/bill_boerst.wav`, `caro_davy.wav`, `peter_yearsley.wav`, `stuart_bell.wav` in [kyutai/tts-voices](https://huggingface.co/kyutai/tts-voices/tree/main/voice-zero) | CC0 | 0.5 to 1 MB each; no transcripts |
| Music with singing | HoliznaCC0, [Highway Fever](https://freemusicarchive.org/music/holiznacc0/jesus-i-love-you-but-i-hate-myself/highway-fever) or [Sandman](https://freemusicarchive.org/music/holiznacc0/jesus-i-love-you-but-i-hate-myself/sandman) | CC0 1.0 | Cut a short excerpt. Instruments aren't listed |
| Music with known parts | [BabySlakh](https://zenodo.org/records/4603870) | CC BY 4.0 | Synthesised, with a file per instrument, so separation can be scored. 16 kHz, one 883 MB archive |

## Open points

These need the owner.

1. **The lexicon.** Leave KittenTTS and Piper out, or replace the lexicon with a CMUdict one and listen to it.
   Recommended: replace it, because these are the small voices slower phones need. Either way, stop depending on a
   release file that can be overwritten.
2. **Kokoro's pronunciation data.** Its author publishes the file as MIT, but the data was produced by matching eSpeak
   NG. Whether eSpeak NG's GPL reaches what it generates isn't settled here; it is the same question as for the
   lexicon, except that the lexicon also has no stated licence. Recommended: keep Kokoro, and get legal advice if the
   app is ever sold or widely published. If it is left out too, only Pocket TTS and Supertonic 3 remain.
3. **Supertonic 3.** Show the licence and record acceptance, or leave it out.
4. **LFM2.5.** Accept a licence with a revenue limit for people who use the app, or leave it out. The 2026-11-30
   speech and chat roadmap ruled it out for its licence. Recommended: leave it out.
5. **Nemotron.** Accept NVIDIA's conditions, including the guardrail and Trustworthy AI terms. Read the agreement
   itself first: this page summarises it.
6. **Approve this list** (#170), and then the notices in **About** can be built to match.
