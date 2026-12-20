package com.tuna.chatbot.platform.usage.internal;

import com.tuna.chatbot.platform.usage.domain.ModelPrice;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ModelPriceRepository extends JpaRepository<ModelPrice, UUID> {

    List<ModelPrice> findByWorkspaceIdOrderByModelAsc(UUID workspaceId);

    Optional<ModelPrice> findByWorkspaceIdAndModel(UUID workspaceId, String model);

    long countByWorkspaceId(UUID workspaceId);
}
