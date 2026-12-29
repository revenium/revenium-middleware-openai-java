package io.revenium.metering.openai;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.RequestOptions;
import com.openai.core.http.AsyncStreamResponse;
import com.openai.core.http.StreamResponse;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.responses.ResponseCreateParams;
import io.revenium.metering.openai.config.ReveniumConfig;
import io.revenium.metering.openai.model.MeteringEvent;
import io.revenium.metering.openai.transport.MeteringClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

/**
 * Meters calls that a real OpenAI client makes against a stubbed server, so the usage objects are
 * the ones openai-java parses from JSON, whichever openai-java version is on the classpath.
 */
@WireMockTest
class PromptCacheMeteringTest {

    private static final String MODEL = "unlisted-model";
    private static final List<String> CLOCK_FIELDS = List.of(
            "requestTime", "responseTime", "completionStartTime", "requestDuration", "timeToFirstToken");

    private enum Call {
        CHAT(false, false), CHAT_STREAMED(false, true), CHAT_ASYNC(false, false), CHAT_ASYNC_STREAMED(false, true),
        RESPONSES(true, false), RESPONSES_STREAMED(true, true), RESPONSES_ASYNC(true, false), RESPONSES_ASYNC_STREAMED(true, true);

        private final boolean responsesApi;
        private final boolean streamed;

        Call(boolean responsesApi, boolean streamed) {
            this.responsesApi = responsesApi;
            this.streamed = streamed;
        }
    }

    private final MeteringClient meteringClient = mock(MeteringClient.class);
    private final ObjectMapper recordMapper = new ObjectMapper()
            .setVisibility(PropertyAccessor.FIELD, JsonAutoDetect.Visibility.ANY)
            .setVisibility(PropertyAccessor.GETTER, JsonAutoDetect.Visibility.NONE)
            .setVisibility(PropertyAccessor.IS_GETTER, JsonAutoDetect.Visibility.NONE);

    private OpenAIClient openai;
    private ReveniumInstrumentedClient client;

    @BeforeEach
    void setUp(WireMockRuntimeInfo server) {
        openai = OpenAIOkHttpClient.builder()
                .apiKey("test-key").baseUrl(server.getHttpBaseUrl()).maxRetries(0).build();
        ReveniumConfig config = ReveniumConfig.builder().apiKey("test-key").baseUrl("https://api.revenium.ai").build();
        client = new ReveniumInstrumentedClient(openai, config, meteringClient);
    }

    @AfterEach
    void tearDown() {
        openai.close();
    }

    @ParameterizedTest
    @EnumSource(Call.class)
    void recordsAWrite(Call call) throws Exception {
        assertThat(record(call, "\"cached_tokens\":0,\"cache_write_tokens\":1500"))
                .isEqualTo(expected(call, 500, "\"cacheCreationTokenCount\":1500,\"cacheReadTokenCount\":0,"));
    }

    @ParameterizedTest
    @EnumSource(Call.class)
    void recordsARead(Call call) throws Exception {
        assertThat(record(call, "\"cached_tokens\":1500,\"cache_write_tokens\":0"))
                .isEqualTo(expected(call, 2000, "\"cacheReadTokenCount\":1500,"));
    }

    @ParameterizedTest
    @EnumSource(Call.class)
    void recordsAReadAndAWrite(Call call) throws Exception {
        assertThat(record(call, "\"cached_tokens\":1000,\"cache_write_tokens\":500"))
                .isEqualTo(expected(call, 1500, "\"cacheCreationTokenCount\":500,\"cacheReadTokenCount\":1000,"));
    }

    @ParameterizedTest
    @EnumSource(Call.class)
    void recordsNoWriteWhenOpenAIReportsNone(Call call) throws Exception {
        for (String write : List.of("", ",\"cache_write_tokens\":null", ",\"cache_write_tokens\":0",
                ",\"cache_write_tokens\":-5", ",\"cache_write_tokens\":\"abc\"")) {
            assertThat(record(call, "\"cached_tokens\":0" + write))
                    .as(write)
                    .isEqualTo(expected(call, 2000, "\"cacheReadTokenCount\":0,"));
        }
    }

    @ParameterizedTest
    @EnumSource(Call.class)
    void keepsTheInputWhenTheWriteIsLarger(Call call) throws Exception {
        assertThat(record(call, "\"cached_tokens\":0,\"cache_write_tokens\":2500"))
                .isEqualTo(expected(call, 2000, "\"cacheCreationTokenCount\":2500,\"cacheReadTokenCount\":0,"));
    }

