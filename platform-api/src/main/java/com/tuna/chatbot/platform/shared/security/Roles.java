package com.tuna.chatbot.platform.shared.security;

import java.util.Collection;
import java.util.List;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * CF-02: vai trò trong workspace (claim {@code role} của JWT, khớp {@code workspace_members.role}).
 *
 * <ul>
 *   <li>{@code OWNER}, {@code ADMIN}: quản trị — nhà cung cấp, kho tài liệu, trợ lý, thành viên.
 *   <li>{@code MEMBER}: chỉ chat — đọc danh sách trợ lý, hội thoại/tin nhắn của chính mình.
 * </ul>
 *
 * Quyền theo endpoint khai báo tập trung ở {@link SecurityConfig} (mặc định chỉ quản trị — endpoint mới không vô tình mở
 * cho MEMBER).
 */
public final class Roles {

    public static final String OWNER = "OWNER";
    public static final String ADMIN = "ADMIN";
    public static final String MEMBER = "MEMBER";

    private Roles() {}

    public static boolean isAdmin(String role) {
        return OWNER.equals(role) || ADMIN.equals(role);
    }

    /** {@code role} → authority {@code ROLE_<role>} cho {@code hasRole(...)}. */
    static Converter<Jwt, Collection<GrantedAuthority>> authorities() {
        return jwt -> {
            String role = jwt.getClaimAsString(JwtTokenService.CLAIM_ROLE);
            return role == null ? List.of() : List.of(new SimpleGrantedAuthority("ROLE_" + role));
        };
    }
}
