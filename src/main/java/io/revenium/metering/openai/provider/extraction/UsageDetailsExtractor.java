package io.revenium.metering.openai.provider.extraction;

import com.fasterxml.jackson.databind.JsonNode;
import com.openai.core.ObjectMappers;
import com.openai.models.completions.CompletionUsage;
import com.openai.models.responses.ResponseUsage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static io.revenium.metering.openai.provider.extraction.SdkFields.required;

/**
 * Extracts input, cache and reasoning token counts from OpenAI SDK usage objects.
 *
 * <p>Centralizes the accessor-shape differences between the Chat Completions and Responses API
 * usage types so no call site reads {@code cachedTokens()} / {@code reasoningTokens()} directly.
 * This exact bug class — cache/reasoning tokens declared on the wire model but never populated
 * by any extraction call site — has now recurred across six language/surface implementations
 * (BACK-1873, BACK-1919, BACK-1920, BACK-1925, BACK-2391, BACK-2409); every occurrence traced
 * back to the extraction logic being duplicated per call site instead of shared. All six
 * metering paths in this middleware ({@link ChatCompletionUsageExtractor},
 * {@link ResponseUsageExtractor}, and the four streaming wrappers) route through here.
 *
 * <p><b>Cache writes that fit inside the input count are taken out of it, cache reads are not.</b>
 * OpenAI counts both inside {@code prompt_tokens} / {@code input_tokens}. Taking the reads out is
 * the backend's job, so subtracting them here too could under-charge the customer. The backend does
 * not take the writes out, so leaving them in would charge each written token twice.
 *
 * <p>Accessor shapes differ between the two APIs and are handled explicitly rather than papered
 * over:
 * <ul>
 *   <li>{@link CompletionUsage#promptTokensDetails()} / {@link CompletionUsage#completionTokensDetails()}
 *       are themselves {@code Optional} — the nested detail object may be entirely absent — and
 *       their {@code cachedTokens()} / {@code reasoningTokens()} fields are {@code Optional<Long>}.</li>
 *   <li>{@link ResponseUsage#inputTokensDetails()} / {@link ResponseUsage#outputTokensDetails()}
 *       are required: {@code Optional} on openai-java 5.x, plain on 4.x. So are their
 *       {@code cachedTokens()} / {@code reasoningTokens()} fields.</li>
 * </ul>
 * Both APIs otherwise use {@code cached_tokens} the same way — as a subset of the gross prompt /
 * input token count — so the same BACK-2412 backend normalization applies uniformly regardless
 * of which extraction path produced the event.
 *
 * <p>Thread-safe: no mutable state. Suitable for concurrent use.
 */
public final class UsageDetailsExtractor {

    private static final Logger log = LoggerFactory.getLogger(UsageDetailsExtractor.class);

    private UsageDetailsExtractor() {
        // Utility class — not instantiable
    }

    /**
     * Extracts input, cache and reasoning token counts from a Chat Completions {@link CompletionUsage}.
     *
     * <p>Null-safe: if the nested detail object or field is absent, the corresponding
     * {@link UsageDetails} field is null (matches the null-safe convention used for the
     * top-level token counts elsewhere in this package).
     *
     * @param usage the SDK CompletionUsage (never null)
     * @return the extracted token counts, never null
     */
    public static UsageDetails from(CompletionUsage usage) {
        Long cacheReadTokens = usage.promptTokensDetails()
                .flatMap(CompletionUsage.PromptTokensDetails::cachedTokens)
                .orElse(null);
        Long cacheWriteTokens = usage.promptTokensDetails()
                .map(UsageDetailsExtractor::cacheWriteTokens)
                .orElse(null);
        Long cacheWrite12hTokens = usage.promptTokensDetails()
                .map(details -> cacheWrite12hTokens(details, cacheWriteTokens,
                        "/cache_creation_token_details/ephemeral_12h_input_tokens"))
                .orElse(null);
        Long reasoningTokens = usage.completionTokensDetails()
                .flatMap(CompletionUsage.CompletionTokensDetails::reasoningTokens)
                .orElse(null);
        return new UsageDetails(
                inputWithoutCacheWrite(required(usage._promptTokens()), cacheWriteTokens),
                cacheWriteTokens, cacheWrite12hTokens, cacheReadTokens, reasoningTokens);
    }

