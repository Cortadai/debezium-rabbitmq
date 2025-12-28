# SPEC: POC de Change Data Capture con Debezium + RabbitMQ + Redis

> **Estado:** COMPLETADO
> **Implementacion:** Ver [`demo/README.md`](./demo/README.md) para instrucciones de uso.

---

> **Objetivo:** Aprender progresivamente CDC (Change Data Capture) implementando una solución real de invalidación de caché.

---

## Contexto del Problema

```
┌─────────────────────────────────────────────────────────────────────────────┐
│                           PROBLEMA A RESOLVER                               │
└─────────────────────────────────────────────────────────────────────────────┘

Tenemos tablas "maestras" (parámetros, configuración, catálogos) que:
- Se consultan constantemente por usuarios
- Se cachean en Redis para rendimiento
- Pueden ser modificadas por:
  - La aplicación Spring Boot
  - Admins directamente en la DB
  - Scripts/procedimientos almacenados
  - Imports masivos

NECESIDAD: Cuando cualquier fuente modifique estas tablas, Redis debe
           invalidar/actualizar su caché automáticamente.

SOLUCIÓN: Change Data Capture (CDC) con Debezium
```

---

## Arquitectura Objetivo

```
┌───────────────┐
│   Cualquier   │
│    fuente     │
│  de cambios   │
└───────┬───────┘
        │ INSERT/UPDATE/DELETE
        ▼
┌───────────────┐         ┌─────────────────┐         ┌──────────┐
│  PostgreSQL   │──WAL───▶│ Debezium Server │────────▶│ RabbitMQ │
│               │         │   (standalone)  │         └────┬─────┘
└───────────────┘         └─────────────────┘              │
                                                           ▼
┌───────────────┐         ┌─────────────────┐         ┌──────────┐
│    Redis      │◀────────│   Spring Boot   │◀────────│  Queue   │
│   (caché)     │ invalidar│   (Consumer)   │ consume │          │
└───────────────┘         └─────────────────┘         └──────────┘
```

---

## Fases de Aprendizaje

| Fase | Objetivo | Tecnologías | Duración Estimada |
|------|----------|-------------|-------------------|
| 0 | Setup del entorno | Docker, Docker Compose | - |
| 1 | PostgreSQL con replicación lógica | PostgreSQL, WAL | - |
| 2 | RabbitMQ básico | RabbitMQ, AMQP | - |
| 3 | Debezium Server | Debezium, CDC | - |
| 4 | Consumer Spring Boot | Spring AMQP | - |
| 5 | Integración con Redis | Spring Data Redis | - |
| 6 | Testing y observabilidad | Testing, Monitoreo | - |

---

# FASE 0: Setup del Entorno

## Objetivos de Aprendizaje
- [ ] Entender la estructura del proyecto
- [ ] Configurar Docker Compose para desarrollo local
- [ ] Verificar que todos los servicios arrancan correctamente

## Estructura del Proyecto

```
debezium-poc/
├── docker-compose.yml           # Orquestación de servicios
├── docker-compose.override.yml  # Configuración local (opcional)
│
├── config/
│   └── debezium/
│       └── application.properties   # Config de Debezium Server
│
├── db/
│   └── init/
│       └── 01-schema.sql        # Schema inicial de PostgreSQL
│
├── consumer-app/                # Aplicación Spring Boot
│   ├── pom.xml
│   └── src/
│       └── main/
│           ├── java/
│           │   └── com/example/cdcconsumer/
│           │       ├── CdcConsumerApplication.java
│           │       ├── config/
│           │       ├── listener/
│           │       └── service/
│           └── resources/
│               └── application.yml
│
├── scripts/
│   ├── test-insert.sql          # Scripts de prueba
│   ├── test-update.sql
│   └── test-delete.sql
│
└── docs/
    └── SPEC-debezium-poc.md     # Este documento
```

## Ejercicio 0.1: Crear estructura base

```bash
# Crear directorios
mkdir -p debezium-poc/{config/debezium,db/init,consumer-app,scripts,docs}
cd debezium-poc
```

## Ejercicio 0.2: Docker Compose inicial (solo infra)

Crear `docker-compose.yml`:

```yaml
version: '3.8'

services:
  # ============================================
  # POSTGRESQL - Base de datos origen
  # ============================================
  postgres:
    image: postgres:15-alpine
    container_name: poc-postgres
    environment:
      POSTGRES_DB: pocdb
      POSTGRES_USER: pocuser
      POSTGRES_PASSWORD: pocpass
    # IMPORTANTE: Habilitar WAL para CDC
    command:
      - "postgres"
      - "-c"
      - "wal_level=logical"
      - "-c"
      - "max_replication_slots=4"
      - "-c"
      - "max_wal_senders=4"
    ports:
      - "5432:5432"
    volumes:
      - postgres_data:/var/lib/postgresql/data
      - ./db/init:/docker-entrypoint-initdb.d:ro
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U pocuser -d pocdb"]
      interval: 10s
      timeout: 5s
      retries: 5

  # ============================================
  # RABBITMQ - Broker de mensajes
  # ============================================
  rabbitmq:
    image: rabbitmq:3.12-management-alpine
    container_name: poc-rabbitmq
    environment:
      RABBITMQ_DEFAULT_USER: guest
      RABBITMQ_DEFAULT_PASS: guest
    ports:
      - "5672:5672"    # AMQP
      - "15672:15672"  # Management UI
    volumes:
      - rabbitmq_data:/var/lib/rabbitmq
    healthcheck:
      test: ["CMD", "rabbitmq-diagnostics", "check_running"]
      interval: 10s
      timeout: 5s
      retries: 5

  # ============================================
  # REDIS - Caché
  # ============================================
  redis:
    image: redis:7-alpine
    container_name: poc-redis
    ports:
      - "6379:6379"
    volumes:
      - redis_data:/data
    healthcheck:
      test: ["CMD", "redis-cli", "ping"]
      interval: 10s
      timeout: 5s
      retries: 5

volumes:
  postgres_data:
  rabbitmq_data:
  redis_data:
```

## Ejercicio 0.3: Verificar servicios

