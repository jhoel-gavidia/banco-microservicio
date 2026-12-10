#!/bin/bash
set -euo pipefail

# Este script corre una sola vez, al inicializar un volumen nuevo.
# El usuario bootstrap de PostgreSQL (POSTGRES_USER) solo se usa aquí:
# las aplicaciones y Keycloak conectan con roles dedicados, sin superusuario
# y con acceso únicamente a su propia base de datos.

: "${POSTGRES_USER:?POSTGRES_USER no definido}"
: "${POSTGRES_DB:?POSTGRES_DB no definido}"
: "${ACCOUNTS_DB_NAME:?ACCOUNTS_DB_NAME no definido}"
: "${ACCOUNTS_DB_USER:?ACCOUNTS_DB_USER no definido}"
: "${ACCOUNTS_DB_PASSWORD:?ACCOUNTS_DB_PASSWORD no definido}"
: "${TRANSFERS_DB_NAME:?TRANSFERS_DB_NAME no definido}"
: "${TRANSFERS_DB_USER:?TRANSFERS_DB_USER no definido}"
: "${TRANSFERS_DB_PASSWORD:?TRANSFERS_DB_PASSWORD no definido}"
: "${KEYCLOAK_DB_NAME:?KEYCLOAK_DB_NAME no definido}"
: "${KEYCLOAK_DB_USER:?KEYCLOAK_DB_USER no definido}"
: "${KEYCLOAK_DB_PASSWORD:?KEYCLOAK_DB_PASSWORD no definido}"

for app_db in "$ACCOUNTS_DB_NAME" "$TRANSFERS_DB_NAME" "$KEYCLOAK_DB_NAME"; do
  if [ "$POSTGRES_DB" = "$app_db" ]; then
    echo "POSTGRES_DB debe ser la base de mantenimiento (por defecto postgres), no $app_db" >&2
    exit 1
  fi
done

psql --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" --set ON_ERROR_STOP=1 \
  --set accounts_db="$ACCOUNTS_DB_NAME" \
  --set accounts_user="$ACCOUNTS_DB_USER" \
  --set accounts_password="$ACCOUNTS_DB_PASSWORD" \
  --set transfers_db="$TRANSFERS_DB_NAME" \
  --set transfers_user="$TRANSFERS_DB_USER" \
  --set transfers_password="$TRANSFERS_DB_PASSWORD" \
  --set keycloak_db="$KEYCLOAK_DB_NAME" \
  --set keycloak_user="$KEYCLOAK_DB_USER" \
  --set keycloak_password="$KEYCLOAK_DB_PASSWORD" <<'SQL'
CREATE ROLE :"accounts_user" LOGIN PASSWORD :'accounts_password'
  NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
CREATE ROLE :"transfers_user" LOGIN PASSWORD :'transfers_password'
  NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
CREATE ROLE :"keycloak_user" LOGIN PASSWORD :'keycloak_password'
  NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;

CREATE DATABASE :"accounts_db" OWNER :"accounts_user";
CREATE DATABASE :"transfers_db" OWNER :"transfers_user";
CREATE DATABASE :"keycloak_db" OWNER :"keycloak_user";

-- PostgreSQL concede CONNECT y TEMP a PUBLIC en cada base nueva. Se revoca
-- para que cada rol llegue solo a la base de su servicio.
REVOKE ALL ON DATABASE :"accounts_db" FROM PUBLIC;
REVOKE ALL ON DATABASE :"transfers_db" FROM PUBLIC;
REVOKE ALL ON DATABASE :"keycloak_db" FROM PUBLIC;
REVOKE ALL ON DATABASE postgres FROM PUBLIC;
REVOKE ALL ON DATABASE template1 FROM PUBLIC;

GRANT ALL PRIVILEGES ON DATABASE :"accounts_db" TO :"accounts_user";
GRANT ALL PRIVILEGES ON DATABASE :"transfers_db" TO :"transfers_user";
GRANT ALL PRIVILEGES ON DATABASE :"keycloak_db" TO :"keycloak_user";

-- Cada rol es dueño del esquema de su propia base y PUBLIC no puede usarlo.
\connect :"accounts_db"
ALTER SCHEMA public OWNER TO :"accounts_user";
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT ALL ON SCHEMA public TO :"accounts_user";

\connect :"transfers_db"
ALTER SCHEMA public OWNER TO :"transfers_user";
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT ALL ON SCHEMA public TO :"transfers_user";

\connect :"keycloak_db"
ALTER SCHEMA public OWNER TO :"keycloak_user";
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT ALL ON SCHEMA public TO :"keycloak_user";
SQL
