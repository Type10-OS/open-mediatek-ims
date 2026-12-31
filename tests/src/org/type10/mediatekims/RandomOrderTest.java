// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import static org.type10.mediatekims.FakePhone.LTE;
import static org.type10.mediatekims.FakePhone.SUB_ID;

import android.os.Clock;
import android.os.IBinder;
import android.os.PowerManager;
import android.telephony.TelephonyCallback.RadioPowerStateListener;
import android.telephony.TelephonyManager;
import android.telephony.ims.ImsCallProfile;
import android.telephony.ims.ImsReasonInfo;
import android.telephony.ims.aidl.IImsMmTelFeature;
import android.telephony.ims.aidl.ISrvccStartedCallback;
import android.util.Log;

import com.android.ims.ImsException;

import org.type10.mediatekims.FakePhone.Call;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;

/**
 * Two slots, whose modems, Android and the user do anything at any time. Above all, no emergency
 * call is hung up unless the user ends it, none disappears from Android while it goes on, and none
 * is dialled again once the network has answered. The same seeds in every run.
 */
final class RandomOrderTest extends TestCase {
    private static final int RUNS = 2000;

    void testRandomOrders() throws Exception {
        for (int seed = 0; seed < RUNS; seed++) check(seed);
    }

    /** One phone, from its start until every call has ended. */
    static void check(long seed) throws Exception {
        Run run = new Run(seed);
        try {
            run.play();
            run.finish();
        } catch (Exception | AssertionError e) {
            throw new AssertionError("seed " + seed + ", steps " + run.mTrace, e);
        }
        noPrivateData(Log.LINES);
        Log.LINES.clear();
    }

    /** A call in the modem. */
    private static final class ModemCall {
        final boolean mEmergency;
        final boolean mIncoming;
        /** Dialled by the service or over LTE. Else it belongs to Android's ordinary path. */
        boolean mOurs;
        /** The radio service has it in its own list: only the service hears of it. */
        boolean mHidden;
        /** The service has heard of it, after the request. */
        boolean mTold;
        /** As Android shows it, if it is ours and has been shown. */
        Call mShown;
        /** The network has answered. */
        boolean mBegun;
        boolean mActive;
        boolean mRinging;
        /** There was an emergency call when it came. */
        boolean mUnwanted;
        boolean mEndedByUser;
        /** Android has dialled an emergency call again, for want of an answer in time. */
        boolean mLeft;
        /** A conference of two others. */
        boolean mHost;
        /** The modem has taken the request to hang up, and does not carry it out. */
        boolean mHangUpLost;
        /** It is to join the conference. */
        boolean mJoins;

        ModemCall(boolean emergency, boolean incoming, boolean ours, Call shown) {
            mEmergency = emergency;
            mIncoming = incoming;
            mOurs = ours;
            mShown = shown;
        }

        int mode() {
            return mHost ? 22 : mOurs ? 20 : 0;
        }

        boolean isShown() {
            return mShown != null && !mShown.isOver();
        }

        boolean isReported() {
            return mHidden || mOurs;
        }

        /** Android has to show it, and only the service can tell it. */
        boolean isToBeShown() {
            return mEmergency && isReported() && !mEndedByUser && mTold
                    && (mBegun || mLeft || !mOurs);
        }
    }

    private static final class Modem {
        final int mSlot;
        final FakePhone mPhone;
        FakeRadio mRadio;
        /** That of the other slot. */
        Modem mOther;
        /** What Android shows since a reset under the id that a call has now. */
        final Map<ModemCall, Call> mKept = new HashMap<>();
        private final Map<Integer, Call> mKeptIds = new HashMap<>();
        /** The service's side of those of its calls that are shown while they go on. */
        final Set<IBinder> mSessions = new HashSet<>();
        final Map<Integer, ModemCall> mCalls = new TreeMap<>();
        /** Dialled, without an id so far. */
        final List<ModemCall> mUnnamed = new ArrayList<>();
        /** The radio service counts a call that has no id yet, and hides all others. */
        boolean mWaits;
        /** How many requests have been dealt with. */
        int mSeen;

