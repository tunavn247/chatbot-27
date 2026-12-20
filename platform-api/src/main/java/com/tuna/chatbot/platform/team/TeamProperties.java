package com.tuna.chatbot.platform.team;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** CF-01. Link mời = {@code <app.mail.public-url>/invite#token=…} (xem {@code MailProperties}). */
@ConfigurationProperties(prefix = "app.team")
public record TeamProperties(Duration invitationTtl) {

    public TeamProperties {
        invitationTtl = invitationTtl == null ? Duration.ofDays(7) : invitationTtl;
    }
}
