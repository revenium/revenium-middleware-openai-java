package io.revenium.metering.openai.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Immutable configuration for the Revenium middleware.
 *
 * <p>Create instances via the builder:
 * <pre>{@code
 * ReveniumConfig config = ReveniumConfig.builder()
 *     .apiKey("your-api-key")
 *     .build();
 * }</pre>
 *
 * <p>The builder automatically reads {@code REVENIUM_METERING_API_KEY} and
 * {@code REVENIUM_METERING_BASE_URL} environment variables on construction.
 * Programmatic values set via the builder override any env var values.
 */
public final class ReveniumConfig {

    private static final Logger log = LoggerFactory.getLogger(ReveniumConfig.class);

    private static final String NO_KEY = "";

    private final String apiKey;
    private final String baseUrl;

    private ReveniumConfig(String apiKey, String baseUrl) {
        this.apiKey = apiKey;
        this.baseUrl = baseUrl;
    }

    /**
     * Returns the Revenium metering API key, or an empty string when the configured key is missing,
     * blank or cannot be sent in an HTTP header, in which case usage is not recorded.
     */
    public String apiKey() {
        return apiKey;
    }

    /**
     * Returns the Revenium metering base URL.
     */
    public String baseUrl() {
        return baseUrl;
    }

    /**
     * Creates a new builder instance. Env vars are read immediately upon builder construction.
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Builder for {@link ReveniumConfig}. Env vars are read on construction;
     * explicit setter calls override env var values (D-03).
     */
    public static final class Builder {

        private String apiKey;
        private String baseUrl = "https://api.revenium.ai";

        private Builder() {
            // Auto-read env vars on construction (D-02)
            // Programmatic calls to apiKey()/baseUrl() will override these values (D-03)
            String envKey = System.getenv("REVENIUM_METERING_API_KEY");
            String envUrl = System.getenv("REVENIUM_METERING_BASE_URL");
            if (envKey != null && !envKey.isEmpty()) {
                this.apiKey = envKey;
            }
            if (envUrl != null && !envUrl.isEmpty()) {
                this.baseUrl = envUrl;
            }
        }

        /**
         * Sets the Revenium metering API key, overriding any env var value. With a null or empty
         * value usage is not recorded, and the env var is not used in its place.
         */
        public Builder apiKey(String apiKey) {
            this.apiKey = apiKey == null ? NO_KEY : apiKey;
            return this;
        }

        /**
         * Sets the Revenium metering base URL, overriding any env var value.
         */
        public Builder baseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
            return this;
        }

        /**
         * Builds the {@link ReveniumConfig}. White space around the API key is removed. A key passed
         * as null or empty, or one that is then blank or holds a character that an HTTP header cannot
         * safely carry, is dropped with one warning that usage is not being recorded.
         *
         * @throws IllegalStateException if {@code .apiKey(...)} was not called and
         *     {@code REVENIUM_METERING_API_KEY} is not set or is empty
         */
        public ReveniumConfig build() {
            if (apiKey == null) {
                throw new IllegalStateException(
                        "API key is required. Set REVENIUM_METERING_API_KEY or call .apiKey(\"...\")");
            }
            return new ReveniumConfig(sendableKey(apiKey), baseUrl);
        }

        private static String sendableKey(String configuredKey) {
            String key = withoutSurroundingSpace(configuredKey);
            if (!key.isEmpty() && canBeCarriedInHeader(key)) {
                return key;
            }
            log.warn("Revenium usage is not being recorded: the API key is missing, blank or holds a "
                    + "character that an HTTP header cannot safely carry. Check "
                    + "REVENIUM_METERING_API_KEY or the value passed to .apiKey(\"...\")");
            return NO_KEY;
        }

        private static String withoutSurroundingSpace(String value) {
            return value.replaceAll("^[\\s\\p{Z}]+|[\\s\\p{Z}]+\\z", "");
        }

        private static boolean canBeCarriedInHeader(String value) {
            return value.chars().allMatch(c -> c >= '!' && c <= '~');
        }
    }
}