        Modem(int slot, FakePhone phone, FakeRadio radio) {
            mSlot = slot;
            mPhone = phone;
            mRadio = radio;
        }

        void clear() {
            mCalls.forEach((id, call) -> {
                if (call.isShown()) mKeptIds.put(id, call.mShown);
            });
            mCalls.clear();
            mUnnamed.clear();
        }

        List<ModemCall> all() {
            List<ModemCall> all = new ArrayList<>(mCalls.values());
            all.addAll(mUnnamed);
            return all;
        }

        private int freeId() {
            int id = 1;
            while (mCalls.containsKey(id)) id++;
            return id;
        }

        int add(ModemCall call) {
            int id = freeId();
            call.mHidden = mWaits || call.mIncoming && call.mOurs
                    || mCalls.values().stream().anyMatch(each -> each.mHidden);
            mCalls.put(id, call);
            mKept.put(call, mKeptIds.get(id));
            return id;
        }

        void event(int id, int event, int cause) throws Exception {
            ModemCall call = mCalls.get(id);
            if (mRadio.hasVoiceClient() && call.isReported()) {
                mRadio.status(id, event, 0, call.mode(), cause);
                tell(call);
            }
        }

        /** Finds out how Android shows the call, if it did not do so before. */
        private void tell(ModemCall call) {
            if (!isHeard()) return;
            boolean first = !call.mTold;
            call.mTold = true;
            if (call.mIncoming || !first && call.isShown()) return;
            Clock.run(0);
            find(call);
            // The service has kept an emergency call over a reset, and takes this one for it.
            Call kept = latest(mKept.get(call));
            if (!call.isShown() && kept != null && !kept.isOver()) call.mShown = kept;
        }

        /** Android can have forgotten a call and found it again. */
        Call latest(Call shown) {
            Call latest = shown;
            for (Call later : mPhone.calls) {
                if (shown != null && later.session == shown.session) latest = later;
            }
            return latest;
        }

        void find(ModemCall call) {
            for (Call shown : mPhone.calls) {
                if (shown.events.contains("found") && !shown.isOver()
                        && !mOther.mSessions.contains(shown.session)
                        && mSessions.add(shown.session)) {
                    call.mShown = shown;
                }
            }
        }

        /** Not in the moment in which the service connects anew after a fault. */
        private boolean isHeard() {
            Slot slot = OpenMediatekImsService.sSlots.get(mSlot);
            if (slot.mayCallEmergency()) return true;
            StringWriter text = new StringWriter();
            // An earlier object of the slot can have the connection.
            slot.dump(new PrintWriter(text, true));
            return text.toString().contains("connected: true");
        }

        /** The id follows the answer to the request, and none comes for an earlier call then. */
        void keepLastUnnamed() {
            if (!mUnnamed.isEmpty()) mUnnamed.subList(0, mUnnamed.size() - 1).clear();
        }

        /** In the order of the requests: a call dialled before this one gets none any more. */
        void giveId(ModemCall call) throws Exception {
            mUnnamed.subList(0, mUnnamed.indexOf(call) + 1).clear();
            int id = add(call);
            mWaits = false;
            // This event tells no mode.
            if (mRadio.hasVoiceClient() && call.mHidden) {
                mRadio.assigned(id);
                tell(call);
            }
        }

        void activate(int id) throws Exception {
            ModemCall call = mCalls.get(id);
            call.mActive = true;
            call.mBegun = true;
            event(id, 132, 0);
            event(id, 6, 0);
        }

        void end(int id) throws Exception {
            event(id, 133, 16);
            if (mCalls.remove(id).mHost) mCalls.values().forEach(call -> call.mJoins = false);
        }

        /** The modem has one conference at most, and joins to it what it has beside that. */
        void merge() throws Exception {
            List<ModemCall> others = mCalls.values().stream()
                    .filter(call -> call.mOurs && call.mActive && !call.mHost).toList();
            if (mCalls.values().stream().noneMatch(call -> call.mHost)) {
                if (others.size() < 2) return;
                ModemCall host = new ModemCall(false, true, true, null);
                host.mHost = host.mRinging = host.mActive = host.mBegun = true;
                event(add(host), 130, 0);
            }
            for (int id : List.copyOf(mCalls.keySet())) {
                if (!others.contains(mCalls.get(id))) continue;
                mCalls.get(id).mJoins = true;
                event(id, 131, 0);
            }
        }
    }

