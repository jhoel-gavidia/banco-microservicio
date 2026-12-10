# Realm de producción local (prod-like)

El overlay `compose.prod-like.yaml` monta este directorio en
`/opt/keycloak/data/import` y arranca Keycloak con `start --import-realm`.
Así el realm de desarrollo (`../realm-banco.json`) nunca se importa en modo
prod-like.

Para probar el modo prod-like:

1. Copia `../realm-banco-prod.json.example` a `realm-banco-prod.json` en este
   directorio.
2. Reemplaza todos los `REPLACE_WITH_...` por secretos reales y ajusta
   `redirectUris`, `webOrigins` y el hostname.
3. Define en `.env` (o en el entorno) las mismas credenciales y los datos de
   conexión que espera el compose. El overlay falla si falta un secreto.
4. Levanta el stack con:

   ```powershell
   docker compose -f compose.yaml -f compose.prod-like.yaml --profile prod-like up -d --build
   ```

Los archivos `*.json` de este directorio están ignorados por git porque un
realm real contiene secretos. No los commitees.
