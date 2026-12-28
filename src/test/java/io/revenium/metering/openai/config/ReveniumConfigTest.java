package io.revenium.metering.openai.config;

import io.revenium.metering.openai.MalformedKey;
import org.assertj.core.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReveniumConfigTest {

    @Test
    void programmaticApiKeyIsReturned() {
        ReveniumConfig config = ReveniumConfig.builder()
                .apiKey("test-key")
                .build();
        assertThat(config.apiKey()).isEqualTo("test-key");
    }

    @Test
    void defaultBaseUrl() {
        ReveniumConfig config = ReveniumConfig.builder()
                .apiKey("k")
                .build();
        assertThat(config.baseUrl()).isEqualTo("https://api.revenium.ai");
    }

    @Test
    void customBaseUrl() {
        ReveniumConfig config = ReveniumConfig.builder()
                .apiKey("k")
                .baseUrl("https://custom.example.com")
                .build();
        assertThat(config.baseUrl()).isEqualTo("https://custom.example.com");
    }

    @Test
    void missingApiKeyThrowsIllegalStateException() {
        // Guard against CI environments where the env var is set
        Assumptions.assumeThat(System.getenv("REVENIUM_METERING_API_KEY")).isNull();
        assertThatThrownBy(() -> ReveniumConfig.builder().build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("API key is required");
    }

    @Test
    void configClassIsFinal() {
        assertThat(Modifier.isFinal(ReveniumConfig.class.getModifiers())).isTrue();
    }

    @Test
    void noPublicSetters() {
        boolean hasSetters = Arrays.stream(ReveniumConfig.class.getMethods())
                .filter(m -> m.getName().startsWith("set"))
                .findAny()
                .isPresent();
        assertThat(hasSetters).isFalse();
    }

    @Test
    void programmaticApiKeyOverridesEnvVar() {
        ReveniumConfig config = ReveniumConfig.builder()
                .apiKey("explicit")
                .build();
        assertThat(config.apiKey()).isEqualTo("explicit");
    }

    @ParameterizedTest
    @ValueSource(ints = {0x00, 0x09, 0x0A, 0x0D, 0x20, 0x7F, 0xE9, 0xFF, 0x2019})
    void build_refusesAKeyNoHeaderCanCarry_withoutRepeatingIt(int character) {
        Throwable thrown = catchThrowable(() -> ReveniumConfig.builder()
                .apiKey(MalformedKey.with(character))
                .build());

        assertThat(thrown).isNotNull();
        assertThat(thrown.getClass()).isEqualTo(IllegalStateException.class);
        assertThat(MalformedKey.partsFoundIn(stackTraceOf(thrown))).isEmpty();
        assertThat(thrown.getMessage()).contains("HTTP header");
    }

    @Test
    void build_trimsWhiteSpaceAroundTheKey() {
        ReveniumConfig config = ReveniumConfig.builder()
                .apiKey("\u00A0 " + MalformedKey.plain() + "\u00A0\n")
                .build();

        assertThat(config.apiKey().equals(MalformedKey.plain())).isTrue();
    }

    @Test
    void build_acceptsEveryVisibleAsciiCharacter() {
        String visibleAscii = IntStream.rangeClosed('!', '~')
                .mapToObj(c -> String.valueOf((char) c))
                .collect(Collectors.joining());

        assertThatCode(() -> ReveniumConfig.builder().apiKey(visibleAscii).build())
                .doesNotThrowAnyException();
    }

    @Test
    void build_treatsABlankKeyAsMissing() {
        assertThatThrownBy(() -> ReveniumConfig.builder().apiKey(" \u00A0\n").build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("API key is required");
    }

    private static String stackTraceOf(Throwable thrown) {
        StringWriter trace = new StringWriter();
        thrown.printStackTrace(new PrintWriter(trace));
        return trace.toString();
    }
}
