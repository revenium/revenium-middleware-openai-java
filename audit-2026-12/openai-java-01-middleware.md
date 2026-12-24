# Findings: openai-java-01-middleware

Worker: openai-java-01-middleware. Lane: the Java OpenAI middleware. Started: 2026-12-24 11:39 MST. Snapshot: revenium/revenium-middleware-openai-java 51bf815bf17d1a289bacffa4d359b6ae950cb129.

## RESUME
Last completed: all of src/main, sampled tests, self-check. Next: nothing. Open threads: none.

## Coverage
- Scope: src/, 46 files, 9689 lines. Main code is 26 files, 4108 lines, one shard, read by me without subagents.
- Read in full: every file under src/main (folders config, model, provider, provider/extraction, transport, wrapper and the two root classes); README.md, CLAUDE.md, build.gradle.kts.
- Skimmed: src/test, by search, with close reading of MeteringClientTest and AzureModelResolverTest and parts of the stream wrapper tests; .github/workflows/secret-scan.yml, gradlew, .gitignore.
- Not read: the remaining test bodies (sampling was asked for); scripts/ci (secret scan tooling, outside src).
- Convention documents read: CLAUDE.md, README.md.
- Smaller items seen and dropped: 11.
- security items seen and withheld: 2.
- Heat: 0 commits to src in the last 90 days, from full history, so findings are ranked by customer impact. The authors listed are the all-time authors of src.
- Out of scope, one line each: the README install snippets name version 0.1.0 while the build is 0.1.6, and the metadata example uses names introduced after the first release; the README provider table says "localhost, other" means OLLAMA while the code falls back to OPENAI.
- Decisions I made without asking: the OpenAI SDK source was not opened, because the rules allow reading code only from this clone, so claims that depend on SDK internals are marked in their finding. The missing CI build is reported although its files sit outside src, because the lane asks for missing checks. The two linked Azure bugs are separate findings because each has its own cause, but they must ship together. Dropping events without blocking the caller is documented as deliberate, so the finding is about visibility and retry, not about the choice itself.

## Findings

### A-openai-java-01-middleware-01: The metering payload is assembled by hand in seven places, and the copies already disagree
- kind: Improvement
- type: Duplication that has drifted
- payoff: Fewer defects
- bucket: Planned project
- benefit: High
- risk: Medium
- size: Medium
- confidence: CONFIRMED
- where: revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ChatCompletionUsageExtractor.java:108; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/EmbeddingUsageExtractor.java:69; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ResponseUsageExtractor.java:117; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringStreamResponse.java:223; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncStreamResponse.java:254; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseStreamResponse.java:234; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncResponseStreamResponse.java:195; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ResponseUsageExtractor.java:168; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseStreamResponse.java:278; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncResponseStreamResponse.java:230; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ChatCompletionUsageExtractor.java:128; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseStreamResponse.java:163; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncResponseStreamResponse.java:113
- occurrences: 7 payload builders, counted by `grep -rnF "MeteringEvent.Builder builder = MeteringEvent.builder()" src/main | wc -l`; 7 metadata mappings, counted by `grep -rnF "builder.traceId(" src/main | wc -l`; 3 status mappers, counted by `grep -rnF "mapResponseStatus(String status)" src/main | wc -l`
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
Cost today: Every new field, stop reason or fix has to be made up to seven times, and a missed copy means customers see different data depending on which call style they use. It has already happened: prompt and answer text is recorded only for non-streaming chat calls, never for streaming chat or the Responses API; and a failed or cut-off Responses stream takes its model name from the final event in the async version but not in the sync one. The code itself records that the same mistake (cache and reasoning tokens missed at some call sites) recurred across six implementations for this reason.
Proposed change: Create one package-private event assembler that takes provider, metadata, model, a small token-count holder, stop reason, timings and a streamed flag, and returns the event. It owns the Azure name lookup, provider string, metadata copy and the single Responses status mapper. Move the three extractors onto it first, since their tests are the most thorough, then the four stream wrappers. After that, share one chunk observer between the sync and async chat streams and one event observer between the two Responses streams. Finally decide explicitly whether content capture should apply to every path or to none.
Risk reason: Behaviour stays the same for the pure merge; aligning the drifted parts changes what is sent. No public class has to change, since the stream wrappers are package-private and the extractors keep their signatures. Token, stop reason and metadata mapping are well covered by existing tests; content capture has no tests.
Size reason: About 8 main files, plus one parametrised test that runs all six paths against the same expectations.
Evidence:
> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/UsageDetailsExtractor.java:13
>  * (BACK-1873, BACK-1919, BACK-1920, BACK-1925, BACK-2391, BACK-2409); every occurrence traced
>  * back to the extraction logic being duplicated per call site instead of shared. All six
>  * metering paths in this middleware ({@link ChatCompletionUsageExtractor},
>  * {@link ResponseUsageExtractor}, and the four streaming wrappers) route through here.

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ChatCompletionUsageExtractor.java:128
>                 builder.inputMessages(extractInputMessages(params));
>                 builder.systemPrompt(extractSystemPrompt(params));

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseStreamResponse.java:163
>                 if (event.isFailed()) {
>                     statusStr[0] = "failed";
>                 }
>                 if (event.isIncomplete()) {
>                     statusStr[0] = "incomplete";
>                 }

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncResponseStreamResponse.java:111
>                     if (event.isFailed()) {
>                         statusRef[0] = "failed";
>                         if (modelRef[0] == null) {
>                             event.failed().ifPresent(failedEvent ->
>                                     modelRef[0] = failedEvent.response().model().asString());
>                         }
>                     }

