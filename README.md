<!-- SPDX-License-Identifier: MIT -->
# OpenMediatekIms

An open Android `ImsService` for phones with a MediaTek modem: calls over LTE without the closed
`com.mediatek.ims`. The modem does the SIP signalling and the voice. This service connects the
networks that the modem asks for, and translates between Android and the vendor's radio service. The
design is described in [docs/DESIGN.md](docs/DESIGN.md), the sources in [PROVENANCE.md](PROVENANCE.md).

Emergency calls are unverified: they have been tested only against a simulated radio. The service
carries them over LTE, also without a SIM; if that fails before the network answers, Android dials
them on its ordinary path. Never call an emergency number for a test, and do not use Android's test
emergency number mode: it places a real call.

## State: experimental

| | |
|---|---|
| Works, with an MT6878 modem | Registration, also after airplane mode; calls out and in over LTE: answered, cancelled, declined, missed, ended by either side; hold, a second call and swapping them; merging calls into a conference, adding a call to it, holding it and removing someone; speaker, mute and keys. Behaviour can differ between operators |
| Tried only against a simulated radio | Emergency calls and the callback mode after them; the move of a call to 3G; the VoLTE switch; the voice quality (HD) and the network of a call in Android's screens; numbers verified by the network; a restart of the radio service, requests that the modem never answers, faults of this service |
| Not tested with a modem | A second SIM, a slot without a SIM |
| Missing | Wi-Fi calling, video, voice over 5G, the notice of new voicemail over IMS, the caller's name sent by the network. Texts take Android's ordinary path |
| Refused calls leave no trace | A third call, or one for a SIM while the other SIM has a call, is refused. The phone does not ring, and the call list does not show it |
| If this service crashes during a call | Android shows the call as ended, but it may continue, and be charged, until the other side hangs up. Airplane mode should end it (not tested) |

## Requirements

- **Android 17.** The app is built in the ROM's tree and signed with its platform key.
- **The vendor's radio service**, version 1 of its AIDL interface. All three must be there:

      adb shell service list | grep -E 'IMtkRadioEx(Ims|Voice)/slot1|IRadioVoice/imsSlot1'

  Older vendors have a HIDL interface (`mtkradioex@3.0`), which this service does not know.
- **Matching methods in that interface.** `check-aidl.py`, see *Tests on the PC*, compares them with
  `vendor.mediatek.hardware.mtkradioex.ims-V1-ndk.so` and `.voice-V1-ndk.so` of your phone, from
  `/vendor/lib64`. It must say `0 differ`. Correct a difference in `aidl/` and in the package
  `radio`; no other class knows the vendor's interface.
- **Matching values in those methods**, such as the numbers of the call events. They cannot be checked
  automatically. Make a few ordinary calls with this service, and compare what `dumpsys` shows with the
  comments in `aidl/` and the numbers in `radio/CallInfo.java`.
- **SELinux:** the vendor labels these services `hal_radio_service`, see
  `/vendor/etc/selinux/vendor_service_contexts`. Otherwise the ROM needs a rule for them.

## Use in a ROM

1. Put this repository at `packages/services/OpenMediatekIms`, add `OpenMediatekIms` to
   `PRODUCT_PACKAGES`, and leave `com.mediatek.ims` out: the radio service serves only the last app
   that connects.
2. Overlay for `packages/services/Telephony`: `config_ims_mmtel_package` =
   `org.type10.mediatekims`. Do not name the package in a carrier configuration instead: Android
   then ignores the features that its manifest declares.
3. Overlay for `frameworks/base`: `config_device_volte_available` = true and
   `config_device_wfc_ims_available` = false. The operator's carrier configuration must allow VoLTE
   (`carrier_volte_available_bool`); without it Android keeps the VoLTE switch off. Android offers to
   merge calls unless `support_ims_conference_call_bool` is false. Set it to false for operators for
   which `allow_hold_call_during_emergency_bool` is false. This service refuses to merge there,
   because Android would not dial an emergency call during the merge.
4. The feature `android.hardware.telephony.ims`, from `frameworks/native/data/etc`.

## Tests on the PC

`TREE` is an Android 17 tree in which the framework has been built. Nothing is written to it.

    tests/test.sh TREE OUT_DIR                  # calls against a simulated radio
    check-aidl.py LLVM_OBJDUMP aidl LIBRARY...  # interface against your phone's libraries

`LLVM_OBJDUMP` is `prebuilts/clang/host/linux-x86/llvm-binutils-stable/llvm-objdump` in the tree.

## Tests on a phone

Use a spare phone, and a second phone for the other side. Never call an emergency number. Check the
state after each step:

    adb shell dumpsys activity service org.type10.mediatekims

| Step | Expected |
|---|---|
| Start the phone | The three parts `running`, `connected: true`, `networks: [ims up]`, `registered: true` |
| Call out: answered, busy, declined, not answered, cancelled | Sound both ways; the right reason in the call list; `calls: []` after each |
| Call in: answered, declined, missed | The same |
| Speaker, mute, keys to a voice menu | They work |
| Hold, a second call each way, swap | One call `held`, the other one heard |
| Merge the two calls; one side hangs up; add another call; remove someone; hold; end | One `conference` in `calls`, everybody heard; only the one who was removed is cut off; `calls: []` after it |
| Merge two calls while one side hangs up | The other call goes on and can be reached on the screen; `calls: []` at the end, and the next call works |
| VoLTE off in the settings, call each way, on again | `in the modem: false`, then `registered: false`; calls over 3G or 2G, if the operator has it; then registered again |
| Airplane mode on and off; SIM out and in | Registered again. Without the SIM: `connected: true`, `registered: false` |
| An hour with the screen off, then a call in | It rings as fast as before |
| Leave LTE during a call | The call goes on over 3G, or ends on both sides |

## Troubleshooting

`dumpsys` often shows where it stops:

| It shows | Meaning |
|---|---|
| Nothing, or `No services match` | Android has not chosen this service: the overlay of step 2, the feature of step 4 |
| `not declared` | The vendor has another interface |
| `not running` | The vendor's radio service has not started, or SELinux hides it (`avc: denied` in `logcat`) |
| `VoLTE switch: null` or `false` | Android has not asked for calls over LTE, or has them off: settings, carrier configuration |
| `networks: []` | The modem has not asked for its network: is another IMS app connected to it? |
| `ims not up` | Android does not get the network: the operator's access point of the type `ims` |
| `error` other than 0 in the log | The modem did not take that request; -1 means that no answer came in time. 6 for `imsBearerStateConfirm` is normal |

Report vulnerabilities privately: *Security* tab on GitHub, *Report a vulnerability*. Report anything
else with an issue that contains:

- the phone, its MediaTek chip, the versions of Android and of the vendor's firmware, the operator;
- what you did, what you expected and what happened;
- the output of `dumpsys` right after it, and of `check-aidl.py`. Neither contains numbers or names.
  `dumpsys` shows the times of the last calls, and whether one was an emergency call: remove what you
  do not want to publish.

Never attach the radio log (`adb logcat -b radio`) or a bug report: they contain phone numbers,
including your own, and location data.

## Contribute

Contributions and forks are welcome, especially reviews of the code for
[emergency calls](docs/DESIGN.md#emergency-calls). Keep each commit to one subject and explain the
reason in its message. State what was tested, and with which modem.
Never call an emergency number for a test. The service was written for
[Type10 OS](https://github.com/Type10-OS/titan2elite).

Much of the code and text was written with AI tools.

## Licence

MIT, see [LICENSE](LICENSE). This project is not affiliated with MediaTek and contains no MediaTek
code or files. MediaTek's names are used only to describe compatibility.
