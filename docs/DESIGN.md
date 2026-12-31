<!-- SPDX-License-Identifier: MIT -->
# OpenMediatekIms: design

This document is for developers who change the service. The modem does the SIP signalling and the voice.
The service connects the networks that the modem asks for, and translates between Android and the
vendor's radio service.

**[M]** observed with an MT6878 modem; others may differ. **[?]** not established. What has been
tried: see [README](../README.md).

## Decisions

| Question | Decision | Why |
|---|---|---|
| Android's choice | Declared in the manifest: `MMTEL_FEATURE`, `EMERGENCY_MMTEL_FEATURE` | Android then adds both for every slot, if an overlay makes the package the default of the device |
| Process | Its own, not `android:persistent` | A fault must not take the phone app down, nor the reverse. See *Recovery* |
| UID | `android.uid.phone`, platform key, `system_ext`, not privileged | Vendor policies name the `radio` domain, and policy in `system_ext` cannot name a vendor's own types, so a UID of its own could need rules for each phone. The price: the UID may do far more than the service needs |
| Start | `directBootAware`; nothing is stored | Android binds the service before the first unlock |
| SELinux | No rule of its own | The vendor labels its services `hal_radio_service`, which the `radio` domain may use |
| Vendor interface | Only the class `Radio` knows it | A second version of the interface would turn it into an interface with two classes; no other class changes |

**Permissions the code uses:** `CONNECTIVITY_USE_RESTRICTED_NETWORKS` (the `ims` and `emergency`
networks), `READ_PRIVILEGED_PHONE_STATE` (radio power, emergency numbers, the operator's
configuration), `MODIFY_PHONE_STATE` (whether there is an emergency call) and `WAKE_LOCK`. They come
with the UID; the manifest requests none itself. The only entry from outside is the service,
protected by `BIND_IMS_SERVICE`. No receiver, activity, file, property or network traffic of its own.

## Classes

| Class | One responsibility |
|---|---|
| `OpenMediatekImsService` | Creates one `Slot` for each feature that Android asks for; `dumpsys` |
| `Slot` | One slot from the creation of its feature to the removal: registered or not; radio power; the VoLTE switch as sent to the modem. Creates the other objects of the slot, and hands the radio service on to the next `Slot` |
| `VoiceFeature` | Android's `MmTelFeature`: decision per call, VoLTE switch, capabilities, callback mode |
| `Bearers` | Networks held for the modem |
| `Calls` | The calls of a slot: ids, room for another one, priority of an emergency call, order of requests, moves to 3G |
| `Call` | State of one call; Android's `ImsCallSessionImplBase` |
| `Conference` | The conference of a slot, and the merge that makes it or adds a call to it |
| `EndCause` | Reason of an end in Android's terms |
| `radio.Radio` | Vendor services: connect, lose, connect again; names, numbers, serials, acknowledgement, wake lock |
| `radio.CallInfo` | The modem's report about a call: the numbers of its events, the order of its fields |
| `radio.VoiceCallbacks` | Callbacks of `IRadioVoice` for all its versions |
| `radio.SlotLog` | What happens in a slot, for logcat and `dumpsys` |

An event of the modem goes from `Radio` to `Slot`, and from there to `Bearers`, `Calls` or both. A
request of Android starts at `VoiceFeature` or `Call`. Slots and calls belong to the process:
Android ends the service together with the phone process, while an emergency call goes on.

- **Rule for reviewers:** `vendor.mediatek.*` and `android.hardware.radio.*` are imported only in
  `radio`. The modem's event numbers end there too.
- Requests to `Radio` carry plain types and a callback for the error of the answer. Its events go
  to one interface, `Radio.Listener`, on the main thread. All requests of a slot share one row of
  serial numbers, by which the answers find their request.
- One rule between slots: a slot refuses an incoming call while the other slot has one.

## Threads

All state of the service belongs to its main thread. There are no locks. Each slot has its own
`Handler` on that thread, with the barrier for faults (see *Recovery*).

- Android's requests (`start`, `terminate`, `hold`) are posted and return at once. Its questions
  (`shouldProcessCall`, `getState`) are answered from `volatile` fields.
