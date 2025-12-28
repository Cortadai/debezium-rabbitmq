# CDC Consumer POC

POC de **Change Data Capture** con Debezium + RabbitMQ + Redis.

## Arquitectura

```
┌────────────┐         ┌─────────────────┐         ┌──────────┐
│ PostgreSQL │──WAL───▶│ Debezium Server │────────▶│ RabbitMQ │
└────────────┘         └─────────────────┘         └────┬─────┘
                                                        │
┌────────────┐         ┌─────────────────┐              │
│   Redis    │◀────────│   Spring Boot   │◀─────────────┘
│  (cache)   │         │   (Consumer)    │
└────────────┘         └─────────────────┘
```

## Quick Start (desde cero)

### 1. Iniciar infraestructura

```bash
cd C:\Users\david\Desktop\debezium\demo

# Eliminar contenedores y volumenes anteriores
docker compose down -v

# Levantar toda la infraestructura
docker compose up -d
```

### 2. Esperar a que todo este healthy (~30 segundos)

```bash
docker ps
```

Deberias ver 4 contenedores con estado `(healthy)`:
- `poc-postgres`
- `poc-rabbitmq`
- `poc-redis`
- `poc-debezium`

Y uno que termino exitosamente:
- `poc-rabbitmq-init` (Exited 0)

### 3. Iniciar la aplicacion Spring Boot

Desde IntelliJ o terminal:

```bash
./mvnw spring-boot:run
```

La app arranca en el **puerto 8081**.

### 4. Probar el flujo CDC completo

```bash
# 1. Poblar cache manualmente
docker exec poc-redis redis-cli SET "cache:parametros" "datos_de_prueba"

# 2. Verificar que existe
docker exec poc-redis redis-cli GET "cache:parametros"
# Output: "datos_de_prueba"

# 3. Hacer un cambio en la DB (esto dispara CDC)
docker exec poc-postgres psql -U pocuser -d pocdb -c "UPDATE parametros SET valor = 'nuevo_valor' WHERE id = 1;"

# 4. Verificar que la cache se invalido (esperar 1-2 segundos)
docker exec poc-redis redis-cli GET "cache:parametros"
# Output: (nil) <-- Cache invalidada!
```

## Endpoints de la App

| Metodo | Endpoint | Descripcion |
|--------|----------|-------------|
| POST | `/api/cache/populate/{table}` | Simula poblar la cache |
| GET | `/api/cache/{table}` | Ver estado de la cache |
| GET | `/api/cache/keys` | Listar todas las keys |
| DELETE | `/api/cache/{table}` | Eliminar cache manualmente |
| GET | `/actuator/health` | Health check |

## Servicios Docker

| Servicio | Puerto | Descripcion |
|----------|--------|-------------|
| PostgreSQL | 5432 | Base de datos origen con WAL habilitado |
| RabbitMQ | 5672 / 15672 | Broker de mensajes (15672 = Management UI) |
| Redis | 6379 | Cache |
| Debezium | 8080 | CDC Engine |
| Spring Boot | 8081 | Consumer App (local) |

## Estructura del Proyecto

```
demo/
├── docker-compose.yml              # Infraestructura completa
├── Dockerfile                      # Build de la app (opcional)
├── pom.xml                         # Dependencias Maven
│
├── config/
│   ├── debezium/
│   │   └── application.properties  # Config de Debezium Server
│   └── rabbitmq/
│       └── definitions.json        # Exchange/Queue predefinidos
│
├── db/init/
│   └── 01-schema.sql               # Schema inicial (parametros, categorias)
│
└── src/main/java/com/example/
    ├── DemoApplication.java
    ├── config/
    │   ├── RabbitConfig.java       # Exchange, Queue, Binding
    │   └── RedisConfig.java        # RedisTemplate
    ├── listener/
    │   └── CdcEventListener.java   # Consume eventos CDC de RabbitMQ
    ├── service/
    │   └── CacheInvalidationService.java  # Logica de invalidacion
    ├── controller/
    │   └── CacheTestController.java       # Endpoints de prueba
    └── model/
        └── CdcEvent.java           # Modelo de evento (opcional)
```

## Comandos Utiles

```bash
# Ver logs de todos los servicios
docker compose logs -f

# Ver logs de Debezium
docker compose logs -f debezium

# Conectar a PostgreSQL
docker exec -it poc-postgres psql -U pocuser -d pocdb

# Ver datos en las tablas
docker exec poc-postgres psql -U pocuser -d pocdb -c "SELECT * FROM parametros;"

# Ver slots de replicacion
docker exec poc-postgres psql -U pocuser -d pocdb -c "SELECT * FROM pg_replication_slots;"

# Ver exchanges en RabbitMQ
docker exec poc-rabbitmq rabbitmqctl list_exchanges

# Ver queues en RabbitMQ
docker exec poc-rabbitmq rabbitmqctl list_queues name messages consumers

# Ver keys en Redis
docker exec poc-redis redis-cli KEYS "*"

# Parar todo
docker compose down

# Parar y eliminar volumenes (reset completo)
docker compose down -v
```

## Flujo CDC Explicado

1. **PostgreSQL** tiene habilitado `wal_level=logical` para CDC
2. **Debezium Server** se conecta al WAL y detecta cambios en las tablas `parametros` y `categorias`
3. **Debezium** envia el evento al exchange `cdc.events` de **RabbitMQ**
4. El mensaje se enruta a la queue `cdc.changes` (routing key: `cdc.changes`)
5. **Spring Boot** consume el mensaje con `@RabbitListener`
6. `CacheInvalidationService` elimina las keys correspondientes en **Redis**

## Troubleshooting

### Debezium no arranca

```bash
# Ver logs de debezium
docker compose logs debezium

# Reiniciar solo debezium
docker compose restart debezium
```

### La app no recibe mensajes

1. Verificar que hay 1 consumidor en la cola:
```bash
docker exec poc-rabbitmq rabbitmqctl list_queues name messages consumers
```

2. Verificar que no hay otra app consumiendo (puerto 8081)

### Reset completo

```bash
docker compose down -v
docker compose up -d
```

## Tablas monitoreadas

Configuradas en `config/debezium/application.properties`:

```properties
debezium.source.table.include.list=public.parametros,public.categorias
```

Para agregar mas tablas, modificar esta linea y reiniciar Debezium.