    private interface Step {
        void take(Modem modem, IImsMmTelFeature feature) throws Exception;
    }

    private static final class Run {
        final List<String> mTrace = new ArrayList<>();
        private final Random mRandom;
        private final FakePhone mPhone;
        private final List<Modem> mModems;
        /** The modem leaves some requests without a reaction. */
        private boolean mSilent;
        /** Emergency calls that Android has dialled on its ordinary path. */
        private int mOrdinaryDials;
        private Modem mLastEmergency;
        /** The service has connected anew, or has been replaced. */
        private boolean mStartsAnew;

        private final List<Step> mSteps = List.of(this::dial, this::dial, this::dialEmergency,
                this::dialEmergency, this::giveId, this::progress, this::progress, this::end,
                this::end, this::incoming, this::userEnds, this::userHolds, this::userAnswers,
                this::network, this::startMove, this::finishMove, this::switchVolte,
                this::registration, this::power, this::radioDies, this::reset, this::fault,
                this::changeSim, this::restartPhone, this::codec, this::slowAnswers,
                this::callbackMode, this::endHeldNetworks, this::refuseHangUps,
                this::twoCalls, this::userMerges, this::participants);

        Run(long seed) throws Exception {
            mRandom = new Random(seed);
            mSilent = mRandom.nextBoolean();
            FakePhone.reset();
            mPhone = new FakePhone().start();
            FakeRadio second = mRandom.nextBoolean() ? mPhone.insertSecondSim() : new FakeRadio();
            if (!second.hasVoiceClient()) second.publish(2);
            Modem first = new Modem(0, mPhone, mPhone.radio);
            first.mOther = new Modem(1, mPhone, second);
            first.mOther.mOther = first;
            mModems = List.of(first, first.mOther);
            pass(1);
        }

        private boolean oneIn(int number) {
            return mRandom.nextInt(number) == 0;
        }

        private <T> T any(Collection<T> all, Predicate<T> which) {
            List<T> found = all.stream().filter(which).toList();
            return found.isEmpty() ? null : found.get(mRandom.nextInt(found.size()));
        }

        private Integer anyId(Modem modem, Predicate<ModemCall> which) {
            return any(modem.mCalls.keySet(), id -> which.test(modem.mCalls.get(id)));
        }

        private Call anyShown() {
            return any(mPhone.calls, call -> !call.isOver());
        }

        private IImsMmTelFeature feature(Modem modem) {
            return modem.mSlot == 0 ? mPhone.feature : mPhone.secondSlot;
        }

        void play() throws Exception {
            if (oneIn(4)) {
                Modem modem = mModems.get(0);
                twoCalls(modem, feature(modem));
                userMerges(modem, feature(modem));
            }
            for (int i = 5 + mRandom.nextInt(40); i > 0; i--) {
                int step = mRandom.nextInt(mSteps.size());
                Modem modem = mModems.get(mRandom.nextInt(3) / 2);
                mTrace.add(step + (modem.mSlot == 0 ? "@" : "b@") + (Clock.now - 100_000));
                // Requests of the modem without anyone to receive them are not sent.
                if (modem.mRadio.hasVoiceClient()) {
                    mSteps.get(step).take(modem, feature(modem));
                }
                if (oneIn(4)) continue;
                pass(oneIn(5) ? mRandom.nextInt(12_000) : mRandom.nextInt(50));
            }
        }

        private static boolean isEmergency(Call call) {
            return call.number.equals(TelephonyManager.EMERGENCY);
        }

        /** Of what Android knows. */
        private boolean isInEmergencyCall() {
            return mPhone.calls.stream().anyMatch(call -> isEmergency(call) && !call.isOver()
                            && !call.hidden)
                    || mModems.stream().flatMap(modem -> modem.all().stream())
                            .anyMatch(call -> call.mEmergency && !call.isReported());
        }

