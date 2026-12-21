package com.tuna.chatbot.platform;

import static org.assertj.core.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tuna.chatbot.platform.engine.EngineClient;
import com.tuna.chatbot.platform.engine.EngineContracts.SseEvent;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * Nền chung cho test tích hợp: Postgres + Redis thật (Testcontainers, khởi động một lần cho cả JVM — các lớp con dùng
 * chung một Spring context), knowledge-engine được mock.
 */
@SpringBootTest(
        properties = {
            "app.jwt.ephemeral-key-allowed=true",
            "app.encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            "app.service-token=test-service-token",
            "app.cookie-secure=false",
            "app.jwt.refresh-reuse-grace=0s",
            "app.storage.local-path=${java.io.tmpdir}/platform-api-it-files",
            // Cả bộ test dùng chung một IP và một cửa sổ 1 phút: giới hạn auth thật (30) bị vượt khi bộ test lớn dần.
            // Bộ lọc vẫn bật; hành vi 429 kiểm ở RateLimitFilterTest.
            "app.rate-limit.auth.limit=10000"
        })
@AutoConfigureMockMvc
abstract class IntegrationTestSupport {

    static final String SERVICE_TOKEN = "test-service-token";

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8-alpine").withExposedPorts(6379);

    static {
        // Singleton container: Ryuk dọn khi JVM kết thúc.
        POSTGRES.start();
        REDIS.start();
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    StringRedisTemplate redis;

    @MockitoBean
    EngineClient engine;

    record Session(String token, Cookie refresh) {}

    Session register(String email) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(
                                Map.of("email", email, "password", "password-123", "displayName", "Tester"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andReturn();
        return new Session(read(result, "accessToken"), result.getResponse().getCookie("refresh_token"));
    }

    String read(MvcResult result, String field) throws Exception {
        return json.readTree(result.getResponse().getContentAsString())
                .get(field)
                .asString();
    }

    String postJson(Session s, String url, Object body, int expectedStatus) throws Exception {
        MvcResult result = mvc.perform(post(url)
                        .header("Authorization", "Bearer " + s.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().is(expectedStatus))
                .andReturn();
        return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    static final String API = "/api/v1/";
    static final String MARKER = "owner-only";
    static final Pattern PATH_VARIABLE = Pattern.compile("\\{[^}]+}");

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    record Endpoint(HttpMethod method, String pattern) {
        String key() {
            return method.name() + " " + pattern;
        }
    }

    Map<String, String> createOwnerResources(Session owner) throws Exception {
        Map<String, String> ids = new LinkedHashMap<>();
        String provider = idOf(postJson(
                owner,
                "/api/v1/provider-connections",
                Map.of("name", MARKER + "-provider", "preset", "mock", "type", "MOCK"),
                201));
        ids.put("provider-connections", provider);

        String kb = idOf(postJson(
                owner,
                "/api/v1/knowledge-bases",
                Map.of(
                        "name",
                        MARKER + "-kb",
                        "embeddingConnectionId",
                        provider,
                        "embeddingModel",
                        "mock-embedding",
                        "embeddingDimensions",
                        256),
                201));
        ids.put("knowledge-bases", kb);

        MvcResult uploaded = mvc.perform(multipart("/api/v1/knowledge-bases/{id}/documents", kb)
                        .file(new MockMultipartFile(
                                "file",
                                MARKER + ".txt",
                                "text/plain",
                                ("Tài liệu mật " + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8)))
                        // CF-24: metadata mang MARKER — facets/danh sách lộ sang workspace khác sẽ bị phát hiện.
                        .param("docType", MARKER + "-type")
                        .param("tags", MARKER)
                        .header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().isCreated())
                .andReturn();
        String document = read(uploaded, "id");
        ids.put("documents", document);
        mvc.perform(post("/internal/v1/documents/{id}/ingestion-status", document)
                        .header("X-Service-Token", SERVICE_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\",\"chunkCount\":1}"))
                .andExpect(status().isNoContent());

        String assistant = idOf(postJson(
                owner,
                "/api/v1/assistants",
                Map.of(
                        "name",
                        MARKER + "-assistant",
                        "chatConnectionId",
                        provider,
                        "chatModel",
                        "mock-chat",
                        "knowledgeBaseIds",
                        List.of(kb)),
                201));
        ids.put("assistants", assistant);
        // CF-37: phiên bản prompt hiện tại của trợ lý (phiên bản 1, tạo cùng trợ lý).
        ids.put(
                "prompt-versions",
                json.readTree(getOk(owner, "/api/v1/assistants/" + assistant + "/prompt-versions"))
                        .get("currentVersionId")
                        .asString());
        // CF-60: khoá API mang MARKER trong tên.
        ids.put(
                "api-keys",
                json.readTree(postJson(
                                owner,
                                "/api/v1/api-keys",
                                Map.of("name", MARKER + "-key", "assistantId", assistant),
                                201))
                        .get("apiKey")
                        .get("id")
                        .asString());
        // CF-61: widget nhúng mang MARKER trong tên.
        ids.put(
                "widgets",
                idOf(postJson(
                        owner,
                        "/api/v1/widgets",
                        Map.of(
                                "name",
                                MARKER + "-widget",
                                "assistantId",
                                assistant,
                                "allowedOrigins",
                                List.of("https://owner.example.com")),
                        201)));

        doAnswer(inv -> {
                    Predicate<SseEvent> listener = inv.getArgument(1);
                    listener.test(new SseEvent("token", "{\"delta\":\"" + MARKER + " answer\"}"));
                    listener.test(new SseEvent(
                            "done",
                            "{\"status\":\"COMPLETED\",\"answer\":\"" + MARKER + " answer\",\"citations\":[],"
                                    + "\"usage\":{\"model\":\"mock-chat\",\"inputTokens\":1,\"outputTokens\":1},"
                                    + "\"latencyMs\":1,\"trace\":{\"version\":1,\"steps\":[]}}"));
                    return null;
                })
                .when(engine)
                .streamChat(any(), any());
        MvcResult started = mvc.perform(post("/api/v1/chat/stream")
                        .header("Authorization", "Bearer " + owner.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content(json.writeValueAsString(
                                Map.of("assistantId", assistant, "message", MARKER + " question"))))
                .andReturn();
        started.getAsyncResult(10_000);
        mvc.perform(asyncDispatch(started)).andExpect(status().isOk());

        // CF-01: một thành viên đã tham gia qua lời mời + một lời mời đang chờ.
        String memberEmail = "member-" + UUID.randomUUID() + "@example.com";
        String token = inviteToken(owner, memberEmail, "MEMBER");
        Session member = register(memberEmail);
        postJson(member, "/api/v1/invitations/accept", Map.of("token", token), 200);
        ids.put(
                "members",
                json.readTree(getOk(member, "/api/v1/me")).get("user").get("id").asString());
        ids.put(
                "invitations",
                json.readTree(postJson(
                                owner,
                                "/api/v1/workspace/invitations",
                                Map.of("email", "pending-" + UUID.randomUUID() + "@example.com", "role", "MEMBER"),
                                201))
                        .get("invitation")
                        .get("id")
                        .asString());

        var conversations = json.readTree(getOk(owner, "/api/v1/conversations"));
        String conversation = conversations.get(0).get("id").asString();
        ids.put("conversations", conversation);
        var messages = json.readTree(getOk(owner, "/api/v1/conversations/" + conversation + "/messages"));
        ids.put("messages", messages.get(1).get("id").asString());
        return ids;
    }

    /** Tạo lời mời, trả token lấy từ fragment của {@code inviteUrl}. */
    String inviteToken(Session admin, String email, String role) throws Exception {
        String url = json.readTree(
                        postJson(admin, "/api/v1/workspace/invitations", Map.of("email", email, "role", role), 201))
                .get("inviteUrl")
                .asString();
        return url.substring(url.indexOf("#token=") + "#token=".length());
    }

    List<Endpoint> discoverEndpoints() {
        Set<String> seen = new TreeSet<>();
        List<Endpoint> endpoints = new ArrayList<>();
        for (RequestMappingInfo info : mappings.getHandlerMethods().keySet()) {
            for (String pattern : info.getPatternValues()) {
                if (!pattern.startsWith(API) || pattern.startsWith(API + "auth/")) {
                    continue;
                }
                for (RequestMethod method : info.getMethodsCondition().getMethods()) {
                    Endpoint endpoint = new Endpoint(method.asHttpMethod(), pattern);
                    if (seen.add(endpoint.key())) {
                        endpoints.add(endpoint);
                    }
                }
            }
        }
        return endpoints;
    }

    /** Thay mỗi biến đường dẫn bằng id của A, theo loại tài nguyên là đoạn đứng ngay trước nó. */
    static String expand(Endpoint endpoint, Map<String, String> ownerIds) {
        String[] segments = endpoint.pattern().split("/");
        for (int i = 1; i < segments.length; i++) {
            if (PATH_VARIABLE.matcher(segments[i]).matches()) {
                String id = ownerIds.get(segments[i - 1]);
                if (id == null) {
                    fail(endpoint.key() + ": không biết biến đường dẫn sau '" + segments[i - 1]
                            + "' thuộc tài nguyên nào — tạo tài nguyên đó trong createOwnerResources()");
                }
                segments[i] = id;
            }
        }
        return String.join("/", segments);
    }

    String getOk(Session session, String url) throws Exception {
        return mvc.perform(get(url).header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
    }

    int listSize(Session session, String url) throws Exception {
        return json.readTree(getOk(session, url)).size();
    }

    String idOf(String responseJson) {
        return json.readTree(responseJson).get("id").asString();
    }
}
