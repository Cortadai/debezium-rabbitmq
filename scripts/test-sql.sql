-- ============================================
-- Scripts SQL de Prueba para CDC
-- ============================================
-- Ejecutar desde: docker exec -it poc-postgres psql -U pocuser -d pocdb

-- Ver datos actuales
SELECT * FROM parametros;
SELECT * FROM categorias;

-- ============================================
-- TEST: UPDATE
-- ============================================
UPDATE parametros
SET valor = '5'
WHERE clave = 'MAX_INTENTOS_LOGIN';

-- ============================================
-- TEST: INSERT
-- ============================================
INSERT INTO parametros (clave, valor, descripcion)
VALUES ('NUEVO_PARAM', 'valor_test', 'Parametro de prueba CDC');

-- ============================================
-- TEST: DELETE
-- ============================================
DELETE FROM parametros
WHERE clave = 'NUEVO_PARAM';

-- ============================================
-- TEST: INSERT en categorias
-- ============================================
INSERT INTO categorias (codigo, nombre, orden)
VALUES ('DEPORTES', 'Deportes y Fitness', 4);

-- ============================================
-- TEST: UPDATE en categorias
-- ============================================
UPDATE categorias
SET nombre = 'Deportes y Aire Libre'
WHERE codigo = 'DEPORTES';

-- ============================================
-- Verificar slot de replicacion
-- ============================================
SELECT slot_name, plugin, slot_type, active,
       pg_size_pretty(pg_wal_lsn_diff(pg_current_wal_lsn(), restart_lsn)) as lag
FROM pg_replication_slots;

-- ============================================
-- Verificar configuracion WAL
-- ============================================
SELECT name, setting
FROM pg_settings
WHERE name IN ('wal_level', 'max_replication_slots', 'max_wal_senders');