```bash
# Arrancar infraestructura
docker compose up -d postgres rabbitmq redis

# Verificar que están corriendo
docker compose ps

# Ver logs si hay problemas
docker compose logs -f postgres
```

### Checklist de Verificación

- [ ] PostgreSQL responde: `docker exec poc-postgres psql -U pocuser -d pocdb -c "SELECT 1"`
- [ ] RabbitMQ UI accesible: http://localhost:15672 (guest/guest)
- [ ] Redis responde: `docker exec poc-redis redis-cli ping`

---

# FASE 1: PostgreSQL con Replicación Lógica

## Objetivos de Aprendizaje
- [ ] Entender qué es el WAL (Write-Ahead Log)
- [ ] Configurar PostgreSQL para replicación lógica
- [ ] Crear el schema de tablas a monitorear
- [ ] Verificar que PostgreSQL está listo para CDC

## Conceptos Clave

### ¿Qué es el WAL?
```
┌─────────────────────────────────────────────────────────────────────────────┐
│ WAL (Write-Ahead Log) = "Diario" de la base de datos                        │
│                                                                             │
│ Cada INSERT/UPDATE/DELETE se escribe PRIMERO en el WAL, LUEGO en las tablas│
│                                                                             │
│ PostgreSQL usa el WAL para:                                                 │
│   1. Recuperación ante fallos (crash recovery)                              │
│   2. Replicación a otras instancias                                         │
│   3. CDC - Change Data Capture (lo que vamos a usar)                        │
│                                                                             │
│ wal_level=logical → Incluye info suficiente para reconstruir los cambios   │
└─────────────────────────────────────────────────────────────────────────────┘
```

### Niveles de WAL
| Nivel | Información incluida | Uso |
|-------|---------------------|-----|
| `minimal` | Solo crash recovery | Por defecto |
| `replica` | + Replicación física | Réplicas standby |
| `logical` | + Datos de cambios | CDC, Debezium |

## Ejercicio 1.1: Schema inicial

Crear `db/init/01-schema.sql`:

```sql
-- ============================================
-- SCHEMA PARA POC DE CDC
-- ============================================

-- Tabla de parámetros del sistema (la que vamos a cachear)
CREATE TABLE parametros (
    id SERIAL PRIMARY KEY,
    clave VARCHAR(100) NOT NULL UNIQUE,
    valor TEXT NOT NULL,
    descripcion TEXT,
    activo BOOLEAN DEFAULT true,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Tabla de categorías (otra tabla master para cachear)
CREATE TABLE categorias (
    id SERIAL PRIMARY KEY,
    codigo VARCHAR(50) NOT NULL UNIQUE,
    nombre VARCHAR(200) NOT NULL,
    padre_id INTEGER REFERENCES categorias(id),
    orden INTEGER DEFAULT 0,
    activo BOOLEAN DEFAULT true,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Trigger para actualizar updated_at automáticamente
CREATE OR REPLACE FUNCTION update_updated_at()
RETURNS TRIGGER AS $$
BEGIN
    NEW.updated_at = CURRENT_TIMESTAMP;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_parametros_updated
    BEFORE UPDATE ON parametros
    FOR EACH ROW EXECUTE FUNCTION update_updated_at();

CREATE TRIGGER trg_categorias_updated
    BEFORE UPDATE ON categorias
    FOR EACH ROW EXECUTE FUNCTION update_updated_at();

-- Datos iniciales de prueba
INSERT INTO parametros (clave, valor, descripcion) VALUES
    ('MAX_INTENTOS_LOGIN', '3', 'Máximo de intentos de login antes de bloqueo'),
    ('TIMEOUT_SESION', '3600', 'Timeout de sesión en segundos'),
    ('MODO_MANTENIMIENTO', 'false', 'Activa el modo mantenimiento'),
    ('VERSION_API', '1.0.0', 'Versión actual de la API'),
    ('EMAIL_SOPORTE', 'soporte@empresa.com', 'Email de contacto de soporte');

INSERT INTO categorias (codigo, nombre, orden) VALUES
    ('ELECTRONICA', 'Electrónica', 1),
    ('ROPA', 'Ropa y Accesorios', 2),
    ('HOGAR', 'Hogar y Jardín', 3);

INSERT INTO categorias (codigo, nombre, padre_id, orden) VALUES
    ('MOVILES', 'Teléfonos Móviles', 1, 1),
    ('LAPTOPS', 'Portátiles', 1, 2),
    ('CAMISETAS', 'Camisetas', 2, 1);

-- ============================================
-- VERIFICAR CONFIGURACIÓN DE REPLICACIÓN
-- ============================================

-- Esta query debe devolver 'logical'
-- SELECT name, setting FROM pg_settings WHERE name = 'wal_level';
```

## Ejercicio 1.2: Recrear PostgreSQL con schema

```bash
# Parar y eliminar el contenedor actual
docker compose down -v postgres

# Volver a crear (ejecutará el script de init)
docker compose up -d postgres

# Esperar a que arranque
sleep 5

# Verificar configuración WAL
docker exec poc-postgres psql -U pocuser -d pocdb -c \
  "SELECT name, setting FROM pg_settings WHERE name IN ('wal_level', 'max_replication_slots', 'max_wal_senders');"
```

**Resultado esperado:**
```
        name         | setting
---------------------+---------
 max_replication_slots | 4
 max_wal_senders       | 4
 wal_level             | logical
```

## Ejercicio 1.3: Verificar datos iniciales

```bash
docker exec poc-postgres psql -U pocuser -d pocdb -c "SELECT * FROM parametros;"
docker exec poc-postgres psql -U pocuser -d pocdb -c "SELECT * FROM categorias;"
```

## Ejercicio 1.4: Entender slots de replicación

```sql
-- Los slots de replicación son "marcadores" que indican
-- hasta dónde ha leído un consumidor del WAL

-- Ver slots existentes (debería estar vacío)
SELECT * FROM pg_replication_slots;

-- Debezium creará uno automáticamente cuando conecte
-- Lo veremos más adelante
```

### Checklist Fase 1

