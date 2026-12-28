package io.revenium.metering.openai.wrapper;

import io.revenium.metering.openai.CapturedLog;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class IncompatibleSdkLogTest {

    @Test
    void warnsOnceAndNamesTheMissingMethod() {
        IncompatibleSdkLog incompatibleSdk = new IncompatibleSdkLog();

        String logged = CapturedLog.during(() -> {
            incompatibleSdk.warnOnce(new NoSuchMethodError("ResponseUsage.outputTokens()"));
            incompatibleSdk.warnOnce(new NoSuchMethodError("ResponseUsage.totalTokens()"));
        });

        assertThat(CapturedLog.warningsIn(logged)).isEqualTo(1);
        assertThat(logged).contains("cannot record usage", "ResponseUsage.outputTokens()");
    }
}
