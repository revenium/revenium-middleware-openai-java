package io.revenium.metering.openai;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

public final class EnvironmentKey {

    private EnvironmentKey() {
    }

    public static void assumeNotSet() {
        String key = System.getenv("REVENIUM_METERING_API_KEY");
        assumeTrue(key == null || key.isEmpty(), "REVENIUM_METERING_API_KEY is set");
    }
}
