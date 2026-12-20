package com.tuna.chatbot.platform.shared.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

/**
 * Gửi email văn bản thuần qua SMTP đã cấu hình. Chưa cấu hình / lỗi gửi → không ném lỗi (người gọi quyết định). Không
 * bao giờ log nội dung (có thể chứa token).
 */
@Component
public class Mailer {

    private static final Logger log = LoggerFactory.getLogger(Mailer.class);

    private final ObjectProvider<JavaMailSender> sender;
    private final MailProperties properties;

    public Mailer(ObjectProvider<JavaMailSender> sender, MailProperties properties) {
        this.sender = sender;
        this.properties = properties;
    }

    /** Boot vẫn tạo sender khi {@code SPRING_MAIL_HOST=""} (compose truyền biến rỗng) → coi như chưa cấu hình. */
    public boolean configured() {
        return available() != null;
    }

    /** Gửi đồng bộ; {@code true} nếu SMTP nhận thư. */
    public boolean send(String to, String subject, String text) {
        JavaMailSender mail = available();
        if (mail == null) {
            return false;
        }
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(properties.from());
        message.setTo(to);
        message.setSubject(subject);
        message.setText(text);
        try {
            mail.send(message);
            return true;
        } catch (MailException e) {
            log.warn("Không gửi được email: {}", e.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Gửi nền sau khi transaction hiện tại commit (không có transaction → gửi nền ngay). Thời gian phản hồi của request
     * không phụ thuộc SMTP — tránh lộ "email này có tài khoản" qua độ trễ (CF-03).
     */
    public void sendAfterCommit(String to, String subject, String text) {
        Runnable task = () -> Thread.ofVirtual().name("mail").start(() -> send(to, subject, text));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    private JavaMailSender available() {
        JavaMailSender mail = sender.getIfAvailable();
        if (mail instanceof JavaMailSenderImpl impl && !StringUtils.hasText(impl.getHost())) {
            return null;
        }
        return mail;
    }
}
