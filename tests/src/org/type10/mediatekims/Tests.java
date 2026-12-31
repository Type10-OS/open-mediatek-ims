// SPDX-License-Identifier: MIT

package org.type10.mediatekims;

import android.util.Log;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.stream.Stream;

/** Runs every test. */
public final class Tests {
    private static final List<Class<? extends TestCase>> TESTS = List.of(
            OfferTest.class, OutgoingCallTest.class, OngoingCallTest.class,
            IncomingCallTest.class, ConferenceTest.class, MoveTest.class, RadioTest.class,
            FaultTest.class, DumpTest.class, EmergencyTest.class, RandomOrderTest.class);

    public static void main(String[] args) throws Exception {
        int failed = 0, count = 0;
        List<Method> tests = TESTS.stream().flatMap(type -> Stream.of(type.getDeclaredMethods()))
                .filter(method -> method.getName().startsWith("test")).toList();
        for (Method test : tests) {
            count++;
            FakePhone.reset();
            Log.LINES.clear();
            FakePhone.sDialledTwice = false;
            try {
                test.invoke(test.getDeclaringClass().getDeclaredConstructor().newInstance());
                TestCase.noPrivateData(Log.LINES);
                TestCase.logged("FAULT", false);
                TestCase.same(false, FakePhone.sDialledTwice);
                System.out.println("ok    " + test.getName());
            } catch (InvocationTargetException | AssertionError e) {
                failed++;
                System.out.println("FAILED " + test.getName());
                (e.getCause() == null ? e : e.getCause()).printStackTrace(System.out);
                Log.LINES.forEach(line -> System.out.println("      " + line));
            }
        }
        System.out.println(count + " tests, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }
}
