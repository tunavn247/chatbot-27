package com.tuna.chatbot.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** CF-03: đổi mật khẩu (thu hồi mọi phiên) và quên mật khẩu qua email (token một lần, không dò được email). */
class PasswordIntegrationTest extends IntegrationTestSupport {

    private static final String PASSWORD = "password-123";
    private static final Pattern RESET_LINK = Pattern.compile("http://localhost:3000/reset-password#token=([\\w-]+)");

    /** Mỗi test một IP riêng — không đụng hạn mức /auth (CF-40) dùng chung Redis với các lớp test khác. */
    private final String ip = "10.3." + (int) (Math.random() * 250) + "." + (int) (Math.random() * 250);

    private MockHttpServletRequestBuilder auth(String path, Object body) throws Exception {
        return post("/api/v1/auth/" + path)
                .with(r -> {
                    r.setRemoteAddr(ip);
                    return r;
                })
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body));
    }

    private Session login(String email, String password) throws Exception {
        MvcResult result = mvc.perform(auth("login", Map.of("email", email, "password", password)))
                .andExpect(status().isOk())
                .andReturn();
        return new Session(read(result, "accessToken"), result.getResponse().getCookie("refresh_token"));
    }

    private Session signUp(String email) throws Exception {
        MvcResult result = mvc.perform(
                        auth("register", Map.of("email", email, "password", PASSWORD, "displayName", "Người dùng")))
                .andExpect(status().isCreated())
                .andReturn();
        return new Session(read(result, "accessToken"), result.getResponse().getCookie("refresh_token"));
    }

    private int refreshStatus(Cookie cookie) throws Exception {
        return mvc.perform(post("/api/v1/auth/refresh").cookie(cookie))
                .andReturn()
                .getResponse()
                .getStatus();
    }

    private ResultActions changePassword(Session s, String current, String next) throws Exception {
        return mvc.perform(auth("change-password", Map.of("currentPassword", current, "newPassword", next))
                .header("Authorization", "Bearer " + s.token()));
    }

    @Test
    void changePasswordRevokesEverySessionAndKeepsCurrentDeviceSignedIn() throws Exception {
        String email = "change-" + UUID.randomUUID() + "@example.com";
        Session device1 = signUp(email);
        Session device2 = login(email, PASSWORD);
        String workspace = json.readTree(getOk(device1, "/api/v1/me"))
                .get("workspace")
                .get("id")
                .asString();

        mvc.perform(auth("change-password", Map.of("currentPassword", PASSWORD, "newPassword", "new-password-1")))
                .andExpect(status().isUnauthorized());
        changePassword(device1, "sai-mat-khau", "new-password-1")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_current_password"));
        changePassword(device1, PASSWORD, PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("password_unchanged"));
        changePassword(device1, PASSWORD, "short")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"));

        MvcResult changed = changePassword(device1, PASSWORD, "new-password-1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.workspace.id").value(workspace))
                .andReturn();
        Cookie fresh = changed.getResponse().getCookie("refresh_token");
        assertThat(fresh).isNotNull();

        assertThat(refreshStatus(device1.refresh())).isEqualTo(401);
        assertThat(refreshStatus(device2.refresh())).isEqualTo(401);
        assertThat(refreshStatus(fresh)).isEqualTo(200);
        mvc.perform(auth("login", Map.of("email", email, "password", PASSWORD))).andExpect(status().isUnauthorized());
        login(email, "new-password-1");
    }

    @Test
    void forgotPasswordWithoutSmtpIsUnavailableForEveryEmail() throws Exception {
        for (String email : List.of("unknown-" + UUID.randomUUID() + "@example.com", "x@example.com")) {
            mvc.perform(auth("password/forgot", Map.of("email", email)))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("mail_not_configured"));
        }
    }

    /** Context riêng có SMTP (mock) — email gửi nền sau commit. */
    @Nested
    class WithSmtp {

        @MockitoBean
        JavaMailSender mailSender;

        private List<SimpleMailMessage> mails(int expected, boolean exactlyAfterWait) {
            ArgumentCaptor<SimpleMailMessage> captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
            verify(
                            mailSender,
                            exactlyAfterWait
                                    ? after(500).times(expected)
                                    : timeout(5000).times(expected))
                    .send(captor.capture());
            return captor.getAllValues();
        }

        @Test
        void resetLinkIsSingleUseRevokesSessionsAndDoesNotRevealAccounts() throws Exception {
            String email = "forgot-" + UUID.randomUUID() + "@example.com";
            Session session = signUp(email);

            mvc.perform(auth("password/forgot", Map.of("email", "nobody-" + UUID.randomUUID() + "@example.com")))
                    .andExpect(status().isAccepted());
            mails(0, true);

            mvc.perform(auth("password/forgot", Map.of("email", email.toUpperCase())))
                    .andExpect(status().isAccepted());
            SimpleMailMessage resetMail = mails(1, false).getFirst();
            assertThat(resetMail.getTo()).containsExactly(email);
            Matcher link = RESET_LINK.matcher(resetMail.getText());
            assertThat(link.find()).as("email chứa link đặt lại").isTrue();
            String token = link.group(1);

            // Gửi lại ngay ⇒ cooldown: vẫn 202 nhưng không có email mới, link cũ còn dùng được.
            mvc.perform(auth("password/forgot", Map.of("email", email))).andExpect(status().isAccepted());
            mails(1, true);

            mvc.perform(auth("password/reset", Map.of("token", "khong-hop-le", "newPassword", "reset-password-1")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("reset_token_invalid"));
            mvc.perform(auth("password/reset", Map.of("token", token, "newPassword", "short")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("validation_failed"));

            mvc.perform(auth("password/reset", Map.of("token", token, "newPassword", "reset-password-1")))
                    .andExpect(status().isNoContent());
            SimpleMailMessage notice = mails(2, false).get(1);
            assertThat(notice.getTo()).containsExactly(email);
            assertThat(notice.getText()).doesNotContain(token);

            mvc.perform(auth("password/reset", Map.of("token", token, "newPassword", "reset-password-2")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("reset_token_invalid"));
            assertThat(refreshStatus(session.refresh())).isEqualTo(401);
            mvc.perform(auth("login", Map.of("email", email, "password", PASSWORD)))
                    .andExpect(status().isUnauthorized());
            login(email, "reset-password-1");
        }

        @Test
        void changingPasswordInvalidatesAnOpenResetLink() throws Exception {
            String email = "both-" + UUID.randomUUID() + "@example.com";
            Session session = signUp(email);
            mvc.perform(auth("password/forgot", Map.of("email", email))).andExpect(status().isAccepted());
            Matcher link = RESET_LINK.matcher(mails(1, false).getFirst().getText());
            assertThat(link.find()).isTrue();

            changePassword(session, PASSWORD, "changed-password-1").andExpect(status().isOk());
            mvc.perform(auth("password/reset", Map.of("token", link.group(1), "newPassword", "attacker-pass-1")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("reset_token_invalid"));
            login(email, "changed-password-1");
        }
    }
}
