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
import com.openai.models.responses.ResponseStreamEvent;
import io.revenium.metering.openai.config.ReveniumConfig;
import io.revenium.metering.openai.model.MeteringEvent;
import io.revenium.metering.openai.transport.MeteringClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
    private static final String MODEL_JSON = "\"" + MODEL + "\"";
    private static final String USAGE_WITHOUT_DETAILS =
            "{\"input_tokens\":2000,\"output_tokens\":45,\"total_tokens\":2045}";
    private static final List<String> CLOCK_FIELDS = List.of(
            "requestTime", "responseTime", "completionStartTime", "requestDuration", "timeToFirstToken");

    private static final String COMPLETED = "\"completed\"";
    private static final String MESSAGE = "{\"type\":\"message\",\"id\":\"m1\",\"role\":\"assistant\",\"status\":\"completed\","
            + "\"content\":[{\"type\":\"output_text\",\"text\":\"ok\",\"annotations\":[]}]}";
    private static final String FUNCTION_CALL = "{\"type\":\"function_call\",\"id\":\"fc1\",\"call_id\":\"c1\","
            + "\"name\":\"lookup\",\"arguments\":\"{}\",\"status\":\"completed\"}";
    private static final String CUSTOM_TOOL_CALL = "{\"type\":\"custom_tool_call\",\"id\":\"ct1\",\"call_id\":\"c2\","
            + "\"name\":\"run\",\"input\":\"x\"}";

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

    private enum Unfinished {
        CUT_OFF("incomplete", "{\"reason\":\"max_output_tokens\"}", "TOKEN_LIMIT"),
        FILTERED("incomplete", "{\"reason\":\"content_filter\"}", "TOKEN_LIMIT"),
        FAILED("failed", "null", "ERROR");

        private final String status;
        private final String incompleteDetails;
        private final String stopReason;

        Unfinished(String status, String incompleteDetails, String stopReason) {
            this.status = status;
            this.incompleteDetails = incompleteDetails;
            this.stopReason = stopReason;
        }

        private String answer(String model, String usage) {
            return responseJson(model, status, incompleteDetails, usage);
        }

        private String body(Call call, String usage) {
            return call.streamed ? createdEvent() + finalEvent(MODEL_JSON, usage) : answer(MODEL_JSON, usage);
        }

        private String finalEvent(String model, String usage) {
            return event("response." + status, answer(model, usage));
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
        JsonNode record = recordOf(call, USAGE_WITHOUT_DETAILS);
        assertThat(record.get("inputTokenCount").asLong()).isEqualTo(2000);
        assertThat(record.get("outputTokenCount").asLong()).isEqualTo(45);
        assertThat(record.get("totalTokenCount").asLong()).isEqualTo(2045);
    }

    @ParameterizedTest
    @EnumSource(value = Call.class, names = {"RESPONSES", "RESPONSES_STREAMED", "RESPONSES_ASYNC", "RESPONSES_ASYNC_STREAMED"})
    void recordsTheUsageOfAnUnfinishedAnswer(Call call) throws Exception {
        String usage = responsesUsage("\"cached_tokens\":300,\"cache_write_tokens\":1500,"
                + "\"cache_write_tokens_details\":{\"ttl_30m_tokens\":500,\"ttl_12h_tokens\":1000}");
        String cacheCounts = "\"cacheCreationTokenCount\":1500,\"cacheCreation12hTokenCount\":1000,\"cacheReadTokenCount\":300,";
        for (Unfinished unfinished : Unfinished.values()) {
            assertThat(recordOfReply(call, unfinished.body(call, usage)))
                    .as(unfinished.name())
                    .isEqualTo(expected(call, 500, cacheCounts, unfinished.stopReason));
        }
    }

    @ParameterizedTest
    @EnumSource(value = Call.class, names = {"RESPONSES_STREAMED", "RESPONSES_ASYNC_STREAMED"})
    void keepsWhatCanBeReadOfAnUnfinishedStream(Call call) throws Exception {
        for (String body : List.of(
                Unfinished.CUT_OFF.body(call, USAGE_WITHOUT_DETAILS),
                Unfinished.CUT_OFF.finalEvent(MODEL_JSON, USAGE_WITHOUT_DETAILS),
                createdEvent() + Unfinished.CUT_OFF.finalEvent("null", USAGE_WITHOUT_DETAILS))) {
            JsonNode record = recordOfReply(call, body);
            assertThat(record.path("model").asText()).as(body).isEqualTo(MODEL);
            assertThat(record.path("stopReason").asText()).as(body).isEqualTo("TOKEN_LIMIT");
            assertThat(record.path("inputTokenCount").asLong()).as(body).isEqualTo(2000);
            assertThat(record.path("outputTokenCount").asLong()).as(body).isEqualTo(45);
            assertThat(record.path("totalTokenCount").asLong()).as(body).isEqualTo(2045);
        }
    }

    @ParameterizedTest
    @EnumSource(value = Call.class, names = {"RESPONSES", "RESPONSES_STREAMED", "RESPONSES_ASYNC", "RESPONSES_ASYNC_STREAMED"})
    void recordsAToolCallTheCallerMustRunAsEndSequence(Call call) throws Exception {
        for (String output : List.of("[" + FUNCTION_CALL + "]", "[" + CUSTOM_TOOL_CALL + "]",
                "[" + MESSAGE + "," + FUNCTION_CALL + "]", "[" + MESSAGE + "," + CUSTOM_TOOL_CALL + "]")) {
            ObjectNode toolCall = (ObjectNode) expected(call, 2000, "\"cacheReadTokenCount\":0,");
            toolCall.put("stopReason", "END_SEQUENCE");
            assertThat(recordOfAnswer(call, COMPLETED, output)).as(output).isEqualTo(toolCall);
        }
    }

    @ParameterizedTest
    @EnumSource(value = Call.class, names = {"RESPONSES", "RESPONSES_STREAMED", "RESPONSES_ASYNC", "RESPONSES_ASYNC_STREAMED"})
    void recordsAnUnfinishedAnswerWithoutUsage(Call call) throws Exception {
        for (Unfinished unfinished : List.of(Unfinished.CUT_OFF, Unfinished.FAILED)) {
            JsonNode record = recordOfReply(call, unfinished.body(call, "null"));
            assertThat(record.path("model").asText()).isEqualTo(MODEL);
            assertThat(record.path("stopReason").asText()).isEqualTo(unfinished.stopReason);
            assertThat(record.has("inputTokenCount")).isFalse();
            assertThat(record.has("outputTokenCount")).isFalse();
            assertThat(record.has("totalTokenCount")).isFalse();
        }
    }

    @ParameterizedTest
    @EnumSource(value = Call.class, names = {"RESPONSES", "RESPONSES_STREAMED", "RESPONSES_ASYNC", "RESPONSES_ASYNC_STREAMED"})
    void recordsAnAnswerWithoutACallerRunToolAsEnd(Call call) throws Exception {
        String webSearch = "{\"type\":\"web_search_call\",\"id\":\"ws1\",\"status\":\"completed\","
                + "\"action\":{\"type\":\"search\",\"query\":\"x\"}}";
        String computerCall = "{\"type\":\"computer_call\",\"id\":\"cc1\",\"call_id\":\"c3\",\"status\":\"completed\","
                + "\"pending_safety_checks\":[],\"action\":{\"type\":\"screenshot\"}}";
        for (String output : Arrays.asList("[" + MESSAGE + "]", "[" + webSearch + "," + MESSAGE + "]",
                "[" + computerCall + "]", "[{\"type\":\"something_new\",\"id\":\"u1\"}]",
                null, "null", "\"text\"", "[null]", "[{}]")) {
            assertThat(recordOfAnswer(call, COMPLETED, output))
                    .as(String.valueOf(output))
                    .isEqualTo(expected(call, 2000, "\"cacheReadTokenCount\":0,"));
        }
        assertThat(recordOfAnswer(call, "5", "[" + MESSAGE + "]"))
                .as("status that is not a string")
                .isEqualTo(expected(call, 2000, "\"cacheReadTokenCount\":0,"));
    }

    @ParameterizedTest
    @EnumSource(value = Call.class, names = {"RESPONSES", "RESPONSES_STREAMED", "RESPONSES_ASYNC", "RESPONSES_ASYNC_STREAMED"})
    void keepsTheStopReasonOfAnUnfinishedAnswerThatHoldsAToolCall(Call call) throws Exception {
        Map<String, String> stopReasons = new LinkedHashMap<>(Map.of("incomplete", "TOKEN_LIMIT", "failed", "ERROR"));
        if (!call.streamed) {
            stopReasons.put("cancelled", "ERROR");
        }
        for (Map.Entry<String, String> answer : stopReasons.entrySet()) {
            JsonNode record = recordOfAnswer(call, "\"" + answer.getKey() + "\"", "[" + FUNCTION_CALL + "]");
            assertThat(record.get("stopReason").asText()).as(answer.getKey()).isEqualTo(answer.getValue());
        }
    }

    @ParameterizedTest
    @EnumSource(value = Call.class, names = {"RESPONSES_STREAMED", "RESPONSES_ASYNC_STREAMED"})
    void recordsNoCountsWhenTheCallerClosesEarly(Call call) throws Exception {
        stubReply(call, Unfinished.CUT_OFF.body(call, USAGE_WITHOUT_DETAILS));

        readFirstEventOnly(call);

        JsonNode record = sentRecord();
        assertThat(record.path("model").asText()).isEqualTo(MODEL);
        assertThat(record.has("inputTokenCount")).isFalse();
        assertThat(record.has("outputTokenCount")).isFalse();
        assertThat(record.has("totalTokenCount")).isFalse();
    }

    private void readFirstEventOnly(Call call) {
        ResponseCreateParams params = ResponseCreateParams.builder().model(MODEL).input("Hi").build();
        if (call == Call.RESPONSES_STREAMED) {
            try (StreamResponse<ResponseStreamEvent> stream =
                    client.responses().createStreaming(params, RequestOptions.none())) {
                assertThat(stream.stream().findFirst()).isPresent();
            }
            return;
        }
        AsyncStreamResponse<ResponseStreamEvent> stream =
                client.responsesAsync().createStreaming(params, RequestOptions.none());
        stream.subscribe(event -> stream.close());
    }

    @ParameterizedTest
    @EnumSource(value = Call.class, names = {"RESPONSES_STREAMED", "RESPONSES_ASYNC_STREAMED"})
    void recordsAStreamedToolCallWithoutTokenDetails(Call call) throws Exception {
        String usage = "{\"input_tokens\":2000,\"output_tokens\":45,\"total_tokens\":2045}";
        JsonNode record = recordOfReply(call, responsesBody(call, usage, COMPLETED, "[" + FUNCTION_CALL + "]"));
        assertThat(record.get("stopReason").asText()).isEqualTo("END_SEQUENCE");
        assertThat(record.get("inputTokenCount").asLong()).isEqualTo(2000);
        assertThat(record.get("outputTokenCount").asLong()).isEqualTo(45);
        assertThat(record.get("totalTokenCount").asLong()).isEqualTo(2045);
    }

    private JsonNode recordOfAnswer(Call call, String status, String output) throws Exception {
        String usage = "{\"input_tokens\":2000,\"input_tokens_details\":{\"cached_tokens\":0},"
                + "\"output_tokens\":45,\"output_tokens_details\":{\"reasoning_tokens\":12},\"total_tokens\":2045}";
        return recordOfReply(call, responsesBody(call, usage, status, output));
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
                ? responsesUsage(inputDetails)
                : "{\"prompt_tokens\":2000,\"prompt_tokens_details\":{" + inputDetails + "},"
                        + "\"completion_tokens\":45,\"completion_tokens_details\":{\"reasoning_tokens\":12},\"total_tokens\":2045}";
        return recordOf(call, usage);
    }

    private static String responsesUsage(String inputDetails) {
        return "{\"input_tokens\":2000,\"input_tokens_details\":{" + inputDetails + "},"
                + "\"output_tokens\":45,\"output_tokens_details\":{\"reasoning_tokens\":12},\"total_tokens\":2045}";
    }

    private JsonNode recordOf(Call call, String usage) throws Exception {
        return recordOfReply(call, call.responsesApi ? responsesBody(call, usage) : chatBody(call, usage));
    }

    private JsonNode recordOfReply(Call call, String body) throws Exception {
        stubReply(call, body);

        make(call);

        return sentRecord();
    }

    private void stubReply(Call call, String body) {
        clearInvocations(meteringClient);
        stubFor(post(anyUrl()).willReturn(aResponse()
                .withHeader("Content-Type", call.streamed ? "text/event-stream" : "application/json")
                .withBody(body)));
    }

    private JsonNode sentRecord() throws Exception {
        ArgumentCaptor<MeteringEvent> event = ArgumentCaptor.forClass(MeteringEvent.class);
        verify(meteringClient, timeout(5000).times(1)).send(event.capture());
        ObjectNode record = (ObjectNode) recordMapper.readTree(recordMapper.writeValueAsString(event.getValue()));
        record.remove(CLOCK_FIELDS);
        return record;
    }

    private JsonNode expected(Call call, long input, String cacheCounts) throws Exception {
        return expected(call, input, cacheCounts, "END");
    }

    private JsonNode expected(Call call, long input, String cacheCounts, String stopReason) throws Exception {
        String messages = call == Call.CHAT || call == Call.CHAT_ASYNC
                ? ",\"inputMessages\":\"[{\\\"role\\\":\\\"user\\\",\\\"content\\\":\\\"Content{text=Hi}\\\"}]\",\"outputResponse\":\"ok\""
                : "";
        return recordMapper.readTree("{\"model\":\"" + MODEL + "\",\"inputTokenCount\":" + input
                + ",\"outputTokenCount\":45,\"totalTokenCount\":2045," + cacheCounts
                + "\"reasoningTokenCount\":12,\"stopReason\":\"" + stopReason + "\",\"provider\":\"openai\",\"modelSource\":\"openai\","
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

    private static String responsesBody(Call call, String usage, String status, String output) {
        String response = "{\"id\":\"r1\",\"object\":\"response\",\"created_at\":1,\"model\":\"" + MODEL + "\","
                + (output == null ? "" : "\"output\":" + output + ",")
                + "\"status\":" + status + ",\"parallel_tool_calls\":true,\"tool_choice\":\"auto\",\"tools\":[],\"usage\":"
                + usage + "}";
        if (!call.streamed) {
            return response;
        }
        if ("\"incomplete\"".equals(status)) {
            return event("response.created", response) + event("response.incomplete", response);
        }
        if ("\"failed\"".equals(status)) {
            return event("response.created", response) + event("response.failed", response);
        }
        return event("response.completed", response);
    }

    private static String responsesBody(Call call, String usage) {
        String response = responseJson(MODEL_JSON, "completed", "null", usage);
        return call.streamed ? event("response.completed", response) : response;
    }

    private static String responseJson(String model, String status, String incompleteDetails, String usage) {
        return "{\"id\":\"r1\",\"object\":\"response\",\"created_at\":1,\"model\":" + model + ",\"output\":[],"
                + "\"status\":\"" + status + "\",\"incomplete_details\":" + incompleteDetails + ","
                + "\"parallel_tool_calls\":true,\"tool_choice\":\"auto\",\"tools\":[],\"usage\":" + usage + "}";
    }

    private static String createdEvent() {
        return event("response.created", responseJson(MODEL_JSON, "in_progress", "null", "null"));
    }

    private static String event(String type, String response) {
        return "event: " + type + "\ndata: {\"type\":\"" + type + "\",\"sequence_number\":1,\"response\":"
                + response + "}\n\n";
    }
}