- **`ImsService.getExecutor()` stays as it is.** Giving Android the service's own thread looks
  simpler, but can deadlock: Android waits for each method, often on the phone app's main thread,
  while `notifyIncomingCall` on this thread waits for that same thread. The one question to the phone
  app inside such a method, `isEmergencyNumber`, is safe: it is answered on a binder thread.

## Power and private data

- **One wake lock per slot**, counted, 5 s limit. A binder thread takes it before it acknowledges an
  event and posts it, until it is handled; the approval of an incoming call holds it until the
  answer is handled, and a loss of the radio service until the next attempt to connect, because
  timers stand still while the phone sleeps. The vendor's own lock ends with the acknowledgement.
  Acknowledging later is no substitute, because that lock has a short limit of its own.
- **No polling.** `ServiceManager.registerForNotifications` reports the radio service when it starts.
  Undeclared events are acknowledged and dropped. Timers exist only while a call or a request is
  open.
- **Few binder calls** between an event and the reaction: the modem's question about an incoming call
  and Android's request to dial should be passed on within 25 ms, also in standby.
- **No number, name, address, subscription id, field 8 of a call or content of `onXui`** (event 21,
  own addresses) in log, `dumpsys` or tests. An exception is logged as its class and lines, never
  with its text: a `NumberFormatException` quotes what it could not read, and Android keeps `Log.wtf`
  reports on disk. The simulated radio sends marked numbers, names and addresses with its events,
  and every test searches the log for them.

## Recovery

| Event | Behaviour |
|---|---|
| Radio service ends | Calls end towards Android, networks are released, and it connects again on the notification. One second after the loss it tries once more, because a failed request looks the same. Radio off: only the calls end. The connection stays, and registration and networks follow the modem's events. Networks reset by the modem: they are released and asked for again, and the service's calls end. **An emergency call that the network has answered is not ended by that**; before, Android dials again |
| Error in the service while handling an event | Logged; its ordinary calls on the slot are hung up in the modem, or they would go on unseen; then the slot connects anew. A second fault within a minute only drops the event, to prevent an endless loop. The other slot is not affected. **While an emergency call exists, on whatever path, only the event is dropped.** A fault while dialling hands the call to Android |
| The process ends | Android shows the slot's calls as ended and restarts the service after about 1 s. Calls that go on in the modem are never hung up: one could be an emergency call. Whether the modem reports them to a new client is not known [?] |
| No id within 5 s of dialling an ordinary call | The call fails. If the id comes later, that call is hung up. The answer to the next dialling tells the ids apart: it comes just before the id [M]. **A late id that can be another call's is not hung up but shown to Android**, see *Calls that Android cannot see*: during an emergency call, after Android has asked about one, after one has failed without an id, without a registration, or after the modem or the radio has started anew. Telecom is asked about the first, because Android does not ask the service before each emergency call |
| No answer to a request within 5 s, or 10 s for a merge | It counts as failed; if the request does not even reach the radio service, at once. A later answer changes nothing. So a hold or resume request that is never answered delays the next one, but does not block it |
| No end within 3 s of hanging up | A refused request is sent again every 0.5 s, unless there can be another emergency call by then. After 3 s the call ends towards Android, before Telecom gives up an emergency call that waits for it, which it does after 5 s; and at once if the modem gives its id to another call, also to one of Android's ordinary path. An emergency call has 5 s. **If an emergency call may be waiting for the end or the hold of an ordinary one, each has 1 s**. A conference that Android does not know has no limit, see *Conference* |
| No result of a merge within 10 s, a refusal, or an emergency call, a move to 3G or a loss meanwhile | The merge ends with the calls that have joined by then, see *Conference* |
| Move to 3G | The modem reports an end for a call that moves too. It is held back until Android has the call, the move has failed, the calls are back on IMS, or 20 s have passed. If the user hangs up meanwhile, the call ends at once. The modem is told as well, but **not during an emergency call**, which may have got the id, nor after one has failed without an id, until the modem starts anew |
| VoLTE switched off during a call | The call goes on, and the service follows the modem: its end, or its move to 3G. Android dials the next one on its ordinary path. Incoming calls are taken as long as the modem is registered, because the network delivers them here. **During an emergency call, on whatever path, the modem is not told**; Android's next request does it |
| A call of 2G or 3G | Allowed, except during an emergency call: it belongs to Android's ordinary path, and the modem asks the service all the same |
| A call that the service has not dialled | Android's ordinary path or an earlier process: never answered, held or hung up by the service. If its id is reported here, Android cannot see it, and the service shows it. If Android asks about an emergency call, a call that waits for its id no longer takes one |
| An SMS delivered over IMS | The service cannot acknowledge it, so the network should send it again [?]. Warning in the log |
| SIM changed or removed, or the phone app ends | Android ends the slot's calls, removes the feature and creates a new one; the old `Slot` first hangs up its ordinary calls, and then ignores late events. A call that has no id yet cannot be hung up. **An emergency call goes on**, see below |
| No SIM | The `Slot` connects for emergency calls. The radio state is not used: Android reports none at first, and later that of any empty slot |

