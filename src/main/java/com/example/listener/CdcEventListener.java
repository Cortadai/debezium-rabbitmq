package com.example.listener;

import com.example.config.RabbitConfig;
import com.example.service.CacheInvalidationService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

import static io.lettuce.core.pubsub.PubSubOutput.Type.message;

/**
 * Listener que consume eventos CDC de RabbitMQ
 * y delega la invalidacion de cache al servicio correspondiente.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CdcEventListener {

    private final CacheInvalidationService cacheService;
    private final ObjectMapper objectMapper;

    /**
     * Consume todos los eventos CDC.
     */
    @RabbitListener(queues = RabbitConfig.QUEUE_CDC)
    public void onCdcEvent(Message rawMessage) {
        try {
            // Convertir body a String
            String message = new String(rawMessage.getBody(), StandardCharsets.UTF_8);

            // Log del mensaje raw para debug
            log.info(">>> Mensaje CDC recibido (primeros 500 chars): {}",
                    message.length() > 500 ? message.substring(0, 500) + "..." : message);

            JsonNode event = objectMapper.readTree(message);

            // Extraer informacion del evento
            // El payload viene dentro de "payload" si no se usa transform
            JsonNode payload = event.has("payload") ? event.get("payload") : event;
            JsonNode after = payload.has("after") ? payload.get("after") : payload;
            JsonNode source = payload.has("source") ? payload.get("source") : null;

            String table = "unknown";
            String operation = "unknown";
            String recordId = "N/A";

            // Obtener tabla desde source
            if (source != null && source.has("table")) {
                table = source.get("table").asText();
            }

            // Obtener operacion
            if (payload.has("op")) {
                operation = payload.get("op").asText();
            }

            // Obtener ID
            if (after != null && after.has("id")) {
                recordId = after.get("id").asText();
            }

            String operationName = getOperationName(operation);

            log.info(">>> CDC Event parsed: table={}, operation={}, id={}", table, operationName, recordId);

            // Delegar al servicio de invalidacion
            cacheService.invalidate(table, operation, after != null ? after : payload);

            log.info(">>> Invalidacion completada para tabla: {}", table);

        } catch (Exception e) {
            log.error(">>> Error procesando evento CDC: {}", e.getMessage(), e);
            log.error(">>> Mensaje original: {}", message);
        }
    }

    private String getOperationName(String operation) {
        return switch (operation) {
            case "c" -> "CREATE";
            case "u" -> "UPDATE";
            case "d" -> "DELETE";
            case "r" -> "READ (snapshot)";
            default -> "UNKNOWN (" + operation + ")";
        };
    }
}
