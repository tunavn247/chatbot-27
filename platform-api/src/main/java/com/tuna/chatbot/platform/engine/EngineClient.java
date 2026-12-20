package com.tuna.chatbot.platform.engine;

import com.tuna.chatbot.platform.engine.EngineContracts.ChatRequest;
import com.tuna.chatbot.platform.engine.EngineContracts.ChunkPage;
import com.tuna.chatbot.platform.engine.EngineContracts.ProviderModelsRequest;
import com.tuna.chatbot.platform.engine.EngineContracts.ProviderModelsResult;
import com.tuna.chatbot.platform.engine.EngineContracts.ProviderSpec;
import com.tuna.chatbot.platform.engine.EngineContracts.ProviderTestRequest;
import com.tuna.chatbot.platform.engine.EngineContracts.ProviderTestResult;
import com.tuna.chatbot.platform.engine.EngineContracts.SseEvent;
import com.tuna.chatbot.platform.engine.EngineContracts.TitleRequest;
import com.tuna.chatbot.platform.engine.EngineContracts.TitleResult;
import com.tuna.chatbot.platform.shared.config.AppProperties;
import com.tuna.chatbot.platform.shared.security.ServiceTokenFilter;
import com.tuna.chatbot.platform.shared.tracing.TraceHeaders;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Iterator;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Client HTTP tới knowledge-engine (internal API, header {@code X-Service-Token}). */
@Component
public class EngineClient {

    private static final Logger log = LoggerFactory.getLogger(EngineClient.class);
    private static final Duration SHORT_TIMEOUT = Duration.ofSeconds(60);

    private final HttpClient http;
    private final JsonMapper json;
    private final String baseUrl;
    private final String serviceToken;
    private final Duration chatTimeout;
    private final TraceHeaders traceHeaders;

    public EngineClient(AppProperties properties, JsonMapper json, TraceHeaders traceHeaders) {
        this.traceHeaders = traceHeaders;
        AppProperties.Engine engine = properties.engine();
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(engine.connectTimeout() == null ? Duration.ofSeconds(5) : engine.connectTimeout())
                .build();
        this.json = json;
        this.baseUrl = engine.baseUrl().replaceAll("/+$", "");
        this.serviceToken = properties.serviceToken();
        this.chatTimeout = engine.chatTimeout() == null ? Duration.ofSeconds(60) : engine.chatTimeout();
    }

    /**
     * Gọi {@code /chat/stream} và đẩy từng event cho {@code listener} (chạy trên thread gọi — dùng virtual thread).
     * {@code listener} trả {@code false} để dừng sớm (client ngắt kết nối) — kết nối tới engine bị đóng ngay.
     * {@code chatTimeout} giới hạn thời gian chờ header phản hồi (engine trả header ngay khi bắt đầu stream).
     */
    public void streamChat(ChatRequest request, Predicate<SseEvent> listener) {
        HttpRequest httpRequest = jsonRequest("/internal/v1/chat/stream", request, chatTimeout)
                .header("Accept", "text/event-stream")
                .build();
        HttpResponse<Stream<String>> response = send(httpRequest, HttpResponse.BodyHandlers.ofLines());
        try (Stream<String> lines = response.body()) {
            if (response.statusCode() != 200) {
                String body = String.join("\n", lines.limit(20).toList());
                log.warn("Engine chat stream status={} body={}", response.statusCode(), truncate(body));
                throw new EngineException("engine_error", "Dịch vụ xử lý câu hỏi trả lỗi " + response.statusCode());
            }
            SseLineParser parser = new SseLineParser();
            Iterator<String> it = lines.iterator();
            while (it.hasNext()) {
                var event = parser.accept(it.next());
                if (event.isPresent() && !listener.test(event.get())) {
                    return;
                }
            }
            parser.finish().ifPresent(listener::test);
        } catch (java.io.UncheckedIOException e) {
            throw new EngineException("engine_unavailable", "Mất kết nối tới dịch vụ xử lý câu hỏi");
        }
    }

    public ProviderTestResult testProvider(ProviderTestRequest request) {
        return postJson("/internal/v1/providers/test", request, ProviderTestResult.class);
    }

    public ProviderModelsResult listModels(ProviderSpec provider) {
        return postJson(
                "/internal/v1/providers/models", new ProviderModelsRequest(provider), ProviderModelsResult.class);
    }

    public TitleResult generateTitle(TitleRequest request) {
        return postJson("/internal/v1/titles", request, TitleResult.class);
    }

    public ChunkPage listChunks(UUID documentId, int offset, int limit) {
        HttpRequest request = request(
                        "/internal/v1/documents/" + documentId + "/chunks?offset=" + offset + "&limit=" + limit,
                        SHORT_TIMEOUT)
                .GET()
                .build();
        return readJson("documents/chunks", send(request, HttpResponse.BodyHandlers.ofString()), ChunkPage.class);
    }

    /** Xoá chunk + vector của tài liệu. 404 coi như đã xoá (idempotent). */
    public void deleteDocument(UUID documentId) {
        HttpRequest request = request("/internal/v1/documents/" + documentId, SHORT_TIMEOUT)
                .DELETE()
                .build();
        HttpResponse<String> response = send(request, HttpResponse.BodyHandlers.ofString());
        int status = response.statusCode();
        if (status != 204 && status != 200 && status != 404) {
            log.warn("Engine delete document {} status={} body={}", documentId, status, truncate(response.body()));
            throw new EngineException("engine_error", "Không xoá được dữ liệu chỉ mục của tài liệu");
        }
    }

    private <T> T postJson(String path, Object body, Class<T> type) {
        HttpRequest request = jsonRequest(path, body, SHORT_TIMEOUT).build();
        return readJson(path, send(request, HttpResponse.BodyHandlers.ofString()), type);
    }

    private <T> T readJson(String path, HttpResponse<String> response, Class<T> type) {
        if (response.statusCode() / 100 != 2) {
            log.warn("Engine {} status={} body={}", path, response.statusCode(), truncate(response.body()));
            throw new EngineException("engine_error", "Dịch vụ xử lý trả lỗi " + response.statusCode());
        }
        try {
            return json.readValue(response.body(), type);
        } catch (JacksonException e) {
            throw new EngineException("engine_bad_response", "Phản hồi từ dịch vụ xử lý không hợp lệ");
        }
    }

    private HttpRequest.Builder jsonRequest(String path, Object body, Duration timeout) {
        return request(path, timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
    }

    /** Service token + W3C trace context (CF-50) cho mọi request tới engine. */
    private HttpRequest.Builder request(String path, Duration timeout) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(timeout)
                .header(ServiceTokenFilter.HEADER, serviceToken);
        traceHeaders.current().forEach(builder::header);
        return builder;
    }

    private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
        try {
            return http.send(request, handler);
        } catch (IOException e) {
            log.warn("Engine request {} failed: {}", request.uri().getPath(), e.toString());
            throw new EngineException("engine_unavailable", "Không kết nối được dịch vụ xử lý (knowledge-engine)");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new EngineException("engine_interrupted", "Yêu cầu tới dịch vụ xử lý bị huỷ");
        }
    }

    private static String truncate(String s) {
        return s == null || s.length() <= 500 ? s : s.substring(0, 500) + "…";
    }
}