**Why not persistent.** A persistent app is restarted without delay, but five crashes within a
minute make Android's rescue restart a `user` build, and the next time offer a factory reset.
Without it, a second crash within 2 minutes stops the service for 30 minutes. The barrier makes that
rare, and Android's ordinary path remains.

### What remains for ordinary calls

| Point | State |
|---|---|
| The modem loses a hang-up, or refuses it for 3 s | Android shows the end, but the call goes on until the other side hangs up |
| An incoming call of 2G or 3G while the radio service still counts a call of this service that never got an id | Allowed, but the radio service hides it from Android: the phone does not ring. Whether such events come here only in that state is not known [?] |
| The user answers a call whose end is held back | The request is sent, because the call can ring on over 3G. It names no call, so it could answer another one that waits there |
| The radio service refuses to answer a call | Logged only. The call rings on for the modem, and the user can hang up |
| The radio service refuses to dial | The call fails, and the user dials again. Android's ordinary path could carry it, but might then dial while an emergency call begins |
| An incoming call is refused for want of room, or because the other slot has a call | Android does not learn of it, so it is not in the call list |

## Settings and what Android learns

Android combines carrier configuration, provisioning, the user's VoLTE switch and TTY into one
request, `changeEnabledCapabilities`, and repeats it when the service returns. The service passes it
on. The only setting that it reads itself is one of the operator, see *Conference*.

- **The VoLTE switch goes to the modem** (`setImsCfgFeatureValue`, 0 or 1) when it changes, and
  after each connection. If the modem does not take it, it is sent again with Android's next
  request, or when the radio comes on, unless there is an emergency call then. Until Android has
  asked, nothing is sent. Not tested with a modem: its reaction to 0, and whether emergency calls
  over LTE are still possible then [?].
- **`setImscfg` is not sent.** The radio service gives the modem the same values by itself whenever
  the radio is switched off or on [M]. If a phone does not register without the request, this is the
  first thing to try.
- Texts need no code: the radio reports IMS, and Android sends them through it [M]. The capability is
  not declared. Forwarding, waiting and barring stay on the ordinary path too (`getUt` returns
  nothing). USSD codes are handed back. Voice over 5G is requested by Android, but not passed on.
- Each change of codec or network makes a new `ImsCallProfile`, because Android may be reading the
  old one on another thread; before the answer, Android gets it with the answer.
- **Voice codec** (HD): `speechCodecInfoIndication`. It comes at the answer or while the other end
  rings, and after each resume [M]. It names no call and belongs to the one that is not held.
- **Network:** LTE from the start, then what `callRatIndication` says. For an incoming call that
  event need not come [M].
- **Verified number:** `verstat` in the caller's address, field 8 of an incoming call. It is set
  before the call is announced, because Android reads it once. That the modem fills the field for
  this service is likely, not established [?].

## Conference

The modem and the network build it. The service sends one request, `conference`, and translates what
follows. A conference is a `Call` with an id of its own from the modem, so that hold, resume, keys and
the end need no code of their own.

