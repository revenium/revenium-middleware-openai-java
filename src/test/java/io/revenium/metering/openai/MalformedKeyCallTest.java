package io.revenium.metering.openai;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import io.revenium.metering.openai.config.ReveniumConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;

import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;

@WireMockTest
class MalformedKeyCallTest {

    private static final String COMPLETION =
            "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":0,\"model\":\"gpt-4o\","
            + "\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"logprobs\":null,"
            + "\"message\":{\"role\":\"assistant\",\"content\":\"hello\",\"refusal\":null}}],"
            + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}";

    private static Stream<String> keyWithALineBreak() {
        return Stream.of(MalformedKey.with('\n'));
    }

    @ParameterizedTest(name = "[{index}]")
    @NullAndEmptySource
    @MethodSource("keyWithALineBreak")
    void chatCompletion_withAKeyThatCannotBeSent_completes_unmetered(
            String configuredKey, WireMockRuntimeInfo wm) {
        assertCompletesUnmetered(ReveniumConfig.builder().apiKey(configuredKey), wm);
    }

    @Test
    void chatCompletion_withNoKeyAnywhere_completes_unmetered(WireMockRuntimeInfo wm) {
        EnvironmentKey.assumeNotSet();
        assertCompletesUnmetered(ReveniumConfig.builder(), wm);
    }

    private static void assertCompletesUnmetered(ReveniumConfig.Builder revenium, WireMockRuntimeInfo wm) {
        stubFor(post(urlEqualTo("/openai/chat/completions")).willReturn(okJson(COMPLETION)));
        OpenAIClient openai = OpenAIOkHttpClient.builder()
                .apiKey("openai-test-key")
                .baseUrl(wm.getHttpBaseUrl() + "/openai")
                .build();
        AtomicReference<ChatCompletion> completion = new AtomicReference<>();

        String logged = CapturedLog.during(() -> {
            ReveniumConfig config = revenium.baseUrl(wm.getHttpBaseUrl()).build();
            try (ReveniumInstrumentedClient client = ReveniumOpenAIMiddleware.wrap(openai, config)) {
                completion.set(client.chatCompletions().create(ChatCompletionCreateParams.builder()
                        .model("gpt-4o")
                        .addUserMessage("hi")
                        .build()));
            }
        });

        assertThat(completion.get().choices().get(0).message().content()).contains("hello");
        verify(0, anyRequestedFor(urlPathMatching("/meter/.*")));
        assertThat(CapturedLog.warningsIn(logged)).isEqualTo(1);
        assertThat(MalformedKey.partsFoundIn(logged)).isEmpty();
    }
}
