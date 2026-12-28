package io.revenium.metering.openai;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;

public final class CapturedLog {

    private CapturedLog() {
    }

    public static String during(Runnable action) {
        PrintStream originalErr = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured, true));
        try {
            action.run();
        } finally {
            System.setErr(originalErr);
        }
        return captured.toString();
    }

    public static long warningsIn(String logged) {
        return logged.lines()
                .filter(line -> line.contains(" WARN io.revenium."))
                .count();
    }
}