- [ ] PostgreSQL tiene `wal_level=logical`
- [ ] Tablas `parametros` y `categorias` creadas
- [ ] Datos de prueba insertados
- [ ] Entiendes qué es el WAL y para qué sirve

---

# FASE 2: RabbitMQ Básico

## Objetivos de Aprendizaje
- [ ] Entender conceptos de RabbitMQ: exchanges, queues, bindings
- [ ] Configurar exchange y queue para recibir eventos CDC
- [ ] Practicar envío/recepción manual de mensajes

## Conceptos Clave

```
┌─────────────────────────────────────────────────────────────────────────────┐
│                        MODELO DE RABBITMQ                                   │
├─────────────────────────────────────────────────────────────────────────────┤
│                                                                             │
│   Producer ──▶ Exchange ──▶ Queue ──▶ Consumer                             │
│                    │                                                        │
│                    │ (routing rules)                                        │
│                    │                                                        │
│   Exchange tipos:                                                           │
│   - direct:  routing_key exacto                                            │
│   - topic:   routing_key con wildcards (*.error, audit.#)                  │
│   - fanout:  broadcast a todas las queues                                  │
│   - headers: basado en headers del mensaje                                 │
│                                                                             │
└─────────────────────────────────────────────────────────────────────────────┘
```

### Modelo para nuestra POC

```
Debezium ──▶ Exchange "cdc.events" (topic)
                    │
                    ├── routing_key: "pocdb.public.parametros" ──▶ Queue "cdc.parametros"
                    │
                    └── routing_key: "pocdb.public.categorias" ──▶ Queue "cdc.categorias"
                                                                        │
                                                                        ▼
                                                              Spring Boot Consumer
```

## Ejercicio 2.1: Explorar RabbitMQ Management UI

1. Abrir http://localhost:15672
2. Login: guest / guest
3. Explorar las pestañas:
   - **Overview**: Estado general
   - **Connections**: Clientes conectados
   - **Channels**: Canales de comunicación
   - **Exchanges**: Puntos de entrada de mensajes
   - **Queues**: Colas de mensajes

## Ejercicio 2.2: Crear Exchange y Queues manualmente

