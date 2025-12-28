-- ============================================
-- SCHEMA PARA POC DE CDC
-- ============================================

-- Tabla de parametros del sistema (la que vamos a cachear)
CREATE TABLE parametros (
    id SERIAL PRIMARY KEY,
    clave VARCHAR(100) NOT NULL UNIQUE,
    valor TEXT NOT NULL,
    descripcion TEXT,
    activo BOOLEAN DEFAULT true,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Tabla de categorias (otra tabla master para cachear)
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

-- Trigger para actualizar updated_at automaticamente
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
    ('MAX_INTENTOS_LOGIN', '3', 'Maximo de intentos de login antes de bloqueo'),
    ('TIMEOUT_SESION', '3600', 'Timeout de sesion en segundos'),
    ('MODO_MANTENIMIENTO', 'false', 'Activa el modo mantenimiento'),
    ('VERSION_API', '1.0.0', 'Version actual de la API'),
    ('EMAIL_SOPORTE', 'soporte@empresa.com', 'Email de contacto de soporte');

INSERT INTO categorias (codigo, nombre, orden) VALUES
    ('ELECTRONICA', 'Electronica', 1),
    ('ROPA', 'Ropa y Accesorios', 2),
    ('HOGAR', 'Hogar y Jardin', 3);

INSERT INTO categorias (codigo, nombre, padre_id, orden) VALUES
    ('MOVILES', 'Telefonos Moviles', 1, 1),
    ('LAPTOPS', 'Portatiles', 1, 2),
    ('CAMISETAS', 'Camisetas', 2, 1);

-- Verificar configuracion de replicacion
DO $$
BEGIN
    RAISE NOTICE 'Schema inicializado correctamente';
    RAISE NOTICE 'Tablas creadas: parametros, categorias';
    RAISE NOTICE 'Datos de prueba insertados';
END $$;
