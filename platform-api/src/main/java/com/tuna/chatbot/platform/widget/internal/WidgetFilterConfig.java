package com.tuna.chatbot.platform.widget.internal;

import com.tuna.chatbot.platform.widget.WidgetService;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/** CF-61: đăng ký {@link WidgetOriginFilter} trước Spring Security (order -100) và sau ForwardedHeaderFilter. */
@Configuration(proxyBeanMethods = false)
class WidgetFilterConfig {

    static final int ORDER = -110;

    @Bean
    FilterRegistrationBean<WidgetOriginFilter> widgetOriginFilter(WidgetService widgets, JsonMapper jsonMapper) {
        var registration = new FilterRegistrationBean<>(new WidgetOriginFilter(widgets, jsonMapper));
        registration.addUrlPatterns(WidgetOriginFilter.PREFIX + "*");
        registration.setOrder(ORDER);
        return registration;
    }
}