### A-openai-java-01-middleware-02: Nothing in the pipeline compiles the library or runs its tests, and a fresh clone lacks the file its build script needs
- kind: Improvement
- type: Missing guardrails
- payoff: Fewer defects
- bucket: Guardrail
- benefit: High
- risk: Low
- size: Small
- confidence: CONFIRMED
- where: revenium-middleware-openai-java:.github/workflows/secret-scan.yml:1; revenium-middleware-openai-java:.github/workflows/secret-scan.yml:21; revenium-middleware-openai-java:.gitignore:6; revenium-middleware-openai-java:gradlew:216; revenium-middleware-openai-java:build.gradle.kts:13
- occurrences: 1 workflow file, counted by `ls .github/workflows | wc -l`; its only job is the secret scan
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
Cost today: A change that breaks billing figures, or does not compile, can be merged with a green check. There are more than 5,000 lines of tests, and they protect nothing unless somebody remembers to run them. The documented build command also cannot work on a fresh clone, because the build launcher is deliberately left out of the repository.
Proposed change: Commit the Gradle wrapper jar (remove its ignore rule) and add a workflow for pull requests and main that runs `./gradlew build` on JDK 17, with wrapper validation. Then set `options.release = 11` for main compilation: today only source and target compatibility are set while compiling on a 17 toolchain, so a call to a Java 12+ API would compile and then crash for Java 11 customers. Run the test task on a Java 11 launcher as well. Make the check required.
Risk reason: No runtime behaviour changes. The release flag can only turn a hidden incompatibility into a build error.
Size reason: One new workflow, one binary, two small edits to build files.
Evidence:
> revenium-middleware-openai-java:.github/workflows/secret-scan.yml:1
> name: Secret Scan (gitleaks)

> revenium-middleware-openai-java:.github/workflows/secret-scan.yml:21
> jobs:
>   gitleaks:
>     name: Scan for committed secrets

> revenium-middleware-openai-java:.gitignore:6
> gradle/wrapper/gradle-wrapper.jar

> revenium-middleware-openai-java:gradlew:216
>         -jar "$APP_HOME/gradle/wrapper/gradle-wrapper.jar" \

> revenium-middleware-openai-java:build.gradle.kts:13
>     sourceCompatibility = JavaVersion.VERSION_11
>     targetCompatibility = JavaVersion.VERSION_11

### A-openai-java-01-middleware-03: Usage events are lost on any hiccup, with no retry, no count and no warning when the queue overflows
- kind: Improvement
- type: Failure handling
- payoff: Safer operation
- bucket: Planned project
- benefit: High
- risk: Medium
- size: Medium
- confidence: CONFIRMED
- where: revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/transport/MeteringClient.java:115; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/transport/MeteringClient.java:118; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/transport/MeteringClient.java:132; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/transport/MeteringClient.java:185; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/model/MeteringEvent.java:173
- occurrences: 4 places where an event is dropped, by reading MeteringClient.java; `transactionId` is never set by main code, checked with `grep -rn "transactionId(" src/main`, which shows only the builder method
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
Cost today: If Revenium restarts, rate limits or is slow for a few seconds, the usage from that window disappears for good and the customer is under-billed. Two background workers with a 5 second limit per request can clear about 24 events a minute while Revenium is hanging; after 1,000 are waiting, the rest are thrown away with a message most applications never show. Up to 1,000 more go at shutdown without any message. Neither the customer nor support can tell that anything is missing.
Proposed change: Dropping instead of blocking is a documented choice and should stay. Around it: (1) set the existing transaction id on every event, from the OpenAI response id or a UUID, and confirm that the backend deduplicates on it; (2) then retry connection errors, 429 and 5xx a small fixed number of times with backoff; (3) log a rate-limited WARN with a running total when events are discarded, including those abandoned by the forced shutdown; (4) expose sent, failed and dropped counts on the instrumented client.
Risk reason: Adds retries and log lines; the caller path is unchanged. Retrying before the transaction id is in place could double count, so the order matters. Send, failure and close paths have tests, but nothing tests overflow.
Size reason: One main file for the transport, small edits where events are built, and new WireMock tests.
Evidence:
> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/transport/MeteringClient.java:114
>             if (response.statusCode() != 201) {
>                 log.warn("Metering failed: {} for model {}", response.statusCode(), event.getModel());
>             }
>         } catch (Exception ex) {
>             log.warn("Metering failed: {} for model {}", ex.getMessage(), event.getModel());
>         }

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/transport/MeteringClient.java:132
>             if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
>                 executor.shutdownNow();
>             }

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/transport/MeteringClient.java:175
>                 2,
>                 2,
>                 0L,
>                 TimeUnit.MILLISECONDS,
>                 new ArrayBlockingQueue<>(1000),

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/model/MeteringEvent.java:173
>         private String transactionId;

