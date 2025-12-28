package com.example.config;

import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.SimpleMessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitConfig {

    public static final String EXCHANGE_CDC = "cdc.events";
    public static final String QUEUE_CDC = "cdc.changes";
    public static final String ROUTING_KEY = "cdc.changes";

    // Exchange tipo topic
    @Bean
    public TopicExchange cdcExchange() {
        return new TopicExchange(EXCHANGE_CDC, true, false);
    }

    // Queue unica para todos los eventos CDC
    @Bean
    public Queue cdcQueue() {
        return QueueBuilder.durable(QUEUE_CDC).build();
    }

    // Binding: Exchange -> Queue
    @Bean
    public Binding cdcBinding(Queue cdcQueue, TopicExchange cdcExchange) {
        return BindingBuilder
                .bind(cdcQueue)
                .to(cdcExchange)
                .with(ROUTING_KEY);
    }

    // Container factory para recibir mensajes como String raw (JSON de Debezium)
    @Bean
    public SimpleRabbitListenerContainerFactory rabbitListenerContainerFactory(ConnectionFactory connectionFactory) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setMessageConverter(new SimpleMessageConverter());
        return factory;
    }

    @Bean
    public RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory) {
        return new RabbitTemplate(connectionFactory);
    }
}