Desde la UI de RabbitMQ (http://localhost:15672):

### Crear Exchange
1. Ir a pestaña "Exchanges"
2. Add new exchange:
   - Name: `cdc.events`
   - Type: `topic`
   - Durable: Yes
   - Click "Add exchange"

### Crear Queues
1. Ir a pestaña "Queues"
2. Add queue:
   - Name: `cdc.parametros`
   - Durable: Yes
   - Click "Add queue"
3. Repetir para `cdc.categorias`

### Crear Bindings
1. Click en queue `cdc.parametros`
2. En "Bindings" → "Add binding from this queue"
   - From exchange: `cdc.events`
   - Routing key: `pocdb.public.parametros`
   - Click "Bind"
3. Repetir para `cdc.categorias` con routing key `pocdb.public.categorias`

## Ejercicio 2.3: Probar envío/recepción manual

Desde la UI, en el Exchange `cdc.events`:

1. Ir a "Publish message"
2. Routing key: `pocdb.public.parametros`
3. Payload:
```json
{
  "test": "mensaje de prueba",
  "timestamp": "2024-01-01T12:00:00Z"
}
```
4. Click "Publish message"

Verificar en la Queue `cdc.parametros`:
1. Ir a Queues → `cdc.parametros`
2. "Get messages" → Get Message(s)
3. Deberías ver el mensaje publicado

## Ejercicio 2.4: Script de setup automático (opcional)

Crear `scripts/setup-rabbitmq.sh`:

```bash
#!/bin/bash
# Script para configurar RabbitMQ automáticamente

RABBITMQ_HOST="localhost"
RABBITMQ_PORT="15672"
RABBITMQ_USER="guest"
RABBITMQ_PASS="guest"

BASE_URL="http://${RABBITMQ_HOST}:${RABBITMQ_PORT}/api"
AUTH="-u ${RABBITMQ_USER}:${RABBITMQ_PASS}"

echo "Creando exchange cdc.events..."
curl -s ${AUTH} -X PUT "${BASE_URL}/exchanges/%2F/cdc.events" \
  -H "content-type: application/json" \
  -d '{"type":"topic","durable":true}'

echo "Creando queue cdc.parametros..."
curl -s ${AUTH} -X PUT "${BASE_URL}/queues/%2F/cdc.parametros" \
  -H "content-type: application/json" \
  -d '{"durable":true}'

echo "Creando queue cdc.categorias..."
curl -s ${AUTH} -X PUT "${BASE_URL}/queues/%2F/cdc.categorias" \
  -H "content-type: application/json" \
  -d '{"durable":true}'

echo "Creando binding parametros..."
curl -s ${AUTH} -X POST "${BASE_URL}/bindings/%2F/e/cdc.events/q/cdc.parametros" \
  -H "content-type: application/json" \
  -d '{"routing_key":"pocdb.public.parametros"}'

echo "Creando binding categorias..."
curl -s ${AUTH} -X POST "${BASE_URL}/bindings/%2F/e/cdc.events/q/cdc.categorias" \
  -H "content-type: application/json" \
  -d '{"routing_key":"pocdb.public.categorias"}'

echo "Setup completado!"
```

### Checklist Fase 2

- [ ] Entiendes la diferencia entre Exchange, Queue y Binding
- [ ] Exchange `cdc.events` creado (tipo topic)
- [ ] Queues `cdc.parametros` y `cdc.categorias` creadas
- [ ] Bindings configurados con routing keys correctos
- [ ] Puedes enviar/recibir mensajes de prueba manualmente

---

# FASE 3: Debezium Server

## Objetivos de Aprendizaje
- [ ] Configurar Debezium Server para conectar PostgreSQL → RabbitMQ
- [ ] Entender los eventos que genera Debezium
- [ ] Ver CDC en acción con cambios reales

## Conceptos Clave

```
┌─────────────────────────────────────────────────────────────────────────────┐
│                     DEBEZIUM SERVER                                         │
├─────────────────────────────────────────────────────────────────────────────┤
│                                                                             │
│  Debezium Server es un runtime standalone que:                              │
│                                                                             │
│  1. Conecta a PostgreSQL y lee el WAL (usando pgoutput plugin)             │
│  2. Convierte cambios en eventos JSON                                       │
│  3. Envía eventos a un "sink" (RabbitMQ en nuestro caso)                   │
│  4. Guarda el "offset" (posición en el WAL) para no perder eventos         │
│                                                                             │
│  Componentes:                                                               │
│  - Source: Conector de PostgreSQL                                          │
│  - Sink: Adaptador de RabbitMQ                                             │
│  - Offset Storage: Donde guarda "por dónde va"                             │
│                                                                             │
└─────────────────────────────────────────────────────────────────────────────┘
```

### Estructura de un evento Debezium

```json
{
  "schema": { ... },
  "payload": {
    "before": null,                    // Estado anterior (null en INSERT)
    "after": {                         // Estado nuevo
      "id": 1,
      "clave": "MAX_INTENTOS_LOGIN",
      "valor": "5"
    },
    "source": {
      "version": "2.7.0.Final",
      "connector": "postgresql",
      "name": "pocdb",
      "ts_ms": 1704067200000,
      "db": "pocdb",
      "schema": "public",
      "table": "parametros"
    },
    "op": "u",                         // c=create, u=update, d=delete, r=read
    "ts_ms": 1704067200123
  }
}
```

## Ejercicio 3.1: Configuración de Debezium Server

Crear `config/debezium/application.properties`:

```properties
# ============================================
# DEBEZIUM SERVER - CONFIGURACIÓN
# ============================================

# --- SINK: RabbitMQ ---
debezium.sink.type=rabbitmq
debezium.sink.rabbitmq.connection.host=rabbitmq
debezium.sink.rabbitmq.connection.port=5672
debezium.sink.rabbitmq.connection.username=guest
debezium.sink.rabbitmq.connection.password=guest

# Exchange donde publicar eventos
debezium.sink.rabbitmq.exchange=cdc.events
debezium.sink.rabbitmq.routingKey=${topic}

# --- SOURCE: PostgreSQL ---
debezium.source.connector.class=io.debezium.connector.postgresql.PostgresConnector
debezium.source.database.hostname=postgres
debezium.source.database.port=5432
debezium.source.database.user=pocuser
debezium.source.database.password=pocpass
debezium.source.database.dbname=pocdb

# Nombre del conector (usado en routing keys)
debezium.source.topic.prefix=pocdb

# Plugin de PostgreSQL para replicación lógica
debezium.source.plugin.name=pgoutput

# Tablas a monitorear
debezium.source.table.include.list=public.parametros,public.categorias

# --- OFFSET STORAGE ---
# Donde Debezium guarda "por dónde va" en el WAL
debezium.source.offset.storage=org.apache.kafka.connect.storage.FileOffsetBackingStore
debezium.source.offset.storage.file.filename=/debezium/data/offsets.dat
debezium.source.offset.flush.interval.ms=10000

# --- SCHEMA HISTORY ---
# Para rastrear cambios de schema (DDL)
debezium.source.schema.history.internal=io.debezium.storage.file.history.FileSchemaHistory
debezium.source.schema.history.internal.file.filename=/debezium/data/schema-history.dat

# --- TRANSFORMS ---
# Simplificar el formato del mensaje (opcional pero recomendado)
debezium.transforms=unwrap
debezium.transforms.unwrap.type=io.debezium.transforms.ExtractNewRecordState
debezium.transforms.unwrap.drop.tombstones=true
debezium.transforms.unwrap.delete.handling.mode=rewrite
debezium.transforms.unwrap.add.fields=op,table,source.ts_ms

# --- FORMATO ---
debezium.format.key=json
debezium.format.value=json

# --- QUARKUS (runtime de Debezium Server) ---
quarkus.http.port=8080
quarkus.log.level=INFO
quarkus.log.category."io.debezium".level=INFO
```

## Ejercicio 3.2: Añadir Debezium Server a Docker Compose

Añadir a `docker-compose.yml`:

```yaml
  # ============================================
  # DEBEZIUM SERVER - CDC Engine
  # ============================================
  debezium:
    image: debezium/server:2.7
    container_name: poc-debezium
    depends_on:
      postgres:
        condition: service_healthy
      rabbitmq:
        condition: service_healthy
    ports:
      - "8080:8080"
    volumes:
      - ./config/debezium:/debezium/conf:ro
      - debezium_data:/debezium/data
    environment:
      - DEBEZIUM_SINK_TYPE=rabbitmq
    healthcheck:
      test: ["CMD", "curl", "-f", "http://localhost:8080/q/health"]
      interval: 10s
      timeout: 5s
      retries: 10
      start_period: 30s

# Añadir al final en volumes:
  debezium_data:
```

## Ejercicio 3.3: Arrancar Debezium y verificar

```bash
# Arrancar todos los servicios
docker compose up -d

# Ver logs de Debezium (esperar a que conecte)
docker compose logs -f debezium
```

**Buscar en los logs:**
```
INFO  [io.deb.con.pos.PostgresConnector] - Postgres server... version
INFO  [io.deb.pip.sou.AbstractSnapshotChangeEventSource] - Snapshot completed
INFO  [io.deb.pip.sou.AbstractStreamingChangeEventSource] - Streaming changes
```

## Ejercicio 3.4: Verificar slot de replicación

```bash
docker exec poc-postgres psql -U pocuser -d pocdb -c \
  "SELECT slot_name, plugin, slot_type, active FROM pg_replication_slots;"
```

**Resultado esperado:**
```
    slot_name    |  plugin  | slot_type | active
-----------------+----------+-----------+--------
 debezium        | pgoutput | logical   | t
```

## Ejercicio 3.5: ¡CDC en acción!

### Hacer un cambio en PostgreSQL

```bash
# UPDATE
docker exec poc-postgres psql -U pocuser -d pocdb -c \
  "UPDATE parametros SET valor = '5' WHERE clave = 'MAX_INTENTOS_LOGIN';"
```

### Ver el evento en RabbitMQ

1. Ir a http://localhost:15672
2. Queues → `cdc.parametros`
3. Get messages

**Deberías ver algo como:**
```json
{
  "id": 1,
  "clave": "MAX_INTENTOS_LOGIN",
  "valor": "5",
  "descripcion": "Máximo de intentos de login antes de bloqueo",
  "activo": true,
  "created_at": "2024-01-01T12:00:00.000000Z",
  "updated_at": "2024-01-01T12:30:00.000000Z",
  "__op": "u",
  "__table": "parametros",
  "__source_ts_ms": "1704067800000"
}
```

### Probar otros tipos de operaciones

```bash
# INSERT
docker exec poc-postgres psql -U pocuser -d pocdb -c \
  "INSERT INTO parametros (clave, valor, descripcion) VALUES ('NUEVO_PARAM', 'valor_test', 'Parámetro de prueba');"

# DELETE
docker exec poc-postgres psql -U pocuser -d pocdb -c \
  "DELETE FROM parametros WHERE clave = 'NUEVO_PARAM';"
```

### Checklist Fase 3

- [ ] Debezium Server arranca sin errores
- [ ] Slot de replicación `debezium` creado en PostgreSQL
- [ ] Los eventos CDC llegan a las queues de RabbitMQ
- [ ] Puedes ver eventos de INSERT, UPDATE, DELETE
- [ ] Entiendes la estructura del evento Debezium

---

# FASE 4: Consumer Spring Boot

## Objetivos de Aprendizaje
- [ ] Crear aplicación Spring Boot que consume eventos CDC
- [ ] Parsear y procesar eventos de Debezium
- [ ] Implementar lógica de invalidación de caché

## Ejercicio 4.1: Crear proyecto Spring Boot

Crear `consumer-app/pom.xml`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0
         http://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-parent</artifactId>
        <version>3.2.1</version>
        <relativePath/>
    </parent>

    <groupId>com.example</groupId>
    <artifactId>cdc-consumer</artifactId>
    <version>1.0.0-SNAPSHOT</version>
    <name>CDC Consumer</name>
    <description>Consumer de eventos CDC de Debezium</description>

    <properties>
        <java.version>17</java.version>
    </properties>

    <dependencies>
        <!-- Spring Boot Starters -->
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-amqp</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-data-redis</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-actuator</artifactId>
        </dependency>

        <!-- JSON -->
        <dependency>
            <groupId>com.fasterxml.jackson.core</groupId>
            <artifactId>jackson-databind</artifactId>
        </dependency>
        <dependency>
            <groupId>com.fasterxml.jackson.datatype</groupId>
            <artifactId>jackson-datatype-jsr310</artifactId>
        </dependency>

        <!-- Lombok (opcional pero útil) -->
        <dependency>
            <groupId>org.projectlombok</groupId>
            <artifactId>lombok</artifactId>
            <optional>true</optional>
        </dependency>

        <!-- Testing -->
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
        <dependency>
            <groupId>org.springframework.amqp</groupId>
            <artifactId>spring-rabbit-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>

    <build>
        <plugins>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
                <configuration>
                    <excludes>
                        <exclude>
                            <groupId>org.projectlombok</groupId>
                            <artifactId>lombok</artifactId>
                        </exclude>
                    </excludes>
                </configuration>
            </plugin>
        </plugins>
    </build>
</project>
```

## Ejercicio 4.2: Configuración de la aplicación

Crear `consumer-app/src/main/resources/application.yml`:

```yaml
spring:
  application:
    name: cdc-consumer

  # RabbitMQ
  rabbitmq:
    host: localhost
    port: 5672
    username: guest
    password: guest

  # Redis
  data:
    redis:
      host: localhost
      port: 6379

  # Jackson
  jackson:
    serialization:
      write-dates-as-timestamps: false
    deserialization:
      fail-on-unknown-properties: false

# Actuator
management:
  endpoints:
    web:
      exposure:
        include: health,info,metrics

# Logging
logging:
  level:
    com.example.cdcconsumer: DEBUG
    org.springframework.amqp: INFO
```

## Ejercicio 4.3: Clase principal

Crear `consumer-app/src/main/java/com/example/cdcconsumer/CdcConsumerApplication.java`:

```java
package com.example.cdcconsumer;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class CdcConsumerApplication {
    public static void main(String[] args) {
        SpringApplication.run(CdcConsumerApplication.class, args);
    }
}
```

## Ejercicio 4.4: Modelo del evento CDC

Crear `consumer-app/src/main/java/com/example/cdcconsumer/model/CdcEvent.java`:

```java
package com.example.cdcconsumer.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import java.util.Map;

@Data
public class CdcEvent {

    // Campos añadidos por el transform de Debezium
    @JsonProperty("__op")
    private String operation;  // c=create, u=update, d=delete

    @JsonProperty("__table")
    private String table;

    @JsonProperty("__source_ts_ms")
    private String sourceTimestamp;

    // El resto de campos vienen dinámicamente según la tabla
    // Los capturamos en un Map para flexibilidad
    private Map<String, Object> data;

    public boolean isCreate() {
        return "c".equals(operation);
    }

    public boolean isUpdate() {
        return "u".equals(operation);
    }

    public boolean isDelete() {
        return "d".equals(operation);
    }

    public String getOperationName() {
        return switch (operation) {
            case "c" -> "CREATE";
            case "u" -> "UPDATE";
            case "d" -> "DELETE";
            case "r" -> "READ (snapshot)";
            default -> "UNKNOWN";
        };
    }
}
```

## Ejercicio 4.5: Configuración de RabbitMQ

Crear `consumer-app/src/main/java/com/example/cdcconsumer/config/RabbitConfig.java`:

```java
package com.example.cdcconsumer.config;

import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitConfig {

    public static final String EXCHANGE_CDC = "cdc.events";
    public static final String QUEUE_PARAMETROS = "cdc.parametros";
    public static final String QUEUE_CATEGORIAS = "cdc.categorias";
    public static final String ROUTING_PARAMETROS = "pocdb.public.parametros";
    public static final String ROUTING_CATEGORIAS = "pocdb.public.categorias";

    // Exchange
    @Bean
    public TopicExchange cdcExchange() {
        return new TopicExchange(EXCHANGE_CDC, true, false);
    }

    // Queues
    @Bean
    public Queue parametrosQueue() {
        return QueueBuilder.durable(QUEUE_PARAMETROS).build();
    }

    @Bean
    public Queue categoriasQueue() {
        return QueueBuilder.durable(QUEUE_CATEGORIAS).build();
    }

    // Bindings
    @Bean
    public Binding parametrosBinding(Queue parametrosQueue, TopicExchange cdcExchange) {
        return BindingBuilder
                .bind(parametrosQueue)
                .to(cdcExchange)
                .with(ROUTING_PARAMETROS);
    }

    @Bean
    public Binding categoriasBinding(Queue categoriasQueue, TopicExchange cdcExchange) {
        return BindingBuilder
                .bind(categoriasQueue)
                .to(cdcExchange)
                .with(ROUTING_CATEGORIAS);
    }

    // Converter JSON
    @Bean
    public MessageConverter jsonMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    @Bean
    public RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory) {
        RabbitTemplate template = new RabbitTemplate(connectionFactory);
        template.setMessageConverter(jsonMessageConverter());
        return template;
    }
}
```

## Ejercicio 4.6: Listener de eventos CDC

Crear `consumer-app/src/main/java/com/example/cdcconsumer/listener/CdcEventListener.java`:

```java
package com.example.cdcconsumer.listener;

