package com.tuna.chatbot.platform.audit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** CF-45: xoá bản ghi audit quá hạn giữ, mỗi ngày một lần (idempotent — nhiều instance chạy cùng lúc vẫn đúng). */
@Component
public class AuditRetention {

    private static final Logger log = LoggerFactory.getLogger(AuditRetention.class);

    private final JdbcClient jdbc;
    private final AuditProperties properties;

    public AuditRetention(JdbcClient jdbc, AuditProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }

    @Scheduled(cron = "0 23 3 * * *", zone = "UTC")
    @Transactional
    public int purgeExpired() {
        int deleted = jdbc.sql("DELETE FROM audit_events WHERE created_at < now() - CAST(:age AS interval)")
                .param("age", properties.retention().toSeconds() + " seconds")
                .update();
        if (deleted > 0) {
            log.info("Đã xoá {} bản ghi audit quá hạn {}", deleted, properties.retention());
        }
        return deleted;
    }
}
