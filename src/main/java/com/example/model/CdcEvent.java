package com.example.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Modelo que representa un evento CDC de Debezium.
 *
 * Los eventos transformados por ExtractNewRecordState incluyen:
 * - Los campos del registro (id, clave, valor, etc.)
 * - Campos especiales: __op, __table, __source_ts_ms
 */
@Data
@NoArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class CdcEvent {

    // Campo ID comun a todas las tablas
    private Long id;

    // Campos especiales anadidos por Debezium transform
    @JsonProperty("__op")
    private String operation;

    @JsonProperty("__table")
    private String table;

    @JsonProperty("__source_ts_ms")
    private Long sourceTimestamp;

    // Indica si el registro fue eliminado (para delete handling mode = rewrite)
    @JsonProperty("__deleted")
    private Boolean deleted;

    /**
     * Obtiene el nombre legible de la operacion.
     */
    public String getOperationName() {
        if (operation == null) return "UNKNOWN";
        return switch (operation) {
            case "c" -> "CREATE";
            case "u" -> "UPDATE";
            case "d" -> "DELETE";
            case "r" -> "READ";
            default -> "UNKNOWN";
        };
    }

    public boolean isCreate() {
        return "c".equals(operation);
    }

    public boolean isUpdate() {
        return "u".equals(operation);
    }

    public boolean isDelete() {
        return "d".equals(operation) || Boolean.TRUE.equals(deleted);
    }

    public boolean isRead() {
        return "r".equals(operation);
    }
}
