package com.example;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * CDC Consumer Application
 *
 * POC de Change Data Capture con Debezium + RabbitMQ + Redis.
 *
 * Esta aplicacion:
 * - Consume eventos CDC de RabbitMQ (publicados por Debezium)
 * - Invalida la cache de Redis cuando detecta cambios en las tablas monitoreadas
 * - Expone endpoints REST para probar el estado de la cache
 */
@Slf4j
@SpringBootApplication
public class DemoApplication {

    public static void main(String[] args) {
        SpringApplication.run(DemoApplication.class, args);
        log.info("===========================================");
        log.info("  CDC Consumer Application Started");
        log.info("  API disponible en: http://localhost:8081");
        log.info("===========================================");
    }
}
