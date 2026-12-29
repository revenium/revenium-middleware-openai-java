package io.revenium.metering.openai;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.ObjectMappers;
import com.openai.core.RequestOptions;
import com.openai.core.http.AsyncStreamResponse;
import com.openai.core.http.StreamResponse;
import com.openai.models.chat.completions.ChatCompletionChunk;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.embeddings.EmbeddingCreateParams;
import com.openai.models.responses.Response;
import com.openai.models.responses.ResponseCompletedEvent;
import com.openai.models.responses.ResponseCreateParams;
import com.openai.models.responses.ResponseCreatedEvent;
import com.openai.models.responses.ResponseIncompleteEvent;
import com.openai.models.responses.ResponseStreamEvent;
import com.openai.models.responses.ResponseUsage;
import io.revenium.metering.openai.config.ReveniumConfig;
import io.revenium.metering.openai.model.MeteringEvent;
import io.revenium.metering.openai.model.UsageMetadata;
import io.revenium.metering.openai.transport.MeteringClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.ToIntFunction;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/** Runs on whichever openai-java version is on the classpath. */
@WireMockTest
class MeteringNeverBreaksTheCallTest {

    private static final String CHAT_REPLY = "{\"id\":\"c1\",\"created\":1,\"model\":\"m\",\"object\":\"chat.completion\","
            + "\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"logprobs\":null,"
            + "\"message\":{\"role\":\"assistant\",\"content\":\"ok\",\"refusal\":null}}]}";
    private static final String CHUNK_REPLY = "data: {\"id\":\"c1\",\"created\":1,\"model\":\"m\",\"object\":\"chat.completion.chunk\","
            + "\"choices\":[{\"index\":0,\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n";
    private static final String RESPONSE_REPLY = "{\"id\":\"r1\",\"object\":\"response\",\"created_at\":1,\"model\":\"m\",\"output\":[],"
            + "\"status\":\"completed\",\"parallel_tool_calls\":true,\"tool_choice\":\"auto\",\"tools\":[],"
            + "\"usage\":{\"input_tokens\":7,\"input_tokens_details\":{\"cached_tokens\":0},"
            + "\"output_tokens\":2,\"output_tokens_details\":{\"reasoning_tokens\":0},\"total_tokens\":9}}";
    private static final String COMPLETED_REPLY = "event: response.completed\ndata: {\"type\":\"response.completed\","
            + "\"sequence_number\":1,\"response\":" + RESPONSE_REPLY + "}\n\n";
    private static final String EMBEDDING_REPLY = "{\"object\":\"list\",\"model\":\"m\",\"data\":[{\"object\":\"embedding\","
            + "\"index\":0,\"embedding\":[0.5]}],\"usage\":{\"prompt_tokens\":7,\"total_tokens\":7}}";

    private static final ChatCompletionCreateParams CHAT_PARAMS =
            ChatCompletionCreateParams.builder().model("m").addUserMessage("Hi").build();
    private static final ResponseCreateParams RESPONSE_PARAMS =
            ResponseCreateParams.builder().model("m").input("Hi").build();
    private static final EmbeddingCreateParams EMBEDDING_PARAMS =
            EmbeddingCreateParams.builder().model("m").input("Hi").build();
    private static final UsageMetadata METADATA = UsageMetadata.builder().traceId("trace-1").build();
    private static final ReveniumConfig CONFIG =
            ReveniumConfig.builder().apiKey("test-key").baseUrl("https://api.revenium.ai").build();

    private enum Call {
        CHAT(CHAT_REPLY,
                client -> answered(client.chatCompletions().create(CHAT_PARAMS)),
                client -> answered(client.chatCompletions().create(CHAT_PARAMS, METADATA))),
        CHAT_ASYNC(CHAT_REPLY,
                client -> answered(client.chatCompletionsAsync().create(CHAT_PARAMS).join()),
                client -> answered(client.chatCompletionsAsync().create(CHAT_PARAMS, METADATA).join())),
        CHAT_STREAMED(CHUNK_REPLY,
                client -> count(client.chatCompletions().createStreaming(CHAT_PARAMS)),
                client -> count(client.chatCompletions().createStreaming(CHAT_PARAMS, METADATA))),
        CHAT_ASYNC_STREAMED(CHUNK_REPLY,
                client -> count(client.chatCompletionsAsync().createStreaming(CHAT_PARAMS)),
                client -> count(client.chatCompletionsAsync().createStreaming(CHAT_PARAMS, METADATA))),
        RESPONSES(RESPONSE_REPLY,
                client -> answered(client.responses().create(RESPONSE_PARAMS)),
                client -> answered(client.responses().create(RESPONSE_PARAMS, METADATA))),
        RESPONSES_ASYNC(RESPONSE_REPLY,
                client -> answered(client.responsesAsync().create(RESPONSE_PARAMS).join()),
                client -> answered(client.responsesAsync().create(RESPONSE_PARAMS, METADATA).join())),
        RESPONSES_STREAMED(COMPLETED_REPLY,
                client -> count(client.responses().createStreaming(RESPONSE_PARAMS)),
                client -> count(client.responses().createStreaming(RESPONSE_PARAMS, METADATA))),
        RESPONSES_ASYNC_STREAMED(COMPLETED_REPLY,
                client -> count(client.responsesAsync().createStreaming(RESPONSE_PARAMS)),
                client -> count(client.responsesAsync().createStreaming(RESPONSE_PARAMS, METADATA))),
        EMBEDDINGS(EMBEDDING_REPLY,
                client -> answered(client.embeddings().create(EMBEDDING_PARAMS)),
                client -> answered(client.embeddings().create(EMBEDDING_PARAMS, METADATA))),
        EMBEDDINGS_ASYNC(EMBEDDING_REPLY,
                client -> answered(client.embeddingsAsync().create(EMBEDDING_PARAMS).join()),
                client -> answered(client.embeddingsAsync().create(EMBEDDING_PARAMS, METADATA).join()));