Two calls are merged in this order [M]: event 130 with the mode of a host, 131 for the active call,
the connection of the host, then for each call its result (`econfResultIndication`) and its end, and
a list of participants. The end of a call can come before its result, and the answer to the request
before the last result. If there is a conference, the same request adds the other call to it, and the
modem resumes the conference by itself.

- **Android hears nothing of the calls during a merge.** A hold that is reported then makes the phone
  process crash later, like an end that is reported twice.
- **At its end** the calls that have joined are `TERMINATED` before `callSessionMergeComplete`,
  because Android compares the states of both in that moment. One that has not joined stays as a held
  call. After a failure, `callSessionMergeFailed` comes first, then what has happened to each call.
- **After a failure the active call is heard again.** If the modem still holds it after 0.5 s, the
  service resumes it, and Android hears of the hold only if that fails. Android could not do it:
  with two held calls it resumes the other one, whichever the user chooses. No request is sent if
  another call is heard, during a move to 3G or if there can be an emergency call.
- **An end after that waits**, 200 ms after a failure and 1 s for a new conference, and so does the
  first list: Android listens to the conference only a moment after the merge, and would show it for
  ever. It does not wait if Android has asked for the end: then Android has the call.
- **10 s for the whole merge**, whether or not the request is answered. Android refuses to hang up
  until it is over. It took less than 3 s [M]; a shorter limit would end a slow merge that goes
  well.
- **A conference that is not wanted**, because nobody has joined it by the end of the merge or it
  comes later, is hung up. Its mode shows that it is no emergency call. Android does not know it,
  and the calls can still join it, so a refused hang-up is sent again every 0.5 s until the modem
  reports the end, the calls have moved to 3G or the radio service is lost. During an emergency call
  only the first one is sent.
- **Emergency calls:** none is merged, and one that begins ends the wait on both slots. **There is
  no merge with an operator for which Android ends all calls before it dials an emergency call**
  (`allow_hold_call_during_emergency_bool` is false or cannot be read): Android could not end them
  before the merge is over, and Telecom would then not dial at all.
- **The request names no call**, so there is no merge while the modem can have one that the service
  does not know: an emergency call, or any call that has ended here without news from the modem. The
  latter counts until the modem reports its end, gives its id to another call, moves its calls to 3G,
  starts anew or is switched off. A call that has failed for want of an id counts until the next one
  is dialled, or like the others if the connection to the radio service has ended since.
- **Participants:** the modem's list goes to Android without those who have left; rows that Android
  would take for one get different endpoints. A participant is removed by number alone, because the
  modem reuses the id of a call that has joined for the next call. Removal is therefore refused if the
  number is hidden or listed twice. After a removal, only a new list changes what Android shows.
- **A conference of the other side:** if the modem gives a call the mode of one, Android shows it as
  such, and does not go back. Never seen [?]. Such a call is not merged, and an emergency call stays
  as it is.

**Known limit:** if only one of two calls joins, Android's Dialer goes on taking the other one for
one that is being merged, and shows no card for it until the conference is held or ends. No event of
the service reaches that call. `ImsPhoneCallTracker.onCallMerged` would have to send
`EVENT_MERGE_COMPLETE` to it. Read in the source, not tried.

If a call that is being added to a conference ends meanwhile, the modem answers the request with
error 38, then reports result 1, cause 18, for this call; the conference goes on [M].

Not known [?]: what the modem reports if one of two calls ends while they are being merged into a new
conference, which the service hangs up if the refusal comes before a call has joined; what it reports
when the last participant leaves; how many can take part; what happens on a move to 3G, where the
conference ends for Android.

## Emergency calls

**The service carries them itself; Android dials on its ordinary path if that fails before the
network answers.** The overriding rule: nothing in this service may prevent, delay
beyond the limits below, hang up or hide an emergency call. This code has not been independently
reviewed yet; the code and every change to it need such a review. Never dial an emergency number for a
test. Emergency calls remain unverified until a laboratory or an operator has tested them.

Leaving them to Android's ordinary path would be worse. The radio service leaves every call over LTE
out of the list that it gives to that path, and Android removes a dialled call that is missing from
the list. If the modem takes LTE, the call would be shown as ended while it goes on, with no way to
hang up. Where only LTE is left, the ordinary path may have no network [?].