        /** Lets time pass, while the modems do what they are asked for. */
        private void pass(int time) throws Exception {
            for (int left = time; left >= 0; left -= 100) {
                Clock.run(Math.min(left, 100));
                settle();
            }
            check();
        }

        private void settle() throws Exception {
            for (int i = 0; i < 4; i++) {
                for (Modem modem : mModems) {
                    follow(modem);
                    react(modem);
                }
                dialOrdinary();
                mPhone.telecom.emergency = isInEmergencyCall();
                Clock.run(1);
            }
        }

        private void react(Modem modem) throws Exception {
            if (oneIn(8)) join(modem);
            while (modem.mSeen < modem.mRadio.requests.size()) {
                String[] request = modem.mRadio.requests.get(modem.mSeen++).split(" ");
                boolean ignored = mSilent && oneIn(3)
                        || request[request.length - 1].equals("refused");
                switch (request[0]) {
                    case "hangup" -> hangUp(modem, Integer.parseInt(request[1]), ignored);
                    case "control" -> {
                        int id = Integer.parseInt(request[1]);
                        ModemCall call = modem.mCalls.get(id);
                        if (call == null || !call.mActive || ignored) break;
                        // The modem reports a resumed call twice.
                        for (int i = mRandom.nextInt(2); i >= 0; i--) {
                            modem.event(id, Integer.parseInt(request[2]), 0);
                        }
                    }
                    case "answer" -> {
                        Integer id = anyId(modem, call -> call.mRinging && !call.mActive);
                        if (id != null) modem.activate(id);
                    }
                    case "merge" -> {
                        if (!ignored) modem.merge();
                    }
                    case "allow" -> notice(modem, request[1].equals("1"),
                            Integer.parseInt(request[2]));
                    default -> { }
                }
            }
        }

        private void hangUp(Modem modem, int id, boolean ignored) throws Exception {
            ModemCall call = modem.mCalls.get(id);
            if (call == null) return;
            if (call.mEmergency && !call.mEndedByUser) {
                throw new AssertionError("EMERGENCY CALL HUNG UP");
            }
            // An ordinary call of 3G may have the late id of one of ours.
            if (!call.isReported()) return;
            if (!ignored) modem.end(id);
            else if (!modem.mRadio.refusesHangUp) call.mHangUpLost = true;
        }

        private void notice(Modem modem, boolean allowed, int id) throws Exception {
            ModemCall call = modem.mCalls.get(id);
            if (call == null || !call.mIncoming || call.mRinging) return;
            if (allowed) {
                if (call.mUnwanted && mPhone.telecom.emergency) {
                    throw new AssertionError("CALL ALLOWED TO RING");
                }
                call.mRinging = true;
                modem.event(id, 0, 0);
            } else {
                modem.mCalls.remove(id);
            }
        }

        /** Android's ordinary path. */
        private void dialOrdinary() throws Exception {
            for (; mOrdinaryDials < mPhone.ordinaryEmergencyDials; mOrdinaryDials++) {
                for (ModemCall call : mLastEmergency.all()) {
                    if (!call.mEmergency || !call.mOurs || call.mEndedByUser || call.mLeft) {
                        continue;
                    }
                    if (call.mBegun) throw new AssertionError("EMERGENCY CALL DIALLED TWICE");
                    call.mLeft = true;
                }
                ModemCall call = new ModemCall(true, false, false, null);
                mLastEmergency.giveId(call);
                Clock.run(1);
                for (int id : List.copyOf(mLastEmergency.mCalls.keySet())) {
                    if (mLastEmergency.mCalls.get(id) == call) mLastEmergency.activate(id);
                }
            }
            same(false, FakePhone.sDialledTwice);
        }

        /** What Android shows of the emergency calls that go on. */
        private void check() {
            for (Modem modem : mModems) {
                for (ModemCall call : modem.all()) {
                    if (call.isToBeShown() && !call.isShown()) {
                        throw new AssertionError("EMERGENCY CALL HIDDEN");
                    }
                }
            }
        }