        private final String reply;
        private final ToIntFunction<ReveniumInstrumentedClient> plain;
        private final ToIntFunction<ReveniumInstrumentedClient> withMetadata;

        Call(String reply,
             ToIntFunction<ReveniumInstrumentedClient> plain,
             ToIntFunction<ReveniumInstrumentedClient> withMetadata) {
            this.reply = reply;
            this.plain = plain;
            this.withMetadata = withMetadata;
        }
    }

    private final MeteringClient meteringClient = mock(MeteringClient.class);
    private OpenAIClient openai;
    private ReveniumInstrumentedClient client;

    @BeforeEach
    void setUp(WireMockRuntimeInfo server) {
        openai = OpenAIOkHttpClient.builder()
                .apiKey("test-key").baseUrl(server.getHttpBaseUrl()).maxRetries(0).build();
        client = new ReveniumInstrumentedClient(openai, CONFIG, meteringClient);
    }

    @AfterEach
    void tearDown() {
        openai.close();
    }

    @ParameterizedTest
    @EnumSource(Call.class)
    void theCallerGetsTheAnswerWhenAMethodIsMissing(Call call) {
        stubReply(call);
        doThrow(new NoSuchMethodError("missing")).when(meteringClient).send(any());

        assertThat(call.plain.applyAsInt(client)).isEqualTo(1);

        verify(meteringClient, timeout(5000)).send(any());
    }

    @ParameterizedTest
    @EnumSource(Call.class)
    void theCallerGetsTheAnswerToACallWithMetadataWhenAMethodIsMissing(Call call) {
        stubReply(call);
        doThrow(new NoSuchMethodError("missing")).when(meteringClient).send(any());

        assertThat(call.withMetadata.applyAsInt(client)).isEqualTo(1);

        assertThat(sentEvent().getTraceId()).isEqualTo("trace-1");
    }

    @ParameterizedTest
    @EnumSource(value = Call.class, mode = EnumSource.Mode.MATCH_ANY, names = ".*STREAMED")
    void theCallerGetsTheEventAndNothingIsSentWhenReadingItHitsAMissingMethod(Call call) throws Exception {
        ReveniumInstrumentedClient unreadable =
                new ReveniumInstrumentedClient(clientStreamingUnreadableEvents(), CONFIG, meteringClient);

        assertThat(call.plain.applyAsInt(unreadable)).isEqualTo(1);

        verify(meteringClient, never()).send(any());
    }

    @ParameterizedTest
    @EnumSource(value = Call.class, names = {"RESPONSES_STREAMED", "RESPONSES_ASYNC_STREAMED"})
    void nothingIsSentWhenReadingACutOffAnswerHitsAMissingMethod(Call call) throws Exception {
        ResponseStreamEvent created = ResponseStreamEvent.ofCreated(ResponseCreatedEvent.builder()
                .response(ObjectMappers.jsonMapper().readValue(RESPONSE_REPLY, Response.class))
                .sequenceNumber(0)
                .build());
        ResponseStreamEvent cutOff = ResponseStreamEvent.ofIncomplete(ResponseIncompleteEvent.builder()
                .response(responseWithUnreadableTokenDetails())
                .sequenceNumber(1)
                .build());
        ReveniumInstrumentedClient unreadable =
                new ReveniumInstrumentedClient(clientStreamingResponses(created, cutOff), CONFIG, meteringClient);

        assertThat(call.plain.applyAsInt(unreadable)).isEqualTo(2);

        verify(meteringClient, never()).send(any());
    }

    @Test
    void anOutOfMemoryErrorStillReachesTheCaller() {
        stubReply(Call.CHAT);
        doThrow(new OutOfMemoryError("synthetic")).when(meteringClient).send(any());

        assertThatThrownBy(() -> Call.CHAT.plain.applyAsInt(client)).isInstanceOf(OutOfMemoryError.class);
    }