1. **Offer.** The manifest declares it. A slot without a SIM, or with a locked one, gets
   `createEmergencyOnlyMmTelFeature` and a `Slot` that connects like any other, but never registers.
   The feature is ready from its creation and stays ready, because Android offers emergency calls
   only to a ready one.
2. **Decision.** `shouldProcessCall` says "carry" for an emergency number whenever the radio service
   is connected, without regard to registration, VoLTE switch or SIM. A number that cannot be
   checked counts as one.
3. **Request.** If the profile's type is emergency: `emergencyDial` with Android's number,
   categories, URNs, routing and known intent. The vendor's library passes on number, category and
   routing only. If Android does not know the routing, the library lets the modem dial an ordinary
   call, unless its own list knows the number. Without a SIM that cannot succeed, so the service then
   asks for emergency routing. With a SIM it leaves the routing as it is, like Android's ordinary
   path: a number may be one for emergencies only without a SIM. An emergency number that Android
   dials as an ordinary call, because the operator does not list it, is dialled as such and protected
   as an emergency call. A profile marked as a test ends with `CODE_LOCAL_CALL_DECLINE`, never with a
   retry: the vendor's library drops the mark, on Android's ordinary path too, and would dial. The
   service cannot stop Android from taking that path by itself, so the test number mode is forbidden.
4. **Until the network answers**, every failure ends with `CODE_LOCAL_CALL_CS_RETRY_REQUIRED` and
   `EXTRA_CODE_CALL_RETRY_EMERGENCY` through `callSessionInitiatingFailed`, and Android dials on its
   ordinary path. Android forgets how to do so once it hears that the call has begun. So the id
   alone is not reported; Android shows "dialling" all the same. The network has answered with SIP
   180 or 2xx, or when the modem reports ringing or a connection; SIP 100 and 183 are only steps of
   the set-up.
5. **After that** the call is never dialled again. If the radio or its service ends then, the user
   must dial. `CODE_EMERGENCY_TEMP_FAILURE` is not used: with one SIM Android would repeat it without
   a limit. A call that the user has ended is never repeated.
6. **Priority.** It is dialled at any time, whatever the other calls do. While there is one, on
   whatever path, incoming calls are refused on both slots, also those of 2G and 3G: Android cannot
   dial again while another call rings. Once it has an id no timer of the service ends it, except the
   one after the user's own hang-up, and nothing hangs it up that the user has not ended.
7. **Callback mode.** The modem's start and end go to Android through `ImsEcbmImplBase`, Android's
   request to leave it goes to the modem. This is needed: the vendor sends both events to both radio
   connections, but Android 17 ignores them on its own. The request is answered with "left",
   also if the radio service refuses it or does not answer, because Android dials an ordinary call
   only after that; the radio service refuses it if the modem is not in that mode. If the connection
   ends before the answer, Android hears nothing, and asks again only when its own timer ends, after
   5 minutes by default.

### Calls that Android cannot see

The vendor's library notes each dial request of this service until the modem gives the call an end,
refuses it, or moves it to 3G. While such a note or a call over LTE exists, it leaves **every** call
out of the list for Android's ordinary path. Android then drops the call that it has just dialled
there, while the modem goes on with it. So a silence of the modem, after which Android dials again,
would hide that second call, and the same goes for a reset without a reported end.

In just this state the library reports the call's events to this service. So an unknown id is shown
to Android as a call that is already going on (`EXTRA_IS_UNKNOWN_CALL`), and also a ringing or a
connection without an id after an unanswered emergency call. The user sees it and can end it;
nothing else ends it.

- **Number:** that of the unanswered emergency call. Android then joins the call with the one that
  it has dialled. While another emergency call goes on, on either slot, it is left empty, or
  Android would join it with that one. The number is marked as public: Telecom drops any other, and does not count the call
  as an emergency call.
- **Slot:** one with a phone account, because Android drops a call of any other without a word. That
  is each slot with a SIM, or slot 0 if there is none.
