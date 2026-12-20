package com.tuna.chatbot.platform.team.internal;

import com.tuna.chatbot.platform.shared.mail.Mailer;
import org.springframework.stereotype.Component;

/** Email mời (CF-01); chưa cấu hình SMTP / lỗi → {@code false} (quản trị viên tự gửi link). */
@Component
public class InvitationMailer {

    private final Mailer mailer;

    public InvitationMailer(Mailer mailer) {
        this.mailer = mailer;
    }

    public boolean send(String to, String workspaceName, String inviterName, String roleLabel, String link) {
        return mailer.send(
                to,
                "Lời mời tham gia " + workspaceName + " trên Tuna Chatbot",
                String.join(
                        "\n",
                        inviterName + " mời bạn tham gia workspace \"" + workspaceName + "\" với vai trò " + roleLabel
                                + ".",
                        "",
                        "Mở liên kết sau để chấp nhận (đăng nhập hoặc đăng ký bằng đúng địa chỉ email này):",
                        link,
                        "",
                        "Nếu bạn không mong đợi lời mời này, hãy bỏ qua email."));
    }
}