    @ParameterizedTest
    @EnumSource(Call.class)
    void recordsTheTwelveHourPartOfAWrite(Call call) throws Exception {
        String details = "\"cached_tokens\":0,\"cache_write_tokens\":1500," + twelveHourSplit(call, 500, "1000");
        assertThat(record(call, details)).isEqualTo(expected(call, 500,
                "\"cacheCreationTokenCount\":1500,\"cacheCreation12hTokenCount\":1000,\"cacheReadTokenCount\":0,"));
    }

    @ParameterizedTest
    @EnumSource(Call.class)
    void recordsATwelveHourPartOfZeroAndOfTheWholeWrite(Call call) throws Exception {
        for (int share : List.of(0, 1500)) {
            String details = "\"cached_tokens\":0,\"cache_write_tokens\":1500,"
                    + twelveHourSplit(call, 1500 - share, String.valueOf(share));
            assertThat(record(call, details))
                    .as(String.valueOf(share))
                    .isEqualTo(expected(call, 500, "\"cacheCreationTokenCount\":1500,"
                            + "\"cacheCreation12hTokenCount\":" + share + ",\"cacheReadTokenCount\":0,"));
        }
    }

    @ParameterizedTest
    @EnumSource(Call.class)
    void recordsNoTwelveHourPartThatIsNotAPartOfTheWrite(Call call) throws Exception {
        List<String> splits = new ArrayList<>();
        for (String share : List.of("1501", "-1", "-5", "\"1000\"", "1000.5", "null")) {
            splits.add(twelveHourSplit(call, 500, share));
        }
        splits.add("\"" + splitField(call) + "\":{}");
        splits.add("\"" + splitField(call) + "\":null");
        for (String split : splits) {
            assertThat(record(call, "\"cached_tokens\":0,\"cache_write_tokens\":1500," + split))
                    .as(split)
                    .isEqualTo(expected(call, 500, "\"cacheCreationTokenCount\":1500,\"cacheReadTokenCount\":0,"));
        }
    }

    @ParameterizedTest
    @EnumSource(Call.class)
    void recordsNoTwelveHourPartWhenNothingWasWritten(Call call) throws Exception {
        for (String share : List.of("0", "1000")) {
            String details = "\"cached_tokens\":0,\"cache_write_tokens\":0," + twelveHourSplit(call, 500, share);
            assertThat(record(call, details))
                    .as(share)
                    .isEqualTo(expected(call, 2000, "\"cacheReadTokenCount\":0,"));
        }
    }

    @ParameterizedTest
    @EnumSource(value = Call.class, names = {"CHAT", "CHAT_STREAMED", "CHAT_ASYNC", "CHAT_ASYNC_STREAMED"})
    void ignoresTheResponsesNameOfATwelveHourPartInAChatReply(Call call) throws Exception {
        String details = "\"cached_tokens\":0,\"cache_write_tokens\":1500,"
                + "\"cache_write_tokens_details\":{\"ttl_12h_tokens\":1000}";
        assertThat(record(call, details))
                .isEqualTo(expected(call, 500, "\"cacheCreationTokenCount\":1500,\"cacheReadTokenCount\":0,"));
    }

    @ParameterizedTest
    @EnumSource(value = Call.class, names = {"RESPONSES_STREAMED", "RESPONSES_ASYNC_STREAMED"})
    void keepsTheCountsOfAStreamedResponseWithoutTokenDetails(Call call) throws Exception {
        String usage = "{\"input_tokens\":2000,\"output_tokens\":45,\"total_tokens\":2045}";
        JsonNode record = recordOf(call, usage);
        assertThat(record.get("inputTokenCount").asLong()).isEqualTo(2000);
        assertThat(record.get("outputTokenCount").asLong()).isEqualTo(45);
        assertThat(record.get("totalTokenCount").asLong()).isEqualTo(2045);
    }

    private static String splitField(Call call) {
        return call.responsesApi ? "cache_write_tokens_details" : "cache_creation_token_details";
    }

    private static String twelveHourSplit(Call call, int thirtyMinuteTokens, String twelveHourTokens) {
        String thirtyMinuteField = call.responsesApi ? "ttl_30m_tokens" : "ephemeral_30m_input_tokens";
        String twelveHourField = call.responsesApi ? "ttl_12h_tokens" : "ephemeral_12h_input_tokens";
        return "\"" + splitField(call) + "\":{\"" + thirtyMinuteField + "\":" + thirtyMinuteTokens
                + ",\"" + twelveHourField + "\":" + twelveHourTokens + "}";
    }