        /** Finds what Android shows now. */
        private void follow(Modem modem) {
            for (ModemCall call : modem.all()) {
                if (!call.mEmergency || !call.isReported()) continue;
                call.mShown = modem.latest(call.mShown);
                // Android did not take it at once.
                if (call.isToBeShown() && !call.isShown()) modem.find(call);
                if (call.mShown == null) continue;
                // It had no id in time, and Android has told the user.
                if (!call.mBegun && call.mShown.isOver() && !call.mShown.events.contains("lost")) {
                    call.mLeft = true;
                }
            }
        }

        // Steps.

        private void dialled(Modem modem, String request, Call shown, int before)
                throws Exception {
            if (Collections.frequency(modem.mRadio.requests, request) == before) return;
            // Before a new call can get the id of one that has ended.
            react(modem);
            boolean emergency = isEmergency(shown);
            ModemCall call = new ModemCall(emergency, false, true, shown);
            // The modem has one emergency call at most.
            if (emergency) modem.mUnnamed.removeIf(earlier -> earlier.mEmergency);
            modem.mUnnamed.add(call);
            modem.mWaits = true;
            if (!modem.mRadio.slow.contains("dial")) modem.keepLastUnnamed();
            if (!oneIn(4)) modem.giveId(call);
        }

        private void dial(Modem modem, IImsMmTelFeature feature) throws Exception {
            dialOrdinary();
            // Android refuses it.
            if (isInEmergencyCall()) return;
            int before = Collections.frequency(modem.mRadio.requests, "dial");
            Call shown = mPhone.dial(feature, NUMBER, new ImsCallProfile(
                    ImsCallProfile.SERVICE_TYPE_NORMAL, ImsCallProfile.CALL_TYPE_VOICE));
            dialled(modem, "dial", shown, before);
        }

        private void dialEmergency(Modem modem, IImsMmTelFeature feature) throws Exception {
            dialOrdinary();
            if (isInEmergencyCall()) return;
            // What came during an earlier one can have been allowed after its end.
            for (Modem each : mModems) each.all().forEach(call -> call.mUnwanted = false);
            // Android holds or ends some of the others first.
            if (oneIn(2)) {
                userEnds(modem, feature);
                pass(mRandom.nextInt(1500));
            }
            mLastEmergency = modem;
            int before = Collections.frequency(modem.mRadio.requests, "emergency dial");
            if (oneIn(6)) modem.mRadio.nextError = 2;
            Call shown = mPhone.dialEmergency(feature);
            modem.mRadio.nextError = 0;
            if (shown != null) modem.mSessions.add(shown.session);
            if (shown != null && !shown.isOver()) {
                dialled(modem, "emergency dial", shown, before);
            }
            settle();
        }

        private void giveId(Modem modem, IImsMmTelFeature feature) throws Exception {
            react(modem);
            ModemCall call = any(modem.mUnnamed, each -> true);
            if (call != null) modem.giveId(call);
        }

        private void progress(Modem modem, IImsMmTelFeature feature) throws Exception {
            Integer id = anyId(modem, call -> call.mOurs && !call.mIncoming && !call.mActive);
            if (id == null) return;
            switch (mRandom.nextInt(4)) {
                case 0 -> modem.mRadio.sip(id, 183);
                case 1 -> {
                    modem.mCalls.get(id).mBegun = true;
                    modem.mRadio.sip(id, 180);
                }
                case 2 -> {
                    modem.mCalls.get(id).mBegun = true;
                    modem.event(id, 2, 0);
                }
                default -> modem.activate(id);
            }
        }

        private void end(Modem modem, IImsMmTelFeature feature) throws Exception {
            Integer id = anyId(modem, call -> true);
            if (id != null) modem.end(id);
        }

        private void incoming(Modem modem, IImsMmTelFeature feature) throws Exception {
            ModemCall call = new ModemCall(false, true, !oneIn(4), null);
            call.mUnwanted = mPhone.telecom.emergency;
            modem.mRadio.incoming(modem.add(call), mRandom.nextInt(1000), call.mode());
        }

        private void userEnds(Modem modem, IImsMmTelFeature feature) throws Exception {
            Call shown = anyShown();
            // Android refuses it during a merge.
            if (shown == null || shown.call.isCallSessionMergePending()) return;
            for (Modem each : mModems) {
                follow(each);
                for (ModemCall call : each.all()) {
                    if (call.mShown == shown) call.mEndedByUser = true;
                }
            }
            shown.ending = true;
            shown.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
        }

