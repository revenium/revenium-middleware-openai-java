package io.revenium.metering.openai.wrapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Says once that the installed openai-java lacks something this library was compiled against.
 */
final class IncompatibleSdkLog {

    static final IncompatibleSdkLog SHARED = new IncompatibleSdkLog();

    private static final Logger log = LoggerFactory.getLogger(IncompatibleSdkLog.class);

    private final AtomicBoolean warned = new AtomicBoolean();

    void warnOnce(LinkageError error) {
        if (warned.compareAndSet(false, true)) {
            log.warn("Revenium cannot record usage: a class or method this library needs is missing, usually because of "
                    + "the installed openai-java version. OpenAI calls still work, but some or all of them are not "
                    + "recorded. This line is logged once. Cause: {}", error.toString());
        }
    }
}