import com.example.cdcconsumer.config.RabbitConfig;
import com.example.cdcconsumer.service.CacheInvalidationService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class CdcEventListener {

    private final CacheInvalidationService cacheService;
    private final ObjectMapper objectMapper;

    @RabbitListener(queues = RabbitConfig.QUEUE_PARAMETROS)
    public void onParametroChange(String message) {
        processEvent("parametros", message);
    }

    @RabbitListener(queues = RabbitConfig.QUEUE_CATEGORIAS)
    public void onCategoriaChange(String message) {
        processEvent("categorias", message);
    }

    private void processEvent(String table, String message) {
        try {
            JsonNode event = objectMapper.readTree(message);

            String operation = event.has("__op") ? event.get("__op").asText() : "unknown";
            String operationName = switch (operation) {
                case "c" -> "CREATE";
                case "u" -> "UPDATE";
                case "d" -> "DELETE";
                case "r" -> "READ (snapshot)";
                default -> "UNKNOWN";
            };

            // Obtener ID del registro (si existe)
            String recordId = event.has("id") ? event.get("id").asText() : "N/A";

            log.info("📥 CDC Event: table={}, operation={}, id={}",
                     table, operationName, recordId);
            log.debug("   Payload: {}", message);

            // Delegar al servicio de invalidación de caché
            cacheService.invalidate(table, operation, event);

        } catch (Exception e) {
            log.error("❌ Error procesando evento CDC para tabla {}: {}", table, e.getMessage(), e);
        }
    }
}
```

## Ejercicio 4.7: Servicio de invalidación de caché

Crear `consumer-app/src/main/java/com/example/cdcconsumer/service/CacheInvalidationService.java`:

```java
package com.example.cdcconsumer.service;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class CacheInvalidationService {

    private final RedisTemplate<String, Object> redisTemplate;

    private static final String CACHE_PREFIX = "cache:";

    /**
     * Invalida la caché según el evento CDC recibido.
     *
     * Estrategias posibles:
     * 1. Invalidar toda la caché de la tabla
     * 2. Invalidar solo el registro específico
     * 3. Actualizar el valor directamente en caché
     */
    public void invalidate(String table, String operation, JsonNode event) {

        // Estrategia 1: Invalidar toda la caché de la tabla
        invalidateTableCache(table);

        // Estrategia 2: Si quisiéramos invalidar solo un registro específico
        // invalidateRecordCache(table, event);

        // Estrategia 3: Actualizar directamente (solo para UPDATE/CREATE)
        // if ("c".equals(operation) || "u".equals(operation)) {
        //     updateCache(table, event);
        // }
    }

    /**
     * Invalida toda la caché de una tabla.
     * Útil cuando la tabla se consulta como conjunto completo.
     */
    private void invalidateTableCache(String table) {
        String cacheKey = CACHE_PREFIX + table;

        // Eliminar la key principal
        Boolean deleted = redisTemplate.delete(cacheKey);

        // También eliminar cualquier key con patrón cache:tabla:*
        Set<String> keys = redisTemplate.keys(cacheKey + ":*");
        if (keys != null && !keys.isEmpty()) {
            redisTemplate.delete(keys);
            log.info("🗑️  Invalidadas {} keys adicionales con patrón {}:*", keys.size(), cacheKey);
        }

        if (Boolean.TRUE.equals(deleted)) {
            log.info("✅ Caché invalidada: {}", cacheKey);
        } else {
            log.debug("ℹ️  Key no existía en caché: {}", cacheKey);
        }
    }

    /**
     * Invalida solo un registro específico en caché.
     * Útil cuando los registros se cachean individualmente.
     */
    private void invalidateRecordCache(String table, JsonNode event) {
        if (event.has("id")) {
            String recordId = event.get("id").asText();
            String cacheKey = CACHE_PREFIX + table + ":" + recordId;

            Boolean deleted = redisTemplate.delete(cacheKey);

            if (Boolean.TRUE.equals(deleted)) {
                log.info("✅ Caché de registro invalidada: {}", cacheKey);
            }
        }
    }

    /**
     * Actualiza directamente el valor en caché (sin esperar próxima consulta).
     * Más eficiente pero requiere que el evento traiga todos los datos.
     */
    private void updateCache(String table, JsonNode event) {
        if (event.has("id")) {
            String recordId = event.get("id").asText();
            String cacheKey = CACHE_PREFIX + table + ":" + recordId;

            // Guardar el evento completo (o transformarlo al formato deseado)
            redisTemplate.opsForValue().set(cacheKey, event.toString());

            log.info("✅ Caché actualizada directamente: {}", cacheKey);
        }
    }
}
```

## Ejercicio 4.8: Configuración de Redis

Crear `consumer-app/src/main/java/com/example/cdcconsumer/config/RedisConfig.java`:

```java
package com.example.cdcconsumer.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;