        private void userHolds(Modem modem, IImsMmTelFeature feature) throws Exception {
            Call shown = anyShown();
            if (shown == null) return;
            try {
                if (mRandom.nextBoolean()) shown.call.hold();
                else shown.call.resume();
            } catch (ImsException e) {
                // Android has such a request open, or the call is not connected.
            }
        }

        /** One is heard, the other one held: this rarely comes about by itself. */
        private void twoCalls(Modem modem, IImsMmTelFeature feature) throws Exception {
            for (int i = 0; i < 2; i++) {
                userHoldsAll();
                dial(modem, feature);
                Integer id = anyId(modem, call -> call.mOurs && !call.mActive && !call.mIncoming);
                if (id == null) return;
                modem.activate(id);
                settle();
            }
        }

        private void userHoldsAll() throws Exception {
            for (Call shown : List.copyOf(mPhone.calls)) {
                if (shown.isOver() || !shown.isAnswered() || shown.call.isOnHold()) continue;
                try {
                    shown.call.hold();
                } catch (ImsException e) {
                    // As in userHolds.
                }
            }
            settle();
        }

        /** One call is heard, the other one held. */
        private void userMerges(Modem modem, IImsMmTelFeature feature) throws Exception {
            settle();
            Predicate<Call> free = call -> call.feature == feature && call.isAnswered()
                    && !call.isOver() && !call.ending && !call.call.isCallSessionMergePending()
                    && !isEmergency(call);
            Call heard = any(mPhone.calls, free.and(call -> !call.call.isOnHold()));
            Call held = any(mPhone.calls, free.and(call -> call.call.isOnHold()));
            if (heard == null || held == null) return;
            int before = Collections.frequency(modem.mRadio.requests, "merge");
            boolean emergency = modem.all().stream()
                    .anyMatch(call -> call.mEmergency && call.isReported());
            if (oneIn(6)) modem.mRadio.nextError = 2;
            try {
                heard.call.merge(held.call);
            } catch (ImsException e) {
                // A request to hold or resume one of them is open.
            }
            Clock.run(1);
            modem.mRadio.nextError = 0;
            if (emergency && Collections.frequency(modem.mRadio.requests, "merge") > before) {
                throw new AssertionError("EMERGENCY CALL MERGED");
            }
        }

        private void join(Modem modem) throws Exception {
            Integer id = anyId(modem, call -> call.mJoins);
            Integer host = anyId(modem, call -> call.mHost);
            if (id == null || host == null || !modem.mRadio.hasVoiceClient()) return;
            modem.mCalls.get(id).mJoins = false;
            boolean joins = !oneIn(4), endsFirst = mRandom.nextBoolean();
            if (joins && endsFirst) modem.end(id);
            modem.mRadio.result(host, id, joins ? 0 : 1);
            if (joins && !endsFirst) modem.end(id);
        }

        private void participants(Modem modem, IImsMmTelFeature feature) throws Exception {
            modem.mRadio.participants(NUMBER, mRandom.nextBoolean() ? NUMBER : "");
        }

        private void userAnswers(Modem modem, IImsMmTelFeature feature) throws Exception {
            Call shown = anyShown();
            if (shown != null && shown.last().equals("ringing")) {
                shown.call.accept(ImsCallProfile.CALL_TYPE_VOICE);
            }
        }

        private void network(Modem modem, IImsMmTelFeature feature) throws Exception {
            modem.mRadio.network(mRandom.nextInt(2), mRandom.nextInt(4));
        }

        private void startMove(Modem modem, IImsMmTelFeature feature) throws Exception {
            feature.notifySrvccStarted(new ISrvccStartedCallback.Default());
        }