- **Until Telecom counts it**, the call is shown again after 1, 2, 4 and then every 4 s. While its
  accounts change, Android hangs up what it is shown; so a hang-up of an emergency
  call within 1 s of showing is not taken for the user's.
- A call that is certainly not an emergency call is shown too, and ends like any other.

**Whose id is it?** The modem gives a free id to the next call. After a reset, or an end that is
held back, the id of a call that Android still shows can belong to a later emergency call on the
ordinary path. The user's hang-up then only ends the old call in Android, and no request goes to the
modem, if there can be such a call: if Android has asked about one since the network last answered a
call of this service, or if one has failed without an id since the modem started. This also holds for
a hidden call that is shown for the unanswered one. If the modem still has the old call, it goes on
unseen; that is better than to hang up the later one.

### Limits

A refusal, the loss of the radio service or the radio switched off counts at once; no answer to the
request after 5 s; no id after 10 s. Then Android dials on its ordinary path. If that fails too,
Android can come back to the service. All this is the same in every state: registered or not, VoLTE
switched off, roaming, no or a locked SIM, Wi-Fi calling (over the mobile network then). Android asks
the service first, unless the operator forbids it or TTY prevents it.

**Not every failure leads to the ordinary path.** It does if the service's process is away, or fails
in `shouldProcessCall`. If it ends after that and before the session starts, also while Android waits
for a hold, or if Android cannot create the session, the call ends with an error and Android does
not dial again. The user has to.

The states that differ:

| State | What happens |
|---|---|
| Airplane mode, radio off | Android first switches the radio on. If it stays off, Android shows an error |
| Only LTE or 5G there | Voice over 5G is the modem's choice. The ordinary path may have no network [?] |
| Only 2G or 3G there | Whether the modem dials there for the IMS side or refuses is not known [?]; the ordinary path is made for it |
| Radio service away, or its connection starting anew | Ordinary path at once, which needs the same radio service |
| An ordinary call of this service is active | Android holds that call first, or ends it: at most 1 s for each |
| It is being dialled, or rings, or there are two | Telecom ends or refuses one first: at most 3 s here, because Telecom gives the emergency call up after 5 s. If one still rings, or both still exist, the ordinary path at once |
| The other slot has a call | If the modem allows calls on both slots at once, Android ends that call first, and waits 5 s at most; it ends within 1 s here. Else nobody ends it, and what the modem does is not known [?] |
| Two calls are being merged | Android refuses to end them until the merge is over, and asks this service only after it has tried. On the same slot, the ordinary path at once, beside both calls. From the other slot, if the modem allows calls on both at once, Android waits the full 5 s, also if the merge ends meanwhile |
| Another emergency call is dialled | Telecom refuses the second one |
| Another emergency call is active | Android holds the first, and ends it if that fails: at most 3 s for the hold and 1 s for the end |

**The network named `emergency`.** The modem asks for it like for `ims`. A slot without a SIM has no
name that Android could look up: a request that names subscription -1 is served by no slot. Without a
name it goes to the slot of the voice call, so the name is left out.

**A working connection is not given up during an emergency call.** Connecting is harmless: the
registration stays, no network is reset, and the radio service only repeats its open request for
`ims` [M]. But it does not repeat one for `emergency`, so one that comes between two connections is
lost. So a fault during an emergency call only drops the event.

**An emergency call goes on when the SIM changes or the phone app ends.** Android removes the
feature, shows the call as lost, and may ask to hang up with the same reason as for the user.

- The old `Slot` keeps callbacks and networks until the call ends. The next one connects after that;
  another emergency call takes the ordinary path meanwhile.
- Android's request to hang up is not passed on once the feature is removed.
- The next feature shows the call to Android again as one that is already going on, as described
  above, so that the user sees it and can end it.
- Android cannot dial it again then, not even if the network has not answered.

### What remains