@Configuration
public class RedisConfig {

    @Bean
    public RedisTemplate<String, Object> redisTemplate(RedisConnectionFactory connectionFactory) {
        RedisTemplate<String, Object> template = new RedisTemplate<>();
        template.setConnectionFactory(connectionFactory);

        // Serializers
        template.setKeySerializer(new StringRedisSerializer());
        template.setValueSerializer(new GenericJackson2JsonRedisSerializer());
        template.setHashKeySerializer(new StringRedisSerializer());
        template.setHashValueSerializer(new GenericJackson2JsonRedisSerializer());

        template.afterPropertiesSet();
        return template;
    }
}
```

## Ejercicio 4.9: Endpoint de prueba (para simular datos en caché)

Crear `consumer-app/src/main/java/com/example/cdcconsumer/controller/CacheTestController.java`:

```java
package com.example.cdcconsumer.controller;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

@Slf4j
@RestController
@RequestMapping("/api/cache")
@RequiredArgsConstructor
public class CacheTestController {

    private final RedisTemplate<String, Object> redisTemplate;

    /**
     * Simula poblar la caché (como haría tu app real al consultar la DB)
     */
    @PostMapping("/populate/{table}")
    public ResponseEntity<Map<String, Object>> populateCache(@PathVariable String table) {
        String cacheKey = "cache:" + table;

        // Simular datos cacheados
        Map<String, Object> mockData = new HashMap<>();
        mockData.put("_cached_at", System.currentTimeMillis());
        mockData.put("_table", table);
        mockData.put("data", "Datos de ejemplo para " + table);

        redisTemplate.opsForValue().set(cacheKey, mockData);

        log.info("📦 Caché poblada: {}", cacheKey);

        return ResponseEntity.ok(Map.of(
            "message", "Cache populated",
            "key", cacheKey,
            "data", mockData
        ));
    }