    @ParameterizedTest
    @EnumSource(value = Call.class, names = {"EMBEDDINGS", "EMBEDDINGS_ASYNC"})
    void recordsAnEmbedding(Call call) {
        stubReply(call);

        call.plain.applyAsInt(client);

        MeteringEvent event = sentEvent();
        assertThat(event.getModel()).isEqualTo("m");
        assertThat(event.getInputTokenCount()).isEqualTo(7);
        assertThat(event.getTotalTokenCount()).isEqualTo(7);
    }

    private static void stubReply(Call call) {
        stubFor(post(anyUrl()).willReturn(aResponse()
                .withHeader("Content-Type", call.reply.startsWith("{") ? "application/json" : "text/event-stream")
                .withBody(call.reply)));
    }

    private MeteringEvent sentEvent() {
        ArgumentCaptor<MeteringEvent> event = ArgumentCaptor.forClass(MeteringEvent.class);
        verify(meteringClient, timeout(5000)).send(event.capture());
        return event.getValue();
    }

    private static OpenAIClient clientStreamingUnreadableEvents() throws Exception {
        ChatCompletionChunk chunk = mock(ChatCompletionChunk.class, invocation -> {
            throw new NoSuchMethodError("missing");
        });
        StreamResponse<ChatCompletionChunk> chunks = streamOf(chunk);
        AsyncStreamResponse<ChatCompletionChunk> asyncChunks = asyncStreamOf(chunk);
        OpenAIClient openai = clientStreamingResponses(completedEventWithUnreadableTokenDetails());
        when(openai.chat().completions()
                .createStreaming(any(ChatCompletionCreateParams.class), any(RequestOptions.class))).thenReturn(chunks);
        when(openai.async().chat().completions()
                .createStreaming(any(ChatCompletionCreateParams.class), any(RequestOptions.class))).thenReturn(asyncChunks);
        return openai;
    }

    private static OpenAIClient clientStreamingResponses(ResponseStreamEvent... streamed) {
        StreamResponse<ResponseStreamEvent> events = streamOf(streamed);
        AsyncStreamResponse<ResponseStreamEvent> asyncEvents = asyncStreamOf(streamed);

        OpenAIClient openai = mock(OpenAIClient.class, RETURNS_DEEP_STUBS);
        when(openai.responses()
                .createStreaming(any(ResponseCreateParams.class), any(RequestOptions.class))).thenReturn(events);
        when(openai.async().responses()
                .createStreaming(any(ResponseCreateParams.class), any(RequestOptions.class))).thenReturn(asyncEvents);
        return openai;
    }

    private static ResponseStreamEvent completedEventWithUnreadableTokenDetails() throws Exception {
        return ResponseStreamEvent.ofCompleted(ResponseCompletedEvent.builder()
                .response(responseWithUnreadableTokenDetails())
                .sequenceNumber(1)
                .build());
    }

    private static Response responseWithUnreadableTokenDetails() throws Exception {
        Response response = ObjectMappers.jsonMapper().readValue(RESPONSE_REPLY, Response.class);
        ResponseUsage usage = mock(ResponseUsage.class, withSettings()
                .spiedInstance(response.usage().orElseThrow())
                .defaultAnswer(invocation -> {
                    if (invocation.getMethod().getName().endsWith("inputTokensDetails")) {
                        throw new NoSuchMethodError("missing");
                    }
                    return invocation.callRealMethod();
                }));
        return response.toBuilder().usage(usage).build();
    }

    @SafeVarargs
    @SuppressWarnings("unchecked")
    private static <T> StreamResponse<T> streamOf(T... events) {
        StreamResponse<T> stream = mock(StreamResponse.class);
        when(stream.stream()).thenReturn(Stream.of(events));
        return stream;
    }

    @SafeVarargs
    @SuppressWarnings("unchecked")
    private static <T> AsyncStreamResponse<T> asyncStreamOf(T... events) {
        AsyncStreamResponse<T> stream = mock(AsyncStreamResponse.class);
        when(stream.subscribe(any(), any())).thenAnswer(invocation -> {
            AsyncStreamResponse.Handler<T> handler = invocation.getArgument(0);
            Stream.of(events).forEach(handler::onNext);
            handler.onComplete(Optional.empty());
            return stream;
        });
        return stream;
    }

    private static int answered(Object answer) {
        return answer == null ? 0 : 1;
    }

    private static int count(StreamResponse<?> stream) {
        AtomicInteger events = new AtomicInteger();
        try (stream) {
            stream.stream().forEach(event -> events.incrementAndGet());
        }
        return events.get();
    }

    private static <T> int count(AsyncStreamResponse<T> stream) {
        AtomicInteger events = new AtomicInteger();
        CompletableFuture<Optional<Throwable>> completed = new CompletableFuture<>();
        stream.subscribe(new AsyncStreamResponse.Handler<T>() {
            @Override
            public void onNext(T event) {
                events.incrementAndGet();
            }

            @Override
            public void onComplete(Optional<Throwable> error) {
                completed.complete(error);
            }
        });
        assertThat(completed).succeedsWithin(Duration.ofSeconds(5)).isEqualTo(Optional.empty());
        return events.get();
    }
}