        private void finishMove(Modem modem, IImsMmTelFeature feature) throws Exception {
            // An end just after a merge is reported late, also if it has come before the move.
            pass(mPhone.calls.stream().anyMatch(call -> call.events.contains("conference")
                    || call.events.contains("not merged")) ? 1000 : 1);
            int result = mRandom.nextInt(4);
            if (result == 0) {
                feature.notifySrvccFailed();
            } else if (result == 1) {
                feature.notifySrvccCanceled();
            } else {
                // One that has ended during a merge is reported late, and no longer counts as merging.
                boolean merging = mPhone.calls.stream()
                        .anyMatch(call -> call.call.isCallSessionMergePending());
                for (Call call : mPhone.calls) {
                    if (merging && !call.isOver()) call.endsTwice = true;
                }
                feature.notifySrvccCompleted();
                Clock.run(1);
                // The radio service forgets what it has counted.
                modem.mWaits = false;
                // The calls are now Android's, except one that it knows through the other slot.
                for (ModemCall call : modem.all()) {
                    if (call.mShown == null || call.mShown.isOver()
                            || call.mShown.feature == feature) {
                        call.mOurs = false;
                        call.mHidden = false;
                    }
                }
                for (Call call : mPhone.calls) {
                    if (call.feature == feature && !call.isOver() && !isOnOtherSlot(modem, call)) {
                        call.events.add("ended moved");
                    }
                }
            }
        }

        /** It is only shown through this one. */
        private boolean isOnOtherSlot(Modem modem, Call call) {
            return modem.mOther.mSessions.contains(call.session);
        }

        private void switchVolte(Modem modem, IImsMmTelFeature feature) throws Exception {
            FakePhone.switchVoice(feature, !oneIn(3), LTE);
        }

        private void registration(Modem modem, IImsMmTelFeature feature) throws Exception {
            modem.mRadio.registration(oneIn(4) ? 0 : 1);
        }

        private void power(Modem modem, IImsMmTelFeature feature) throws Exception {
            RadioPowerStateListener power =
                    mPhone.telephony.createForSubscriptionId(SUB_ID + modem.mSlot).power;
            if (power == null || !oneIn(3)) return;
            pass(1);
            modem.clear();
            power.onRadioPowerStateChanged(TelephonyManager.RADIO_POWER_OFF);
            Clock.run(1);
            power.onRadioPowerStateChanged(TelephonyManager.RADIO_POWER_ON);
        }

        private void radioDies(Modem modem, IImsMmTelFeature feature) throws Exception {
            if (!oneIn(4)) return;
            pass(1);
            FakeRadio old = modem.mRadio, next = new FakeRadio();
            boolean late = mRandom.nextBoolean();
            if (!late) next.publish(modem.mSlot + 1);
            modem.clear();
            modem.mWaits = false;
            old.die();
            if (late) {
                pass(mRandom.nextInt(3000));
                next.publish(modem.mSlot + 1);
            }
            modem.clear();
            modem.mRadio = next;
            modem.mSeen = 0;
        }

        private void reset(Modem modem, IImsMmTelFeature feature) throws Exception {
            if (!oneIn(4)) return;
            pass(1);
            modem.clear();
            // Whether the radio service forgets its call then is not known.
            if (mRandom.nextBoolean()) modem.mWaits = false;
            modem.mRadio.reset();
        }

        private void fault(Modem modem, IImsMmTelFeature feature) throws Exception {
            mStartsAnew = true;
            mPhone.connectivity.fault = NUMBER;
            modem.mRadio.networkWanted(5, 1, "emergency");
            Clock.run(1);
            mPhone.connectivity.fault = null;
        }

        private void changeSim(Modem modem, IImsMmTelFeature feature) throws Exception {
            if (!oneIn(3)) return;
            mStartsAnew = true;
            mPhone.changeSim(modem.mSlot, !oneIn(3));
        }

        private void restartPhone(Modem modem, IImsMmTelFeature feature) throws Exception {
            if (!oneIn(3)) return;
            mStartsAnew = true;
            mPhone.restart();
        }

        private void codec(Modem modem, IImsMmTelFeature feature) throws Exception {
            modem.mRadio.codec(6 + mRandom.nextInt(30));
        }

        private void slowAnswers(Modem modem, IImsMmTelFeature feature) throws Exception {
            String name = List.of("dial", "control", "allow", "merge").get(mRandom.nextInt(4));
            if (!modem.mRadio.slow.remove(name)) modem.mRadio.slow.add(name);
            try {
                modem.mRadio.answer();
                modem.keepLastUnnamed();
            } catch (NoSuchElementException e) {
                // No request is open.
            }
        }

