<!-- SPDX-License-Identifier: MIT -->
# Provenance

What this project is based on, and under which terms.

"The libraries" are the vendor's libraries for an MT6878 modem, identified by the SHA-256 sums below.
"Observed" means: read from the log output of the radio service with that modem.

## Written new, MIT

`src/`, `aidl/`, `tests/` with its stand-ins, the scripts, `Android.bp`, the manifest and the
documents.

## Interface definitions

| Interface | Where the definition comes from | Terms |
|---|---|---|
| `android.hardware.radio`, `android.hardware.radio.voice` | `hardware/interfaces/radio/aidl` of the Android tree. Used in the build, not copied here | Apache-2.0, stated in each file |
| `vendor.mediatek.hardware.mtkradioex.ims`, version 1: 24 of 150 calls and one data type | Written for this project in `aidl/`, see below | MIT for the text. The interface is MediaTek's; no published definition or licence for it was found |
| `vendor.mediatek.hardware.mtkradioex.voice`, version 1: 5 of 59 calls and one data type | The same | The same |

How each part of the text in `aidl/` came about:

| Part | Source |
|---|---|
| Interface names, instances | The vendor's `etc/vintf/manifest.xml` |
| Names of the calls, their order, numbers and argument types | The proxies in `vendor.mediatek.hardware.mtkradioex.ims-V1-ndk.so` and `.voice-V1-ndk.so`: exported names and the transaction code each one sends |
| Layout of `IncomingCallNotification` | The same voice library: seven strings are read in sequence. Their meaning: observed |
| Layout of `ImsConfParticipant` | The IMS library: five strings are read in sequence. Their meaning: `libmtkmipc-ril.so` |
| Meaning of arguments and values | Observed; the listings of MediaTek's app; compared with the open code below |
| Names of arguments and fields, comments | Own |

`check-aidl.py` compares every declared call with those libraries: 29 of 29 agree in name, number
and argument types. The libraries are not part of this project.

The names of arguments are the project's own: no text of LineageOS's HIDL files or of the UBports
plugin is in this project.

**Other definitions.** None fits. LineageOS has only the older HIDL form, with
Apache-2.0 stated for the folder but not in the files. The UBports plugin has the AIDL numbers in a
GPL-2.0 header, which an MIT app cannot take over. Repositories with files that look like MediaTek's
own source state no permission; they were not used.

## Read, not copied

| Source | How | Facts taken |
|---|---|---|
| MediaTek's `com.mediatek.ims` 13, `ImsService.apk` | Its log output; `dexdump` listings | Order and values of the registration requests, reaction to a radio restart, client id 1 |
| `librilfusion.so`, `libmtkmipc-ril.so` | Disassembly of single functions | One set of callbacks per slot; incoming calls wait for approval; one hold or resume at a time; ten strings in a call event; order of the fields of a SIP message; what follows when a call moves to 2G or 3G; the wake lock that an acknowledgement ends; the callback mode goes to both radio connections; when calls are left out of the list for Android's ordinary path, and which events then come to this service; what is passed on of an emergency call; only the request for the `ims` network is repeated to a new client; the mark of a test emergency call is dropped; a merge adds a call if there is a conference; the numbers of actions, results and call modes; removal by number without a call id; the list of participants does not name its conference and is never empty |
| Log output of the radio service with that app | Observed | Call events, end causes, their order, conference; direction, kind and method of SIP messages |
| [UBports plugin](https://gitlab.com/ubports/development/core/hybris-support/ofono-binder-plugin-ext-mtk) `00f9b3e` and its [Herrie82 fork](https://github.com/Herrie82/ofono-binder-plugin-ext-mtk/tree/luneos) `e01c34a`, GPL-2.0 with some BSD files | Read | Confirmation of numbers, values and order; conference |
| LineageOS `hardware/mediatek`, `mtkradioex` 2.0 and 3.0 | Read | Meaning of arguments |
| `clangsdorff/ims`, GPL-2.0; `penn5/MtIms`, no licence | Read | Comparison only |
| Android 17 source, in the LineageOS tree | Read | Choice of the IMS app, call path, handover of calls, wake locks, emergency calls, conferences, install rules |
| 3GPP TS 24.008, SIP answer codes | Standard | The table in `EndCause` |

| File | SHA-256 |
|---|---|
| `ImsService.apk` | `c6ee6afc562d86c46ff8c755c950128ca3d01fede5a41e613880037ae652af59` |
| `vendor.mediatek.hardware.mtkradioex.ims-V1-ndk.so` | `397aefdf9d2db4fe597b75c95c24a4b1f4b73fcf3cc1efeb0ee8de3536fc3dd9` |
| `vendor.mediatek.hardware.mtkradioex.voice-V1-ndk.so` | `a28301b81f2122144be8de60d74bf25c3f551b334c785c03fa610c67db0aa038` |
| `librilfusion.so` | `72b6bdd47ca605963fad03a09f49a2f0ec77aa0a3da4806c4b5cd3cea406a138` |
| `libmtkmipc-ril.so` | `ea3de650e9ccd205b72465740965515459dbb28ff6eec3adb71d8055a12b8d40` |

## Limits

- This was not a clean-room process: the people and tools that read the sources above also wrote the
  code. What was taken are facts needed to work with the radio service.
- The MIT licence covers the text of this project, not any right of MediaTek in its interface.
- The rules for analysing closed files depend on the jurisdiction and on the licence terms of the
  device. No legal review has been carried out.
