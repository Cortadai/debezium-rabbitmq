package com.example.controller;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Controller para probar y verificar el estado de la cache.
 * Solo para propositos de desarrollo y testing.
 */
@Slf4j
@RestController
@RequestMapping("/api/cache")
@RequiredArgsConstructor
public class CacheTestController {

    private final RedisTemplate<String, Object> redisTemplate;

    /**
     * Simula poblar la cache (como haria tu app real al consultar la DB).
     *
     * Uso: POST /api/cache/populate/parametros
     */
    @PostMapping("/populate/{table}")
    public ResponseEntity<Map<String, Object>> populateCache(@PathVariable String table) {
        String cacheKey = "cache:" + table;

        // Simular datos cacheados
        Map<String, Object> mockData = new HashMap<>();
        mockData.put("_cached_at", Instant.now().toString());
        mockData.put("_table", table);
        mockData.put("_record_count", 5);
        mockData.put("data", "Datos de ejemplo para " + table);

        redisTemplate.opsForValue().set(cacheKey, mockData);

        log.info("Cache poblada: {}", cacheKey);

        return ResponseEntity.ok(Map.of(
                "message", "Cache populated successfully",
                "key", cacheKey,
                "data", mockData
        ));
    }

    /**
     * Obtiene el contenido de la cache para una tabla.
     *
     * Uso: GET /api/cache/parametros
     */
    @GetMapping("/{table}")
    public ResponseEntity<Map<String, Object>> getCache(@PathVariable String table) {
        String cacheKey = "cache:" + table;
        Object value = redisTemplate.opsForValue().get(cacheKey);

        return ResponseEntity.ok(Map.of(
                "key", cacheKey,
                "exists", value != null,
                "value", value != null ? value : "NOT_FOUND"
        ));
    }

    /**
     * Lista todas las keys de cache existentes.
     *
     * Uso: GET /api/cache/keys
     */
    @GetMapping("/keys")
    public ResponseEntity<Map<String, Object>> getAllKeys() {
        Set<String> keys = redisTemplate.keys("cache:*");

        return ResponseEntity.ok(Map.of(
                "count", keys != null ? keys.size() : 0,
                "keys", keys != null ? keys : Set.of()
        ));
    }

    /**
     * Elimina manualmente una key de cache.
     *
     * Uso: DELETE /api/cache/parametros
     */
    @DeleteMapping("/{table}")
    public ResponseEntity<Map<String, Object>> deleteCache(@PathVariable String table) {
        String cacheKey = "cache:" + table;
        Boolean deleted = redisTemplate.delete(cacheKey);

        return ResponseEntity.ok(Map.of(
                "key", cacheKey,
                "deleted", Boolean.TRUE.equals(deleted)
        ));
    }

    /**
     * Endpoint de health check simple.
     *
     * Uso: GET /api/cache/health
     */
    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health() {
        try {
            // Verificar conexion a Redis
            redisTemplate.opsForValue().get("health-check");
            return ResponseEntity.ok(Map.of(
                    "status", "UP",
                    "redis", "connected"
            ));
        } catch (Exception e) {
            return ResponseEntity.status(503).body(Map.of(
                    "status", "DOWN",
                    "redis", "error: " + e.getMessage()
            ));
        }
    }
}
