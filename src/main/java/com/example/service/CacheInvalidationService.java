package com.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.util.Set;

/**
 * Servicio responsable de invalidar la cache de Redis
 * cuando se detectan cambios en las tablas monitoreadas.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CacheInvalidationService {

    private final RedisTemplate<String, Object> redisTemplate;

    private static final String CACHE_PREFIX = "cache:";

    /**
     * Invalida la cache segun el evento CDC recibido.
     *
     * @param table     Nombre de la tabla que cambio
     * @param operation Tipo de operacion (c=create, u=update, d=delete)
     * @param event     Evento completo en formato JSON
     */
    public void invalidate(String table, String operation, JsonNode event) {
        log.debug("Procesando invalidacion para tabla={}, op={}", table, operation);

        // Estrategia: Invalidar toda la cache de la tabla
        // (apropiado cuando la tabla se consulta como conjunto)
        invalidateTableCache(table);

        // Opcionalmente, tambien podemos invalidar registros individuales
        if (event.has("id")) {
            invalidateRecordCache(table, event.get("id").asText());
        }
    }

    /**
     * Invalida toda la cache de una tabla.
     */
    private void invalidateTableCache(String table) {
        String cacheKey = CACHE_PREFIX + table;

        // Eliminar la key principal
        Boolean deleted = redisTemplate.delete(cacheKey);

        // Tambien eliminar cualquier key con patron cache:tabla:*
        Set<String> keys = redisTemplate.keys(cacheKey + ":*");
        if (keys != null && !keys.isEmpty()) {
            Long deletedCount = redisTemplate.delete(keys);
            log.info("Invalidadas {} keys adicionales con patron {}:*", deletedCount, cacheKey);
        }

        if (Boolean.TRUE.equals(deleted)) {
            log.info("Cache invalidada: {}", cacheKey);
        } else {
            log.debug("Key no existia en cache: {}", cacheKey);
        }
    }

    /**
     * Invalida un registro especifico en cache.
     */
    private void invalidateRecordCache(String table, String recordId) {
        String cacheKey = CACHE_PREFIX + table + ":" + recordId;
        Boolean deleted = redisTemplate.delete(cacheKey);

        if (Boolean.TRUE.equals(deleted)) {
            log.info("Cache de registro invalidada: {}", cacheKey);
        }
    }

    /**
     * Actualiza directamente el valor en cache (sin esperar proxima consulta).
     * Util cuando el evento trae todos los datos necesarios.
     */
    public void updateCache(String table, String recordId, Object data) {
        String cacheKey = CACHE_PREFIX + table + ":" + recordId;
        redisTemplate.opsForValue().set(cacheKey, data);
        log.info("Cache actualizada directamente: {}", cacheKey);
    }
}