### A-openai-java-01-middleware-04: Several supported ways of calling the wrapped client silently skip metering
- kind: Improvement
- type: Failure handling
- payoff: Safer operation
- bucket: Planned project
- benefit: High
- risk: High
- size: Medium
- confidence: CONFIRMED
- where: revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionService.java:194; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionServiceAsync.java:205; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringEmbeddingService.java:126; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringEmbeddingServiceAsync.java:134; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseService.java:209; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseServiceAsync.java:184; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionService.java:185; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionServiceAsync.java:196; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringEmbeddingService.java:117; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringEmbeddingServiceAsync.java:125; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseService.java:200; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseServiceAsync.java:179; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseService.java:173; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseServiceAsync.java:156
- occurrences: 14: 6 by `grep -rnF "return delegate.withOptions(modifier)" src/main | wc -l`, 6 by `grep -rnF "return delegate.withRawResponse()" src/main | wc -l`, 2 by `grep -rnF "return delegate.compact(params, requestOptions)" src/main | wc -l`
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
Cost today: A customer who sets a timeout through the standard per-client options gets an ordinary, unwrapped client back, and every call after that is free as far as Revenium knows. The same goes for raw-response calls and for conversation compaction, which also runs a model. The README promises automatic metering and lists none of these gaps; they appear only in code comments. In addition, the calls that accept business metadata accept no request options, so a customer who needs both a per-request timeout and cost attribution has no metered way to get them.
Proposed change: First make `withOptions` return a new metering wrapper around the modified delegate in all six services, keeping the provider. Next add overloads that accept request options together with metadata. Then decide whether compaction and raw responses should be metered; until they are, log one WARN on first use and list the gaps in the README.
Risk reason: Customer-visible: calls that were unmetered start to be billed, so it needs a release note. It adds to the public API but removes nothing. Current tests assert that raw responses are passed straight through; none cover `withOptions`.
Size reason: Six service classes with the same edit in each, plus tests and README text.
Evidence:
> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionService.java:193
>     public ChatCompletionService withOptions(Consumer<ClientOptions.Builder> modifier) {
>         return delegate.withOptions(modifier);
>     }

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionService.java:138
>     public StreamResponse<ChatCompletionChunk> createStreaming(
>             ChatCompletionCreateParams params, UsageMetadata metadata) {
>         ChatCompletionCreateParams enriched = injectStreamUsage(params);
>         long requestTime = System.currentTimeMillis();
>         StreamResponse<ChatCompletionChunk> raw = delegate.createStreaming(enriched, RequestOptions.none());

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseService.java:172
>     public CompactedResponse compact(ResponseCompactParams params, RequestOptions requestOptions) {
>         return delegate.compact(params, requestOptions);
>     }

### A-openai-java-01-middleware-05: The library claims support for every 4.x OpenAI SDK but is checked against one version, and a mismatch would break the customer's call
- kind: Improvement
- type: Missing guardrails
- payoff: Safer operation
- bucket: Guardrail
- benefit: Medium
- risk: Low
- size: Small
- confidence: PLAUSIBLE
- where: revenium-middleware-openai-java:build.gradle.kts:66; revenium-middleware-openai-java:build.gradle.kts:68; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionService.java:51; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionService.java:92; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionServiceAsync.java:94; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseService.java:6; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseService.java:91
- occurrences: 16 handlers catch only Exception around metering, counted by `grep -rn "catch (Exception e) {" src/main/java/io/revenium/metering/openai/wrapper | grep -v "^.*StreamResponse.java" | wc -l` (12) plus the 4 final handlers in the stream wrappers; none catch LinkageError
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
Cost today: Customers bring their own version of the OpenAI library. Our wrappers implement its interfaces directly, so a method added, removed or renamed in another 4.x release only shows up when a customer runs it. The safety net does not cover this case: a missing method or class is raised as a Java Error, which the handlers do not catch, so the customer would lose an answer they have already paid OpenAI for. What is inferred: no specific failing SDK version was identified.
Proposed change: Add a CI matrix that compiles and runs the tests against the oldest supported 4.x version, 4.20.0 and the latest. State the tested range in the README in place of "4.x". In the metering handlers, also catch LinkageError and log it once at WARN, so that an incompatible version costs metering and not the customer's request.
Risk reason: Catching LinkageError only changes a case that currently crashes. The matrix does not touch the shipped code.
Size reason: One CI matrix, a version property in the build file, and small handler edits, fewer if the shared assembler is done first.
Evidence:
> revenium-middleware-openai-java:build.gradle.kts:66
>     compileOnly("com.openai:openai-java:4.20.0")
> 
>     testImplementation("com.openai:openai-java:4.20.0")

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionService.java:51
> public final class MeteringChatCompletionService implements ChatCompletionService {

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionService.java:92
>         } catch (Exception e) {
>             log.warn("Metering failed for chat create: {}", e.getMessage());
>         }

### A-openai-java-01-middleware-06: Tests around calculated figures either cannot fail or lock in the wrong answer
- kind: Improvement
- type: Test debt
- payoff: Fewer defects
- bucket: Quick win
- benefit: Medium
- risk: Low
- size: Small
- confidence: CONFIRMED
- where: revenium-middleware-openai-java:src/test/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionServiceTest.java:382; revenium-middleware-openai-java:src/test/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionServiceAsyncTest.java:407; revenium-middleware-openai-java:src/test/java/io/revenium/metering/openai/wrapper/MeteringResponseStreamResponseTest.java:274; revenium-middleware-openai-java:src/test/java/io/revenium/metering/openai/wrapper/MeteringResponseStreamResponseTest.java:298; revenium-middleware-openai-java:src/test/java/io/revenium/metering/openai/wrapper/MeteringAsyncResponseStreamResponseTest.java:388; revenium-middleware-openai-java:src/test/java/io/revenium/metering/openai/provider/AzureModelResolverTest.java:25
- occurrences: 5 time-to-first-token assertions, counted by `grep -rnF "getTimeToFirstToken()).isGreaterThanOrEqualTo(0L)" src/test | wc -l`; 0 tests of content capture, counted by `grep -rnE "inputMessages|systemPrompt|outputResponse" src/test | wc -l`; 0 wrapper tests with an Azure address
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
Cost today: The tests give confidence they have not earned. The time-to-first-token tests pass even if the value is never captured, because the fallback is also zero. One test asserts that the cheap mini model is reported as the full-price model. The prompt and answer capture has no tests, and no test wraps a client pointed at Azure, which is why the provider bug below went unnoticed.
Proposed change: Use a controllable clock or delayed chunk so the time-to-first-token tests assert a positive value. Correct the mini expectation together with the resolver fix. Add tests for prompt capture with special characters and structured content, and one end-to-end test per provider that wraps a client with that provider's address and checks the payload.
Risk reason: Tests only. Some new tests will fail until the related bugs in this file are fixed.
Size reason: About 6 test files.
Evidence:
> revenium-middleware-openai-java:src/test/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionServiceTest.java:382
>         assertThat(eventCaptor.getValue().getTimeToFirstToken()).isGreaterThanOrEqualTo(0L);

> revenium-middleware-openai-java:src/test/java/io/revenium/metering/openai/provider/AzureModelResolverTest.java:23
>     void resolveGpt4oMiniDeployment() {
>         assertThat(AzureModelResolver.resolve("gpt-4o-mini-deploy"))
>                 .isEqualTo("gpt-4o");
>     }

### A-openai-java-01-middleware-07: Azure and Ollama are never detected, because the detector is given Revenium's address instead of OpenAI's
- kind: Bug
- type: Test debt
- payoff: Fewer defects
- bucket: Planned project
- benefit: High
- risk: High
- size: Small
- confidence: CONFIRMED
- where: revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionService.java:72; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionServiceAsync.java:71; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringEmbeddingService.java:57; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringEmbeddingServiceAsync.java:59; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseService.java:71; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseServiceAsync.java:61; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/config/ReveniumConfig.java:60; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/ProviderDetector.java:53
- occurrences: 6, counted by `grep -rnF "ProviderDetector.detect(config.baseUrl())" src/main | wc -l`
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
- likelihood: Normal use
- impact: Serious
Cost today: Every Azure OpenAI and Ollama customer is reported as plain OpenAI. Free local models can be priced as paid ones, Azure spend cannot be separated, and the advertised Azure model matching never runs.
Proposed change: Detect the provider once when the client is wrapped, from the OpenAI client's own address, and pass the provider into the six wrappers. Confirm how the supported SDK versions expose that address; if they do not do so cleanly, add an explicit provider setting to the configuration. Fix the Azure name matching (next bug but one) in the same release, because this fix switches it on.
Risk reason: Changes the provider and possibly the model on live events, so it affects cost figures. The wrapper constructors are public, so keep the old ones. No test covers it today.
Size reason: Six constructors, the container class and new tests.
Failure scenario: A customer wraps a client pointed at https://acme.openai.azure.com and keeps the default configuration. `config.baseUrl()` is https://api.revenium.ai, which matches no rule, so the detector returns OPENAI. Every event carries provider "openai". The reverse also happens: setting the Revenium address to a localhost proxy labels all real OpenAI traffic as "ollama".
Evidence:
> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionService.java:72
>         this.provider = ProviderDetector.detect(config.baseUrl());

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/config/ReveniumConfig.java:60
>         private String baseUrl = "https://api.revenium.ai";

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/ProviderDetector.java:53
>         return Provider.OPENAI; // D-03: unknown defaults to OPENAI

### A-openai-java-01-middleware-08: Responses streams that end cut off or failed are sent with no token counts
- kind: Bug
- type: Failure handling
- payoff: Fewer defects
- bucket: Quick win
- benefit: High
- risk: Low
- size: Small
- confidence: CONFIRMED
- where: revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseStreamResponse.java:144; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseStreamResponse.java:166; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncResponseStreamResponse.java:93; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncResponseStreamResponse.java:118
- occurrences: 2 wrappers, by reading both Responses stream wrappers; usage is read only inside the `isCompleted()` branch in each
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
- likelihood: Normal use
- impact: Serious
Cost today: When an answer is cut off at the length limit, OpenAI charges for all of it, and these are often the longest answers. Revenium receives the event with no tokens, so the cost shows as zero or unknown. The same request without streaming is counted correctly.
Proposed change: Handle completed, incomplete and failed events the same way: each carries the full response object, so read model, status and usage from it in one shared helper used by both the sync and async wrappers.
Risk reason: Previously empty token counts become filled in, so reported cost rises to the true value. Existing tests cover the stop reason for these events but not the tokens.
Size reason: Two files and their tests.
Failure scenario: A streaming Responses call with max_output_tokens = 500 hits the limit. The stream ends with an incomplete event whose response carries usage. The wrapper only sets the status to "incomplete", so the event goes out as TOKEN_LIMIT with input, output, total, cached and reasoning tokens all missing.
Evidence:
> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseStreamResponse.java:144
>                 if (event.isCompleted()) {
>                     ResponseCompletedEvent completedEvent = event.completed().get();
>                     Response r = completedEvent.response();
>                     model[0] = r.model().asString(); // override with confirmed value
>                     r.usage().ifPresent(u -> {
>                         inputTokens[0] = u.inputTokens();
>                         outputTokens[0] = u.outputTokens();
>                         totalTokens[0] = u.totalTokens();

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseStreamResponse.java:166
>                 if (event.isIncomplete()) {
>                     statusStr[0] = "incomplete";
>                 }

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncResponseStreamResponse.java:118
>                     if (event.isIncomplete()) {
>                         statusRef[0] = "incomplete";
>                         if (modelRef[0] == null) {
>                             event.incomplete().ifPresent(incompleteEvent ->
>                                     modelRef[0] = incompleteEvent.response().model().asString());
>                         }
>                     }

### A-openai-java-01-middleware-09: Azure name matching turns cheaper and newer models into the wrong model
- kind: Bug
- type: Test debt
- payoff: Fewer defects
- bucket: Planned project
- benefit: High
- risk: High
- size: Small
- confidence: CONFIRMED
- where: revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/AzureModelResolver.java:40; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/AzureModelResolver.java:44; revenium-middleware-openai-java:src/test/java/io/revenium/metering/openai/provider/AzureModelResolverTest.java:25; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ChatCompletionUsageExtractor.java:102; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/EmbeddingUsageExtractor.java:63; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ResponseUsageExtractor.java:111; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringStreamResponse.java:209; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncStreamResponse.java:240; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseStreamResponse.java:220; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncResponseStreamResponse.java:187
- occurrences: 2 faulty rules, applied at 7 call sites, counted by `grep -rnF "AzureModelResolver.resolve(" src/main | wc -l`
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: BACK-2298
- likelihood: Unusual input or setup
- impact: Serious
Cost today: GPT-4o mini usage would be priced as full GPT-4o, more than ten times too high, and GPT-4.1 models would be priced as the much dearer original GPT-4. Correct names returned by Azure are damaged too, not just custom deployment names. Today this is hidden, because Azure is never detected; fixing that bug alone would expose it.
Proposed change: Return names that already are a known model name, with or without a date suffix, unchanged. Add specific rules for the mini, nano, 4.1 and other current families ahead of the broad ones, and let an unrecognised variant pass through instead of falling back to a parent model. Correct the test that expects the wrong value. Ship together with the provider detection fix.
Risk reason: Changes the model on Azure events, which drives money. The class is public but its signature stays. Tests exist but assert the current wrong result for mini.
Size reason: One class and its test.
Failure scenario: `AzureModelResolver.resolve("gpt-4o-mini-2024-07-18")` returns "gpt-4o", and `resolve("gpt-4.1-mini")` returns "gpt-4". Any event whose provider is AZURE carries that model. With current detection this needs a Revenium address containing .openai.azure.com, or a direct call to the public extractors; it becomes normal use for all Azure customers once detection is fixed.
Evidence:
> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/AzureModelResolver.java:40
>             entry(Pattern.compile("(?i)gpt[-_]?4[-_]?o(?:[-_]mini)?"), "gpt-4o"),

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/AzureModelResolver.java:44
>             entry(Pattern.compile("(?i)gpt[-_]?4(?!o)"), "gpt-4"),

> revenium-middleware-openai-java:src/test/java/io/revenium/metering/openai/provider/AzureModelResolverTest.java:24
>         assertThat(AzureModelResolver.resolve("gpt-4o-mini-deploy"))
>                 .isEqualTo("gpt-4o");

### A-openai-java-01-middleware-10: Each wrapped client is kept in memory for the life of the application, even after it is closed
- kind: Bug
- type: Failure handling
- payoff: Safer operation
- bucket: Quick win
- benefit: High
- risk: Low
- size: Small
- confidence: CONFIRMED
- where: revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/transport/MeteringClient.java:65; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/transport/MeteringClient.java:71; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/transport/MeteringClient.java:129
- occurrences: 1, counted by `grep -rn "addShutdownHook" src/main | wc -l`; 0 matches for `grep -rn "removeShutdownHook" src/main`
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
- likelihood: Unusual input or setup
- impact: Serious
Cost today: The README shows wrapping the client inside a block that closes it afterwards. An application that does this per request leaks memory and very likely one thread every time, until it runs out and stops serving its own customers.
Proposed change: Keep a reference to the shutdown hook and remove it in `close()`, ignoring the exception raised if the JVM is already shutting down. Make `close()` safe to call twice. Say in the README that one wrapped client should live as long as the application.
Risk reason: No change to metering. The drain at shutdown still works for clients that were not closed. Close has a test, but not for repeated wrapping.
Size reason: One file and one test.
Failure scenario: A web handler wraps the client in try-with-resources on each request. After 10,000 requests there are 10,000 registered hooks, each holding its MeteringClient and HttpClient. The JDK HttpClient has no close method in Java 11 and its selector thread stops only once the client is garbage collected, which the hook prevents (the thread part is from knowledge of the JDK, not tested here). The application ends with an out of memory or "unable to create native thread" error.
Evidence:
> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/transport/MeteringClient.java:65
>         this.httpClient = HttpClient.newBuilder()
>                 .connectTimeout(Duration.ofSeconds(5))
>                 .build();
>         this.executor = buildExecutor();
> 
>         // Best-effort drain on JVM shutdown for users who don't call close() explicitly (D-17)
>         Runtime.getRuntime().addShutdownHook(new Thread(this::closeQuietly, "revenium-shutdown"));

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/transport/MeteringClient.java:129
>     public void close() {
>         executor.shutdown();
>         try {
>             if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
>                 executor.shutdownNow();
>             }

### A-openai-java-01-middleware-11: Wrapping the client adds an extra empty chunk to chat streams, which can crash the customer's own code
- kind: Bug
- type: Failure handling
- payoff: Safer operation
- bucket: Planned project
- benefit: High
- risk: Medium
- size: Medium
- confidence: CONFIRMED
- where: revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionService.java:213; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionServiceAsync.java:224; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringStreamResponse.java:113; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncStreamResponse.java:143
- occurrences: 2 request rewrites, counted by `grep -rnF "params.toBuilder().streamOptions(streamOptions).build()" src/main | wc -l`; both stream wrappers pass every chunk on
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
- likelihood: Normal use
- impact: Serious
Cost today: The product promise is no change to application logic. A customer whose streaming code reads the first choice of each chunk, a very common pattern, can see it fail at the end of every answer as soon as they add Revenium.
Proposed change: When the middleware itself asked for usage, read the usage from the final chunk and do not hand that chunk (no choices, usage present) to the caller. If the caller asked for usage, pass everything through as now. Tell the stream wrapper which case applies through its package-private constructor.
Risk reason: Customer-visible, restoring what the customer would see without the middleware. A customer who reads usage from the injected chunk without asking for it would lose it, so note it in the release. Tests check that the option is injected, not what the caller receives.
Size reason: Four wrapper files and tests.
Failure scenario: Existing code runs `stream.stream().forEach(c -> print(c.choices().get(0).delta().content()))` without setting stream options. Unwrapped, every chunk has a choice. Wrapped, OpenAI sends one last chunk with an empty choices list, `get(0)` throws IndexOutOfBoundsException in the customer's code, and the request fails after the answer was generated.
Evidence:
> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionService.java:210
>         ChatCompletionStreamOptions streamOptions = ChatCompletionStreamOptions.builder()
>                 .includeUsage(true)
>                 .build();
>         return params.toBuilder().streamOptions(streamOptions).build();

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringStreamResponse.java:113
>         return delegate.stream().peek(chunk -> {

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncStreamResponse.java:143
>                 userHandler.onNext(chunk);

### A-openai-java-01-middleware-12: Turning on usage reporting wipes the customer's other stream options
- kind: Bug
- type: Failure handling
- payoff: Fewer defects
- bucket: Quick win
- benefit: Medium
- risk: Low
- size: Small
- confidence: PLAUSIBLE
- where: revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionService.java:210; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionServiceAsync.java:221
- occurrences: 2, counted by `grep -rnF "ChatCompletionStreamOptions streamOptions = ChatCompletionStreamOptions.builder()" src/main | wc -l`
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
- likelihood: Unusual input or setup
- impact: Moderate
Cost today: A setting the customer chose for their OpenAI request is dropped without a word, so OpenAI behaves differently from what they asked for.
Proposed change: When stream options are present, start from the customer's own object (`params.streamOptions().get().toBuilder()`) and only add the usage flag. Keep one shared copy of this helper, which is duplicated between the sync and async services.
Risk reason: Only restores settings that are currently lost. Tests cover the empty and already-set cases, not this one.
Size reason: Two files and one test.
Failure scenario: The customer sets stream options with include_obfuscation = false and leaves include_usage unset. The guard sees no usage flag, builds new options holding only include_usage = true, and replaces the customer's object. OpenAI falls back to its default and sends obfuscation padding. The code path was read; the existence of the obfuscation option in SDK 4.20.0 is from knowledge of the API, not checked in the SDK source.
Evidence:
> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringChatCompletionService.java:210
>         ChatCompletionStreamOptions streamOptions = ChatCompletionStreamOptions.builder()
>                 .includeUsage(true)
>                 .build();
>         return params.toBuilder().streamOptions(streamOptions).build();

### A-openai-java-01-middleware-13: Full prompts are held in memory with no size limit while Revenium is slow
- kind: Bug
- type: Failure handling
- payoff: Safer operation
- bucket: Planned project
- benefit: High
- risk: Medium
- size: Small
- confidence: CONFIRMED
- where: revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ChatCompletionUsageExtractor.java:128; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ChatCompletionUsageExtractor.java:135; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/transport/MeteringClient.java:84; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/transport/MeteringClient.java:179
- occurrences: 1 capture path (non-streaming chat, sync and async) feeding 1 queue, by reading
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
- likelihood: Rare timing or failure
- impact: Serious
Cost today: The backlog is limited to 1,000 events, not to an amount of memory. Each chat event carries a second copy of the whole conversation, including embedded images. During a Revenium outage a busy customer application can run out of memory because of us. The copy is also built during the customer's own call, so very large prompts slow it down.
Proposed change: Cap each captured text field at a fixed size and mark it as truncated, replace embedded image and file data with a short placeholder, and bound the queue by approximate bytes as well as by count.
Risk reason: Very large captured prompts would arrive shortened, which is visible to anyone reading them in Revenium. Token counts are unaffected. No tests cover content capture today.
Size reason: Two main files and new tests.
Failure scenario: An application sends chat requests with 5 MB of base64 images each. Revenium hangs, so each of the two workers spends 5 seconds per event. At 10 requests a second the queue fills in under two minutes with 1,000 events of 5 MB or more, about 5 GB of heap, and the customer's JVM fails with OutOfMemoryError.
Evidence:
> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ChatCompletionUsageExtractor.java:128
>                 builder.inputMessages(extractInputMessages(params));
>                 builder.systemPrompt(extractSystemPrompt(params));

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/transport/MeteringClient.java:175
>                 2,
>                 2,
>                 0L,
>                 TimeUnit.MILLISECONDS,
>                 new ArrayBlockingQueue<>(1000),

### A-openai-java-01-middleware-14: Captured prompts are stored as programmer debug text and can be invalid JSON
- kind: Bug
- type: Wrong layer
- payoff: Fewer defects
- bucket: Quick win
- benefit: Medium
- risk: Low
- size: Small
- confidence: PLAUSIBLE
- where: revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ChatCompletionUsageExtractor.java:166; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ChatCompletionUsageExtractor.java:170; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ChatCompletionUsageExtractor.java:212; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ChatCompletionUsageExtractor.java:224; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ChatCompletionUsageExtractor.java:237
- occurrences: 6 conversions through toString plus the helper itself, 7 lines counted by `grep -cE "contentToString\(msg|c\.toString\(\)|content\.toString\(\)" src/main/java/io/revenium/metering/openai/provider/extraction/ChatCompletionUsageExtractor.java`; 1 hand-written JSON escaper
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
- likelihood: Normal use
- impact: Moderate
Cost today: Teams reviewing prompts in Revenium see wrapper text around each message where they expect the plain prompt, and some conversations cannot be parsed at all. The comment above the helper says text is extracted directly, which the code does not do.
Proposed change: Read the plain text when the content is text, and serialise structured parts explicitly. Build the array with Jackson, which the library already ships, and delete the hand-written escaper. Consider treating a developer message as the system prompt, since it replaces the system role on newer models.
Risk reason: The captured text becomes cleaner; its shape stays an array of role and content. Any consumer that strips the wrapper text would need a check. No tests cover it.
Size reason: One main file and new tests.
Failure scenario: A system message "You are helpful" goes out as something like "Content{text=You are helpful}" because the SDK content union is converted with toString (exact SDK format from knowledge, not checked in its source). Separately, a user message containing a form feed, common in text pasted from PDFs, is written into the JSON string unescaped, so parsing inputMessages fails.
Evidence:
> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ChatCompletionUsageExtractor.java:222
>     private static String contentToString(Object content) {
>         if (content == null) return null;
>         return content.toString();
>     }

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ChatCompletionUsageExtractor.java:237
>     private static String escapeJson(String value) {
>         if (value == null) return "";
>         return value.replace("\\", "\\\\")
>                     .replace("\"", "\\\"")
>                     .replace("\n", "\\n")
>                     .replace("\r", "\\r")
>                     .replace("\t", "\\t");
>     }

### A-openai-java-01-middleware-15: Streams with no text report a time to first token of zero
- kind: Bug
- type: Failure handling
- payoff: Fewer defects
- bucket: Quick win
- benefit: Medium
- risk: Medium
- size: Small
- confidence: CONFIRMED
- where: revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringStreamResponse.java:216; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncStreamResponse.java:247; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseStreamResponse.java:227; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncResponseStreamResponse.java:190
- occurrences: 4, counted by `grep -rnF "firstTokenTimeVal - requestTimeCaptured : 0L" src/main | wc -l`
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
- likelihood: Normal use
- impact: Serious
Cost today: Agent applications that mostly call tools look instantaneous. Zeros pull down average response-start figures, so speed comparisons between models are wrong.
Proposed change: Leave the field empty when no first token was seen; the payload already omits empty fields. Better still, also count the first tool-call, refusal or reasoning delta as the first token. Do it in one place if the shared assembler is built first.
Risk reason: Changes a reported figure on live events. Confirm that the backend accepts the field being absent, as it already is for non-streaming calls. Current tests accept zero.
Size reason: Four files, or one after the merge, plus tests.
Failure scenario: A streaming chat call answers with a tool call only, so no chunk has text content and the first-token time stays at -1. After 3 seconds the event reports timeToFirstToken = 0 while completionStartTime equals the response time, so the two fields contradict each other.
Evidence:
> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringStreamResponse.java:216
>             long ttft = firstTokenTimeVal > 0 ? firstTokenTimeVal - requestTimeCaptured : 0L;

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncResponseStreamResponse.java:190
>             long ttft = firstTokenTimeVal > 0 ? firstTokenTimeVal - requestTimeCaptured : 0L;

### A-openai-java-01-middleware-16: Streams that break halfway are reported as finished normally
- kind: Bug
- type: Failure handling
- payoff: Fewer defects
- bucket: Quick win
- benefit: Medium
- risk: Low
- size: Small
- confidence: CONFIRMED
- where: revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncStreamResponse.java:148; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncResponseStreamResponse.java:132; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringStreamResponse.java:155; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseStreamResponse.java:186; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/model/StopReason.java:56
- occurrences: 4 stream wrappers, by reading; the async `error` argument is only passed on to the user handler
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
- likelihood: Rare timing or failure
- impact: Moderate
Cost today: Connection failures and abandoned answers show up as successful completions with no usage, so reliability figures look better than reality and missing token counts have no explanation.
Proposed change: In the async wrappers, report ERROR when an error is present. In the sync wrappers, note exceptions thrown while the stream is read, and use the existing CANCELLED value when the stream is closed before a finish reason arrives. Reserve END for a real finish signal.
Risk reason: Changes the stop reason on interrupted streams only. The values already exist in the enum; confirm that the backend accepts CANCELLED. No test covers an errored stream.
Size reason: Four files and tests.
Failure scenario: An async chat stream delivers three chunks and the connection drops. The SDK calls `onComplete` with an error. The wrapper ignores the error, has no finish reason, and maps null to END. Revenium records a normal completion with no tokens.
Evidence:
> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncStreamResponse.java:147
>             public void onComplete(Optional<Throwable> error) {
>                 try {
>                     fireAsyncMetering(
>                             requestTimeCaptured,
>                             firstTokenTimeRef[0],
>                             modelRef[0],
>                             finishReasonRef[0],
>                             usageRef[0],
>                             metadata,
>                             provider,
>                             meteringClient);

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/model/StopReason.java:55
>         if (finishReason == null) {
>             return END;  // D-13: null is completed streaming
>         }

### A-openai-java-01-middleware-17: Background Responses jobs are recorded once as errors and their real usage is never counted
- kind: Bug
- type: Failure handling
- payoff: Fewer defects
- bucket: Planned project
- benefit: High
- risk: High
- size: Medium
- confidence: CONFIRMED
- where: revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ResponseUsageExtractor.java:177; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseService.java:152; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseServiceAsync.java:135; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseService.java:158; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseServiceAsync.java:141
- occurrences: 3 status mappers without queued or in_progress, counted by `grep -rnF "mapResponseStatus(String status)" src/main | wc -l`; 4 unmetered retrieve methods
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
- likelihood: Unusual input or setup
- impact: Serious
Cost today: Long-running background jobs tend to be the expensive ones. Their cost never reaches Revenium, and each one adds a false error.
Proposed change: Do not send an event when the created response is still queued or in progress. When a later retrieve returns a finished response, meter it once, using the response id as the transaction id so that repeated polling does not count twice. If that is out of scope, at least stop reporting an error, and document the gap.
Risk reason: Starts billing usage that is missing today and needs deduplication to be safe. No tests cover background mode.
Size reason: The extractor, both Responses services and tests.
Failure scenario: The customer creates a response with background = true. OpenAI returns status "queued" with no usage. The mapper logs "Unknown ResponseStatus" and an event goes out with stopReason ERROR and no tokens. The customer polls `retrieve` until it completes with 40,000 tokens; that call is passed straight through and nothing is metered.
Evidence:
> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ResponseUsageExtractor.java:172
>         switch (status) {
>             case "completed":  return StopReason.END;
>             case "failed":     return StopReason.ERROR;
>             case "incomplete": return StopReason.TOKEN_LIMIT;
>             case "cancelled":  return StopReason.ERROR;
>             default:
>                 log.warn("Unknown ResponseStatus '{}', defaulting to ERROR", status);
>                 return StopReason.ERROR;

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseService.java:151
>     public Response retrieve(ResponseRetrieveParams params, RequestOptions requestOptions) {
>         return delegate.retrieve(params, requestOptions);
>     }

### A-openai-java-01-middleware-18: Responses blocked by the content filter are reported as hitting the token limit
- kind: Bug
- type: Duplication that has drifted
- payoff: Fewer defects
- bucket: Quick win
- benefit: Medium
- risk: Low
- size: Small
- confidence: CONFIRMED
- where: revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ResponseUsageExtractor.java:175; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseStreamResponse.java:285; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringAsyncResponseStreamResponse.java:237; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/model/StopReason.java:61
- occurrences: 3, counted by `grep -rnF "case "incomplete": return StopReason.TOKEN_LIMIT;" src/main | wc -l`
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
- likelihood: Unusual input or setup
- impact: Moderate
Cost today: Teams see a length problem and raise their limits when the real cause is a safety block. The chat API path reports the same situation differently, as an error.
Proposed change: Look at the incomplete reason on the response: map max_output_tokens to TOKEN_LIMIT and content_filter to ERROR, to match chat. Keep a single mapper for all three places.
Risk reason: Changes one stop reason value in one case. Existing tests cover the plain incomplete case.
Size reason: Three copies, or one after the merge, plus a test.
Failure scenario: A Responses call stops with status "incomplete" and incomplete_details.reason = "content_filter". The mapper only looks at the status and reports TOKEN_LIMIT.
Evidence:
> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/provider/extraction/ResponseUsageExtractor.java:172
>         switch (status) {
>             case "completed":  return StopReason.END;
>             case "failed":     return StopReason.ERROR;
>             case "incomplete": return StopReason.TOKEN_LIMIT;
>             case "cancelled":  return StopReason.ERROR;

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/model/StopReason.java:60
>             case "length":         return TOKEN_LIMIT;
>             case "content_filter": return ERROR;

### A-openai-java-01-middleware-19: A trailing slash in the Revenium address produces a malformed URL for every event
- kind: Bug
- type: Failure handling
- payoff: Safer operation
- bucket: Quick win
- benefit: Medium
- risk: Low
- size: Small
- confidence: PLAUSIBLE
- where: revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/config/ReveniumConfig.java:87; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/config/ReveniumConfig.java:96; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/transport/MeteringClient.java:48; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/transport/MeteringClient.java:98
- occurrences: 1, counted by `grep -rnF "config.baseUrl() + ENDPOINT_PATH" src/main | wc -l`
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
- likelihood: Unusual input or setup
- impact: Serious
Cost today: A one-character setup slip can lose all metering while the application keeps working, with only background warnings to show for it.
Proposed change: Validate the address when the configuration is built: trim it, remove trailing slashes and require http or https with a host, failing with a clear message as already happens for a missing key.
Risk reason: Only malformed addresses are affected, but a wrong one would now fail at startup, so mention it in the release note. Config tests do not cover it.
Size reason: One file and one test.
Failure scenario: REVENIUM_METERING_BASE_URL is set to "https://api.revenium.ai/". The request goes to "https://api.revenium.ai//meter/v2/ai/completions". Servers that reject or do not normalise a double slash answer 4xx, and every event is dropped with a warning. How the live Revenium gateway treats a double slash was not checked.
Evidence:
> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/transport/MeteringClient.java:98
>             String url = config.baseUrl() + ENDPOINT_PATH;

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/config/ReveniumConfig.java:86
>         public Builder baseUrl(String baseUrl) {
>             this.baseUrl = baseUrl;
>             return this;
>         }

### A-openai-java-01-middleware-20: A sync stream that is read to the end but not closed is never metered
- kind: Bug
- type: Failure handling
- payoff: Safer operation
- bucket: Quick win
- benefit: Medium
- risk: Medium
- size: Small
- confidence: CONFIRMED
- where: revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringStreamResponse.java:113; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringStreamResponse.java:154; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseStreamResponse.java:126; revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringResponseStreamResponse.java:185
- occurrences: 2 sync stream wrappers, by reading; the metering action runs only from `close()`
- heat: 0; authors: John D'Emic, Jason Cumberland, Daithi
- under way: none
- linear: none known
- likelihood: Unusual input or setup
- impact: Serious
Cost today: A small oversight in customer code, which otherwise works, means all of that streaming usage is missing from their bill, and nothing warns them. The async version meters when the stream finishes.
Proposed change: Also fire the existing run-once action when the stream is exhausted, or when the final usage chunk or terminal event arrives. The action is already guarded so that it runs only once. Keep firing on close for streams abandoned early.
Risk reason: Metering may fire slightly before close, and some previously missing usage will appear. Tests cover the close path well.
Size reason: Two files and tests.
Failure scenario: The customer writes `client.chatCompletions().createStreaming(params).stream().forEach(print)` with no try-with-resources. All chunks arrive, including usage, but `close()` is never called on the wrapper, so no event is sent.
Evidence:
> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringStreamResponse.java:111
>         pendingMeteringAction.set(meteringAction);
> 
>         return delegate.stream().peek(chunk -> {

> revenium-middleware-openai-java:src/main/java/io/revenium/metering/openai/wrapper/MeteringStreamResponse.java:153
>             // Fire metering: swap the action out so it fires at most once
>             Runnable action = pendingMeteringAction.getAndSet(null);
>             if (action != null) {
>                 action.run();
>             }

## Clean
- Model value classes (UsageMetadata, Subscriber, Credential): immutable, simple builders, no defects found.
- Token count mapping for completed calls: gross input tokens, cached and reasoning counts are read consistently in all paths through the shared usage helper, as its documentation requires.
- Embedding extraction: input and total tokens, zero output and operation type are consistent between sync and async.
- Isolation of the caller: ordinary exceptions raised while metering are caught on every path, and sending never waits on the network in the caller's thread.
- Thread safety of the wrappers: per-call state is local, shared fields are final, and the sync stream action runs at most once.