| Point | State |
|---|---|
| The modem has the request, but gives no id for 10 s | Android dials again, and there can be two calls. An ordinary call gets its id at once [M]. A shorter limit means more double calls, a longer one a silent phone |
| Whether and how a call after such a silence is reported to the service | Read in the library, never seen [?]. If it is not reported, Android does not show it |
| The number of an unanswered emergency call is kept until the network answers the next call of this service | An ordinary call that is hidden later is shown with that number, and counts as an emergency call until it ends. The user can end it. The modem's own number would keep Android from joining a late emergency call with the one it has dialled |
| An emergency call is dialled during a merge | It can wait for 5 s, or take the ordinary path while two calls and perhaps a half-made conference are still in the modem, see the table above. The service cannot prevent it, because Android does not ask it before. A merge takes less than 3 s [M], and 10 s at most |
| The modem has given an id, and nothing follows | No limit. The modem has its own timers, but whether they work without help is not known [?]. A second call could disturb the first. The user can hang up |
| The modem's question about redialling (`imsRedialEmergencyIndication`, event 36) | Its meaning is unknown, and so is whether the modem waits for an answer [?]. Logged |
| The routing of a number is not known to Android, with a SIM | The modem has to know the number itself [?]; the same on Android's ordinary path |
| A number that only the network knows as one for emergencies | The network refuses the call with SIP 380. It ends as refused, and nobody dials again [?] |
| Only 2G or 3G, or no SIM | Whether the modem accepts the request is not known [?]. A slot without a SIM is not tested with a modem |
| Reset of the modem without a SIM | The radio state is not known to the service. If the radio service goes on, a call that had begun looks connected until the user hangs up |
| Process of this service ends | Android shows an end and does not dial again. Callbacks and networks are gone; what the modem does with the call is not known [?] |
| Subscription changes | Android may drop the network that names the old one [?] |
| Move to 3G before the network answers | An end is held back for 5 s, because it can be a move. After that the ordinary path |
| Test emergency number mode | The vendor's library drops the mark, also on Android's ordinary path: it would be a real call |
| Caller location | Whether the vendor's software sends it to the emergency service is not known [?] |

### What has been verified

Emergency calls have not been verified on a phone or in a network. The basis for each part:

| Part | Known from |
|---|---|
| What this service does in each state, and its time limits | Tests on the PC, against a simulated radio |
| What Android does with it | Its source, not tested |
| What the radio service does | Disassembly of its library, and observation of ordinary calls |
| What the modem and the network do | Not known. Only a laboratory or an operator can tell |

## Tests

The whole service runs against a simulated radio *below* `Radio`, so that parcels, codes and
acknowledgements are tested too, with Android's own `ImsService`, `MmTelFeature` and `ImsCall` above
it, and in virtual time. All numbers are invented. Android's side is read in its source, not tested:
airplane mode, the choice of the slot, and what Telecom does with other calls.

`RandomOrderTest` simulates many phones with two slots, on which the modem, Android and the user act
in random order at random times, with fixed seeds. No emergency call is hung up unless the user ends it, none disappears
from Android while it goes on, none is dialled again once the network has answered; and in the end
no call, timer or wake lock is left. No emergency call is merged, Android waits for no merge for
ever, and no conference goes on that Android has never known. It assumes that the modem gives ids in
the order of the requests, none for an earlier call once it has answered the next request, and that
it has one emergency call at most. Its radio service hides calls as described above.

## Where to read in Android

Statements about Android are those of Android 17. When it changes, compare these classes again:

- `frameworks/opt/telephony`: `ImsResolver`, `ImsServiceController`, `ImsPhoneCallTracker`,
  `ImsPhone`, `GsmCdmaPhone`, `GsmCdmaCallTracker`, `PhoneSwitcher`, `DataNetworkController`
- `frameworks/base/telephony/java/android/telephony/ims`: `ImsService`, `feature/MmTelFeature`,
  `stub/ImsCallSessionImplBase`; `frameworks/opt/net/ims`: `ImsManager`, `ImsCall`
- `packages/services/Telephony`: `TelephonyConnectionService`, `PhoneInterfaceManager`,
  `ImsConference`, `ImsConferenceController`
- `packages/services/Telecomm`: `CallsManager`, `callsequencing/CallSequencingController`
- `packages/apps/Dialer`: `DialerCall`, `CallCardPresenter`
- `packages/modules/CrashRecovery`: `RescueParty`; `frameworks/base/services`: `ActiveServices`