    private JsonNode record(Call call, String inputDetails) throws Exception {
        String usage = call.responsesApi
                ? "{\"input_tokens\":2000,\"input_tokens_details\":{" + inputDetails + "},"
                        + "\"output_tokens\":45,\"output_tokens_details\":{\"reasoning_tokens\":12},\"total_tokens\":2045}"
                : "{\"prompt_tokens\":2000,\"prompt_tokens_details\":{" + inputDetails + "},"
                        + "\"completion_tokens\":45,\"completion_tokens_details\":{\"reasoning_tokens\":12},\"total_tokens\":2045}";
        return recordOf(call, usage);
    }

    private JsonNode recordOf(Call call, String usage) throws Exception {
        clearInvocations(meteringClient);
        stubFor(post(anyUrl()).willReturn(aResponse()
                .withHeader("Content-Type", call.streamed ? "text/event-stream" : "application/json")
                .withBody(call.responsesApi ? responsesBody(call, usage) : chatBody(call, usage))));

        make(call);

        ArgumentCaptor<MeteringEvent> event = ArgumentCaptor.forClass(MeteringEvent.class);
        verify(meteringClient, timeout(5000).times(1)).send(event.capture());
        ObjectNode record = (ObjectNode) recordMapper.readTree(recordMapper.writeValueAsString(event.getValue()));
        record.remove(CLOCK_FIELDS);
        return record;
    }

    private JsonNode expected(Call call, long input, String cacheCounts) throws Exception {
        String messages = call == Call.CHAT || call == Call.CHAT_ASYNC
                ? ",\"inputMessages\":\"[{\\\"role\\\":\\\"user\\\",\\\"content\\\":\\\"Content{text=Hi}\\\"}]\",\"outputResponse\":\"ok\""
                : "";
        return recordMapper.readTree("{\"model\":\"" + MODEL + "\",\"inputTokenCount\":" + input
                + ",\"outputTokenCount\":45,\"totalTokenCount\":2045," + cacheCounts
                + "\"reasoningTokenCount\":12,\"stopReason\":\"END\",\"provider\":\"openai\",\"modelSource\":\"openai\","
                + "\"operationType\":\"CHAT\",\"isStreamed\":" + call.streamed
                + ",\"middlewareSource\":\"JAVA\",\"costType\":\"AI\"" + messages + "}");
    }

    private void make(Call call) {
        ChatCompletionCreateParams chat = ChatCompletionCreateParams.builder().model(MODEL).addUserMessage("Hi").build();
        ResponseCreateParams response = ResponseCreateParams.builder().model(MODEL).input("Hi").build();
        RequestOptions options = RequestOptions.none();
        switch (call) {
            case CHAT: client.chatCompletions().create(chat, options); break;
            case CHAT_STREAMED: drain(client.chatCompletions().createStreaming(chat, options)); break;
            case CHAT_ASYNC: client.chatCompletionsAsync().create(chat, options).join(); break;
            case CHAT_ASYNC_STREAMED: drain(client.chatCompletionsAsync().createStreaming(chat, options)); break;
            case RESPONSES: client.responses().create(response, options); break;
            case RESPONSES_STREAMED: drain(client.responses().createStreaming(response, options)); break;
            case RESPONSES_ASYNC: client.responsesAsync().create(response, options).join(); break;
            case RESPONSES_ASYNC_STREAMED: drain(client.responsesAsync().createStreaming(response, options)); break;
        }
    }

    private static void drain(StreamResponse<?> stream) {
        try (stream) {
            stream.stream().forEach(event -> { });
        }
    }

    private static <T> void drain(AsyncStreamResponse<T> stream) {
        stream.subscribe(event -> { });
        stream.onCompleteFuture().join();
    }

    private static String chatBody(Call call, String usage) {
        String head = "{\"id\":\"c1\",\"created\":1,\"model\":\"" + MODEL + "\",";
        if (!call.streamed) {
            return head + "\"object\":\"chat.completion\",\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"logprobs\":null,"
                    + "\"message\":{\"role\":\"assistant\",\"content\":\"ok\",\"refusal\":null}}],\"usage\":" + usage + "}";
        }
        String chunk = head + "\"object\":\"chat.completion.chunk\",\"choices\":";
        return "data: " + chunk + "[{\"index\":0,\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\n"
                + "data: " + chunk + "[],\"usage\":" + usage + "}\n\n"
                + "data: [DONE]\n\n";
    }

    private static String responsesBody(Call call, String usage) {
        String response = "{\"id\":\"r1\",\"object\":\"response\",\"created_at\":1,\"model\":\"" + MODEL + "\",\"output\":[],"
                + "\"status\":\"completed\",\"parallel_tool_calls\":true,\"tool_choice\":\"auto\",\"tools\":[],\"usage\":" + usage + "}";
        return call.streamed
                ? "event: response.completed\ndata: {\"type\":\"response.completed\",\"sequence_number\":1,\"response\":"
                        + response + "}\n\n"
                : response;
    }
}
