package com.tuna.chatbot.platform.shared.mail;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Email đi + link gửi cho người dùng. {@code publicUrl}: địa chỉ studio-web mà người nhận mở (link mời CF-01, link đặt
 * lại mật khẩu CF-03 — token luôn ở fragment {@code #token=…} nên không vào log máy chủ). Email chỉ gửi khi có
 * {@code spring.mail.host} ({@code SPRING_MAIL_HOST}).
 */
@ConfigurationProperties(prefix = "app.mail")
public record MailProperties(String from, String publicUrl) {

    public MailProperties {
        from = from == null || from.isBlank() ? "no-reply@localhost" : from.strip();
        publicUrl = publicUrl == null || publicUrl.isBlank()
                ? "http://localhost:3000"
                : publicUrl.strip().replaceAll("/+$", "");
    }

    /** {@code <publicUrl><path>#token=<token>}. */
    public String tokenLink(String path, String token) {
        return publicUrl + path + "#token=" + token;
    }
}
