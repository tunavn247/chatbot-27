package com.tuna.chatbot.platform.provider.internal;

import com.tuna.chatbot.platform.provider.domain.ProviderConnection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface ProviderConnectionRepository extends JpaRepository<ProviderConnection, UUID> {

    List<ProviderConnection> findByWorkspaceIdOrderByCreatedAtAsc(UUID workspaceId);

    Optional<ProviderConnection> findByIdAndWorkspaceId(UUID id, UUID workspaceId);

    /**
     * CF-42: kết nối có API key hoặc header bổ sung chưa mã hoá bằng khoá đang dùng ({@code currentPrefix} =
     * {@code v2:<kid>:%}), duyệt theo id tăng dần (keyset) — mọi workspace.
     */
    @Query("""
            select c.id from ProviderConnection c
            where c.id > :after
              and ((c.apiKeyEncrypted is not null and c.apiKeyEncrypted not like :currentPrefix)
                or (c.extraHeadersJson <> '{}' and c.extraHeadersJson not like :currentPrefix))
            order by c.id""")
    List<UUID> findIdsWithStaleSecrets(UUID after, String currentPrefix, Limit limit);

    /** Compare-and-swap: chỉ ghi khi giá trị chưa bị người dùng đổi kể từ lúc đọc. Không đổi {@code updatedAt}. */
    @Modifying
    @Query(
            "update ProviderConnection c set c.apiKeyEncrypted = :next where c.id = :id and c.apiKeyEncrypted = :expected")
    int swapApiKey(UUID id, String expected, String next);

    @Modifying
    @Query(
            "update ProviderConnection c set c.extraHeadersJson = :next where c.id = :id and c.extraHeadersJson = :expected")
    int swapExtraHeaders(UUID id, String expected, String next);
}