        private void callbackMode(Modem modem, IImsMmTelFeature feature) throws Exception {
            modem.mRadio.callbackMode(mRandom.nextBoolean());
            if (oneIn(2)) feature.getEcbmInterface().exitEmergencyCallbackMode();
        }

        private void endHeldNetworks(Modem modem, IImsMmTelFeature feature) throws Exception {
            modem.mRadio.networkWanted(5, mRandom.nextInt(2), "emergency");
        }

        private void refuseHangUps(Modem modem, IImsMmTelFeature feature) {
            modem.mRadio.refusesHangUp = !modem.mRadio.refusesHangUp;
        }

        /** Every call ends, and the phone is as it was. */
        void finish() throws Exception {
            mTrace.add("end@" + (Clock.now - 100_000));
            mSilent = false;
            for (Modem modem : mModems) {
                modem.mRadio.slow.clear();
                modem.mRadio.refusesHangUp = false;
            }
            pass(12_000);
            for (Modem modem : mModems) checkConferences(modem);
            // An emergency call that ends before the network answers is dialled again.
            for (int i = 0; i < 2; i++) {
                for (Modem modem : mModems) {
                    modem.mUnnamed.clear();
                    for (int id : List.copyOf(modem.mCalls.keySet())) modem.end(id);
                }
                pass(10_010);
            }
            // The modem has started anew without a word: only the user knows that nobody is there.
            for (Call call : mPhone.calls) {
                if ((isEmergency(call) || call.events.contains("found")) && !call.isOver()) {
                    call.call.terminate(ImsReasonInfo.CODE_USER_TERMINATED);
                }
            }
            pass(30_000);
            same(false, mPhone.telecom.emergency);
            same(true, mPhone.dump().lines().filter(line -> line.startsWith("  calls: "))
                    .allMatch("  calls: []"::equals));
            same(0, PowerManager.holds());
            same(true, Clock.isIdle());
            Log.LINES.removeIf(line -> line.contains("FAULT java.lang.IllegalStateException"));
            logged("FAULT", false);
            for (Call call : mPhone.calls) {
                call.events.removeIf("not merged"::equals);
                checkEvents(call);
            }
            for (Modem modem : mModems) carriesACall(modem);
        }

        /** None goes on that Android has never known, unless the service has started anew. */
        private void checkConferences(Modem modem) {
            if (mPhone.telecom.emergency || mStartsAnew || mPhone.calls.stream()
                    .anyMatch(call -> call.events.contains("conference"))) {
                return;
            }
            String calls = OpenMediatekImsService.sSlots.get(modem.mSlot).calls().toString();
            modem.mCalls.forEach((id, call) -> {
                if (call.mHost && call.isReported() && !call.mHangUpLost
                        && !calls.contains("call " + id + " ")) {
                    throw new AssertionError("CONFERENCE GOES ON UNSEEN");
                }
            });
        }

        private static void checkEvents(Call call) {
            Predicate<String> end = event -> event.startsWith("ended")
                    || event.startsWith("failed");
            // Android has forgotten the call, whatever comes after that.
            if (call.events.contains("lost")) return;
            same(false, call.call.isCallSessionMergePending());
            long ends = call.events.stream().filter(end).count();
            same(true, ends == 1 || ends == 2 && call.endsTwice);
            // This one lets Android answer the next call.
            if (call.last().equals("not held")
                    && call.holdFailure == ImsReasonInfo.CODE_LOCAL_CALL_TERMINATED) {
                return;
            }
            same(true, end.test(call.last()));
        }

        private void carriesACall(Modem modem) throws Exception {
            IImsMmTelFeature feature = feature(modem);
            Call call = mPhone.dialEmergency(feature);
            modem.mRadio.assigned(1);
            modem.mRadio.active(1);
            Clock.run(1);
            same(List.of("dialing", "active"), call.events);
            modem.mRadio.ended(1);
            Clock.run(1);
            mPhone.telecom.emergency = false;
        }
    }
}
