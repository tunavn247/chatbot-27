package com.tuna.chatbot.platform.usage.domain;

import com.tuna.chatbot.platform.shared.id.Ids;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** CF-15: giá một model (theo một triệu token) do quản trị viên workspace nhập. */
@Entity
@Table(name = "model_prices")
public class ModelPrice {

    @Id
    private UUID id;

    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(nullable = false)
    private String model;

    @Column(name = "input_per_mtok", nullable = false, precision = 13, scale = 6)
    private BigDecimal inputPerMtok;

    @Column(name = "output_per_mtok", nullable = false, precision = 13, scale = 6)
    private BigDecimal outputPerMtok;

    @Column(nullable = false)
    private String currency;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected ModelPrice() {}

    public ModelPrice(UUID workspaceId, String model) {
        this.id = Ids.newId();
        this.workspaceId = workspaceId;
        this.model = model;
        this.createdAt = Instant.now();
    }

    public void update(BigDecimal inputPerMtok, BigDecimal outputPerMtok, String currency) {
        this.inputPerMtok = inputPerMtok;
        this.outputPerMtok = outputPerMtok;
        this.currency = currency;
        this.updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getWorkspaceId() {
        return workspaceId;
    }

    public String getModel() {
        return model;
    }

    public BigDecimal getInputPerMtok() {
        return inputPerMtok;
    }

    public BigDecimal getOutputPerMtok() {
        return outputPerMtok;
    }

    public String getCurrency() {
        return currency;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
