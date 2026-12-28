package io.revenium.metering.openai.provider.extraction;

import com.openai.core.JsonField;

/**
 * Reads required openai-java properties through their raw getters ({@code _model()}), whose
 * signature is the same in openai-java 4.x and 5.x. The plain getters ({@code model()}) changed
 * their return type in 5.0.0, so a compiled call to one fails with {@link NoSuchMethodError} there.
 */
public final class SdkFields {

    private SdkFields() {
        // Utility class, not instantiable
    }

    /**
     * @throws IllegalStateException if the reply left the property out, sent null, or sent another type
     */
    public static <T> T required(JsonField<T> field) {
        return field.asKnown().orElseThrow(
                () -> new IllegalStateException("OpenAI's reply lacks a required property or has an unexpected type in it"));
    }
}