    /**
     * Ver contenido de la caché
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
     * Ver todas las keys en Redis
     */
    @GetMapping("/keys")
    public ResponseEntity<Set<String>> getAllKeys() {
        Set<String> keys = redisTemplate.keys("cache:*");
        return ResponseEntity.ok(keys);
    }
}
```

## Ejercicio 4.10: Dockerizar la aplicación

Crear `consumer-app/Dockerfile`:

```dockerfile
FROM eclipse-temurin:17-jdk-alpine as builder
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN apk add --no-cache maven && mvn clean package -DskipTests

FROM eclipse-temurin:17-jre-alpine
WORKDIR /app
COPY --from=builder /app/target/*.jar app.jar
EXPOSE 8081
ENTRYPOINT ["java", "-jar", "app.jar"]
```

Añadir a `docker-compose.yml`:

```yaml
  # ============================================
  # CONSUMER APP - Spring Boot
  # ============================================
  consumer:
    build:
      context: ./consumer-app
      dockerfile: Dockerfile
    container_name: poc-consumer
    depends_on:
      rabbitmq:
        condition: service_healthy
      redis:
        condition: service_healthy
    ports:
      - "8081:8081"
    environment:
      - SPRING_RABBITMQ_HOST=rabbitmq
      - SPRING_DATA_REDIS_HOST=redis
      - SERVER_PORT=8081
```

### Checklist Fase 4

- [ ] Aplicación Spring Boot creada y compila
- [ ] Configuración de RabbitMQ (queues, bindings)
- [ ] Listener que recibe eventos CDC
- [ ] Servicio de invalidación de caché
- [ ] Endpoint de prueba para verificar la caché

---

# FASE 5: Integración Completa

## Objetivos de Aprendizaje
- [ ] Ver el flujo completo end-to-end
- [ ] Probar diferentes escenarios de CDC
- [ ] Verificar la invalidación de caché funciona

## Ejercicio 5.1: Arrancar todo el stack

```bash
# Construir y arrancar todo
docker compose up -d --build

# Ver estado de todos los servicios
docker compose ps

# Ver logs de todos (en terminales separadas)
docker compose logs -f debezium
docker compose logs -f consumer
```

## Ejercicio 5.2: Flujo de prueba completo

### Paso 1: Poblar la caché

```bash
# Crear entrada en caché para "parametros"
curl -X POST http://localhost:8081/api/cache/populate/parametros

# Verificar que existe
curl http://localhost:8081/api/cache/parametros
```

**Resultado esperado:**
```json
{
  "key": "cache:parametros",
  "exists": true,
  "value": {
    "_cached_at": 1704067200000,
    "_table": "parametros",
    "data": "Datos de ejemplo para parametros"
  }
}
```

### Paso 2: Hacer un cambio en PostgreSQL

```bash
docker exec poc-postgres psql -U pocuser -d pocdb -c \
  "UPDATE parametros SET valor = '10' WHERE clave = 'MAX_INTENTOS_LOGIN';"
```

### Paso 3: Verificar que la caché se invalidó

```bash
# La caché debería estar vacía ahora
curl http://localhost:8081/api/cache/parametros
```

**Resultado esperado:**
```json
{
  "key": "cache:parametros",
  "exists": false,
  "value": "NOT_FOUND"
}
```

### Paso 4: Ver logs del consumer

```bash
docker compose logs consumer | grep -E "(CDC Event|Caché)"
```

**Deberías ver:**
```
📥 CDC Event: table=parametros, operation=UPDATE, id=1
✅ Caché invalidada: cache:parametros
```

## Ejercicio 5.3: Script de prueba automatizado

Crear `scripts/test-e2e.sh`:

```bash
#!/bin/bash
set -e

echo "🧪 TEST E2E: CDC Pipeline"
echo "========================="

BASE_URL="http://localhost:8081"
PSQL="docker exec poc-postgres psql -U pocuser -d pocdb -t -c"

# Función para verificar caché
check_cache() {
    local table=$1
    local expected_exists=$2
    local result=$(curl -s "${BASE_URL}/api/cache/${table}" | jq -r '.exists')

    if [ "$result" = "$expected_exists" ]; then
        echo "✅ Cache ${table}: exists=${result} (esperado: ${expected_exists})"
        return 0
    else
        echo "❌ Cache ${table}: exists=${result} (esperado: ${expected_exists})"
        return 1
    fi
}

echo ""
echo "1️⃣  Poblando caché..."
curl -s -X POST "${BASE_URL}/api/cache/populate/parametros" > /dev/null
curl -s -X POST "${BASE_URL}/api/cache/populate/categorias" > /dev/null
sleep 1

echo ""
echo "2️⃣  Verificando caché poblada..."
check_cache "parametros" "true"
check_cache "categorias" "true"

echo ""
echo "3️⃣  Haciendo UPDATE en parametros..."
$PSQL "UPDATE parametros SET valor = 'test_$(date +%s)' WHERE id = 1;"
sleep 2  # Esperar a que CDC procese

echo ""
echo "4️⃣  Verificando caché invalidada..."
check_cache "parametros" "false"
check_cache "categorias" "true"  # Esta no debería haber cambiado

echo ""
echo "5️⃣  Haciendo INSERT en categorias..."
$PSQL "INSERT INTO categorias (codigo, nombre) VALUES ('TEST_$(date +%s)', 'Test');"
sleep 2

echo ""
echo "6️⃣  Verificando caché de categorias invalidada..."
check_cache "categorias" "false"

echo ""
echo "🎉 TEST COMPLETADO!"
```

```bash
chmod +x scripts/test-e2e.sh
./scripts/test-e2e.sh
```

### Checklist Fase 5

- [ ] Todo el stack arranca correctamente
- [ ] El flujo end-to-end funciona: DB change → Debezium → RabbitMQ → Consumer → Redis
- [ ] La invalidación de caché se ejecuta correctamente
- [ ] Los logs muestran el flujo completo

---

# FASE 6: Observabilidad y Buenas Prácticas

## Objetivos de Aprendizaje
- [ ] Añadir monitoreo y métricas
- [ ] Implementar manejo de errores robusto
- [ ] Documentar buenas prácticas aprendidas

## Ejercicio 6.1: Health checks

El consumer ya tiene actuator. Verificar:

```bash
# Health general
curl http://localhost:8081/actuator/health

# Info de RabbitMQ
curl http://localhost:8081/actuator/health | jq '.components.rabbit'
```

## Ejercicio 6.2: Monitoreo de Debezium

```bash
# Health de Debezium Server
curl http://localhost:8080/q/health

# Métricas (si están habilitadas)
curl http://localhost:8080/q/metrics
```

## Ejercicio 6.3: Ver estado del slot de replicación

```bash
# Verificar que el slot no está acumulando WAL
docker exec poc-postgres psql -U pocuser -d pocdb -c \
  "SELECT slot_name,
          pg_size_pretty(pg_wal_lsn_diff(pg_current_wal_lsn(), restart_lsn)) as lag
   FROM pg_replication_slots;"
```

⚠️ **IMPORTANTE**: Si el lag crece mucho, significa que Debezium no está consumiendo. Esto puede llenar el disco de PostgreSQL.

## Buenas Prácticas Aprendidas

### 1. Configuración de PostgreSQL
```
✅ wal_level=logical (obligatorio para CDC)
✅ max_replication_slots >= número de conectores
✅ Monitorear el lag del slot de replicación
```

### 2. Debezium
```
✅ Usar transforms para simplificar mensajes
✅ Configurar offset storage persistente
✅ Monitorear health endpoint
✅ Limitar tablas monitoreadas (table.include.list)
```

### 3. RabbitMQ
```
✅ Queues durables para no perder mensajes
✅ Exchange tipo topic para routing flexible
✅ Dead letter queue para mensajes fallidos (producción)
```

### 4. Consumer
```
✅ Manejo de errores con logging detallado
✅ Idempotencia (procesar mismo evento 2 veces = mismo resultado)
✅ No bloquear el listener con operaciones lentas
```

### 5. Caché
```
✅ Estrategia de invalidación clara (borrar vs actualizar)
✅ TTL como fallback (por si CDC falla)
✅ Métricas de hit/miss ratio
```

---

# Resumen de Comandos Útiles

```bash
# === DOCKER ===
docker compose up -d                    # Arrancar todo
docker compose down                     # Parar todo
docker compose down -v                  # Parar y borrar volúmenes
docker compose logs -f [servicio]       # Ver logs

# === POSTGRESQL ===
docker exec poc-postgres psql -U pocuser -d pocdb -c "SQL"

# Ver configuración WAL
docker exec poc-postgres psql -U pocuser -d pocdb -c \
  "SELECT name, setting FROM pg_settings WHERE name LIKE '%wal%';"

# Ver slots de replicación
docker exec poc-postgres psql -U pocuser -d pocdb -c \
  "SELECT * FROM pg_replication_slots;"

# === RABBITMQ ===
# UI: http://localhost:15672 (guest/guest)

# === REDIS ===
docker exec poc-redis redis-cli KEYS "cache:*"
docker exec poc-redis redis-cli GET "cache:parametros"
docker exec poc-redis redis-cli DEL "cache:parametros"

# === CONSUMER API ===
curl http://localhost:8081/api/cache/keys
curl http://localhost:8081/api/cache/parametros
curl -X POST http://localhost:8081/api/cache/populate/parametros

# === DEBEZIUM ===
curl http://localhost:8080/q/health
```

---

# Siguientes Pasos (Avanzado)

Una vez dominada la POC, considera:

1. **Producción**
   - Configurar Dead Letter Queues
   - Añadir reintentos con backoff exponencial
   - Métricas con Prometheus/Grafana
   - Alertas sobre lag de replicación

2. **Escalabilidad**
   - Múltiples instancias del consumer
   - Particionamiento de mensajes
   - RabbitMQ en cluster

3. **Seguridad**
   - TLS en todas las conexiones
   - Credenciales en secrets manager
   - Usuario de PostgreSQL con permisos mínimos

4. **Alternativas a explorar**
   - Debezium Embedded (sin servidor separado)
   - PostgreSQL LISTEN/NOTIFY (más simple)
   - Outbox Pattern (mayor control)