    /**
     * Extracts input, cache and reasoning token counts from a Responses API {@link ResponseUsage}.
     *
     * <p>Unlike {@link #from(CompletionUsage)}, the nested detail objects, {@code cachedTokens()} and
     * {@code reasoningTokens()} are required on this type.
     *
     * @param usage the SDK ResponseUsage (never null)
     * @return the extracted token counts, never null
     */
    public static UsageDetails from(ResponseUsage usage) {
        ResponseUsage.InputTokensDetails inputDetails = required(usage._inputTokensDetails());
        Long cacheReadTokens = required(inputDetails._cachedTokens());
        Long cacheWriteTokens = cacheWriteTokens(inputDetails);
        Long reasoningTokens = required(required(usage._outputTokensDetails())._reasoningTokens());
        return new UsageDetails(
                inputWithoutCacheWrite(required(usage._inputTokens()), cacheWriteTokens),
                cacheWriteTokens,
                cacheWrite12hTokens(inputDetails, cacheWriteTokens, "/cache_write_tokens_details/ttl_12h_tokens"),
                cacheReadTokens, reasoningTokens);
    }

    /**
     * Reads the cache write from the raw JSON because openai-java has a typed accessor for it only
     * from 4.42.0 on, and this library also runs on older 4.x versions.
     *
     * @return the written tokens, or null when no count above 0 can be read
     */
    private static Long cacheWriteTokens(Object inputDetails) {
        try {
            long tokens = ObjectMappers.jsonMapper().valueToTree(inputDetails).path("cache_write_tokens").asLong();
            return tokens > 0 ? tokens : null;
        } catch (Exception e) {
            log.debug("Failed to read cache write tokens: {}", e.getMessage());
            return null;
        }
    }

    private static Long cacheWrite12hTokens(
            Object inputDetails, Long cacheWriteTokens, String sharePath) {
        if (cacheWriteTokens == null) {
            return null;
        }
        try {
            JsonNode share = ObjectMappers.jsonMapper().valueToTree(inputDetails).at(sharePath);
            boolean isPartOfTheWrite = share.isIntegralNumber() && share.canConvertToLong()
                    && share.asLong() >= 0 && share.asLong() <= cacheWriteTokens;
            return isPartOfTheWrite ? share.asLong() : null;
        } catch (Exception e) {
            log.debug("Failed to read 12-hour cache write tokens: {}", e.getMessage());
            return null;
        }
    }

    private static long inputWithoutCacheWrite(long inputTokens, Long cacheWriteTokens) {
        if (cacheWriteTokens == null) {
            return inputTokens;
        }
        if (cacheWriteTokens > inputTokens) {
            log.warn("OpenAI cache write tokens ({}) exceed input tokens ({}), metering input unchanged",
                    cacheWriteTokens, inputTokens);
            return inputTokens;
        }
        return inputTokens - cacheWriteTokens;
    }

    /** Immutable holder for the token counts this helper extracts. */
    public static final class UsageDetails {
        private final long inputTokenCount;
        private final Long cacheCreationTokenCount;
        private final Long cacheCreation12hTokenCount;
        private final Long cacheReadTokenCount;
        private final Long reasoningTokenCount;

        UsageDetails(long inputTokenCount, Long cacheCreationTokenCount, Long cacheCreation12hTokenCount,
                     Long cacheReadTokenCount, Long reasoningTokenCount) {
            this.inputTokenCount = inputTokenCount;
            this.cacheCreationTokenCount = cacheCreationTokenCount;
            this.cacheCreation12hTokenCount = cacheCreation12hTokenCount;
            this.cacheReadTokenCount = cacheReadTokenCount;
            this.reasoningTokenCount = reasoningTokenCount;
        }

        public long inputTokenCount() {
            return inputTokenCount;
        }

        public Long cacheCreationTokenCount() {
            return cacheCreationTokenCount;
        }

        public Long cacheCreation12hTokenCount() {
            return cacheCreation12hTokenCount;
        }

        public Long cacheReadTokenCount() {
            return cacheReadTokenCount;
        }

        public Long reasoningTokenCount() {
            return reasoningTokenCount;
        }
    }
}
