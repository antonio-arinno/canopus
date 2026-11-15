# Plan de endurecimiento del servidor EC2

Estado: fases 0, 1 y 2 completadas; fase 3 aplazada por decisión del usuario y otros puntos operativos pendientes.
Fecha: 2026-10-25.
Alcance actual: EC2 de pruebas/friendly. No asumir que es producción estable. El nombre de archivo se conserva para el plan futuro de producción.

## Diagnóstico observado

- Inventario ejecutado en EC2: Ubuntu 24.04.4 LTS, kernel `7.0.0-1011-aws`.
- El servicio activo es `/etc/systemd/system/canopus.service`, ejecuta como `ubuntu`, trabaja en `/home/ubuntu/canopus` y lee `/etc/canopus/canopus.env`.
- El servicio arranca con perfil `dev`. Flyway confirma `jdbc:mysql://localhost:3306/canopus`, MySQL 8.0 y esquema `canopus` en versión 4.
- MySQL 8.0.46 escuchaba en `0.0.0.0:3306`; el 2026-10-25 se cambió `bind-address` a `127.0.0.1` y se reinició el servicio. La comprobación confirmó `@@bind_address=127.0.0.1`, puerto 3306; `ss` mostró 3306 y 33060 sólo en loopback.
- La regla inbound pública 3306 se retiró del Security Group; la conexión Workbench directa `MySQL AWS 2` dejó de funcionar. `bind-address=127.0.0.1` quedó aplicado; tras reiniciar, `AWS_SSH` y Canopus se verificaron funcionando.
- El usuario `canopus`@`%` tenía grants globales sobre `*.*`, incluidos privilegios de administración, creación de usuarios y acceso a archivos. Ya no aparece en `mysql.user`; la consulta actual muestra únicamente `canopus_app`, `canopus_dba` y `canopus_migrator`, todos con host `localhost`.
- Cuentas nuevas creadas con host `localhost`: `canopus_app` tiene sólo DML sobre `canopus.*`; `canopus_migrator` tiene DML/DDL sobre `canopus.*`; `canopus_dba` tiene `ALL PRIVILEGES` sobre `canopus.*`. Ninguna tiene grants globales ni `GRANT OPTION`. `PROCESSLIST` muestra las conexiones activas de Canopus como `canopus_app`; el EnvironmentFile indica `SPRING_FLYWAY_USER=canopus_migrator`, y el último arranque validó 5 migraciones y confirmó esquema v4. Workbench DBA funciona por `AWS_SSH`; `/actuator/health` devolvió HTTP 200 `UP`. `canopus`@`%` sigue vigente hasta confirmar que no quedan otros consumidores.
- UFW está inactivo. El Security Group cerró inbound 3306; debe seguir siendo la frontera de red externa.
- Tomcat escucha en `*:8080` por HTTP; Nginx escucha en `0.0.0.0:80`; no apareció escucha local en 443. La instancia no tiene dominio y su IP pública cambia al reiniciarla.
- La captura reciente de Workbench muestra una conexión llamada `MySQL AWS 2` al host público de EC2, puerto 3306, como `canopus@%`; esa sesión parece ser TCP directo y dejará de funcionar al cerrar la regla pública. Existe una conexión/configuración SSH separada que el usuario indicó haber probado; antes de cerrar 3306, confirmar que se puede reconectar usando específicamente esa conexión con MySQL Hostname `127.0.0.1`.
- La captura de Workbench incluye datos personales y hashes de password. Los hashes no son passwords en claro, pero deben tratarse como sensibles; no volver a compartir capturas con datos de usuarios. Si la imagen se publicó fuera de un canal privado, evaluar exposición y restablecer credenciales débiles o predeterminadas.
- `/etc/canopus/canopus.env` contiene nombres `APP_JWT_SECRET`, `DB_USERNAME` y `DB_PASSWORD`; no se inspeccionaron sus valores. La fortaleza/rotación de la contraseña y la política de permisos quedan por verificar.
- Backup creado el 2026-10-25: `/home/ubuntu/canopus/backups/canopus-20261025-092519.sql.gz.gpg`, cifrado simétricamente con GPG AES256, modo `600`, tamaño 3.8 KB. `gpg --decrypt | gzip -t` terminó con código 0. Copiado a `C:\CanopusBackups\`; SHA-256 local coincidente: `98545a5831a54a80df9900cc536b05b97154fd429c69593938e75624f2213f79`. Restaurado en `canopus_restore_check` sin modificar `canopus`; se verificaron las 12 tablas y sus recuentos. El esquema temporal se eliminó tras la prueba.
- La aplicación usa `ddl-auto=validate`, Flyway está habilitado y `spring.jpa.show-sql=true` aparece en la configuración común.
- Las guías de instalación anteriores no coinciden con el estado observado: indican otro nombre de esquema y host de usuario. Usar el inventario en vivo como fuente de verdad para este servidor.

## Fases

| Fase | Tarea | Estado | Criterio de salida |
|---:|---|---|---|
| 0 | Inventario, acceso administrativo y backup | Hecho | Inventario, grants y listeners observados; AWS_SSH y Canopus verificados. Dump cifrado, gzip y SHA-256 verificados, copia fuera de EC2 y restauración aislada de las 12 tablas con recuentos comprobados; esquema temporal eliminado. |
| 1 | Cerrar exposición pública de MySQL | Hecho | Inbound 3306 retirado, MySQL enlazado a `127.0.0.1`, conexión directa `MySQL AWS 2` falla como se esperaba y túnel `AWS_SSH` más Canopus funcionan tras el reinicio. |
| 2 | Reemplazar la cuenta global `canopus`@`%` | Hecho | `canopus_app` sólo tiene DML en `canopus.*`; `canopus_migrator` tiene DDL/DML limitado a `canopus.*`; `canopus_dba` administra sólo `canopus.*`. El servicio usa `canopus_app`, Flyway validó 5 migraciones y esquema v4 con `canopus_migrator`, Workbench funciona con DBA por `AWS_SSH`, Canopus pasó login/operaciones/health y `canopus`@`%` ya no aparece en `mysql.user`. |
| 3 | Verificar/rotar la contraseña de base de datos | Pendiente, aplazada como ejercicio didáctico | No rotar ahora: el usuario indica que las credenciales nuevas son largas y difíciles de adivinar. Mantener esta fase como ejercicio para aprender la rotación coordinada de MySQL y systemd; adelantarla si una credencial se expone, se reutiliza o hay sospecha de acceso. No mostrar valores secretos. |
| 4 | Fijar perfil y configuración de producción | Pendiente | Estado observado: perfil `dev` activo y URL local al esquema `canopus`. Para la futura configuración productiva, no cambiar este entorno de pruebas a ciegas: crear configuración `prod` explícita o inyectar `SPRING_PROFILES_ACTIVE` y `SPRING_DATASOURCE_URL` en systemd; preservar secretos externos, desactivar SQL logging y mantener `ddl-auto=validate`. Probar en entorno descartable antes de usarla en producción. |
| 5 | Endurecer el proceso y proteger secretos | Pendiente | El servicio actual ejecuta como `ubuntu`. Evaluar cuenta Linux dedicada, permisos restrictivos del EnvironmentFile y aislamiento systemd; probarlos antes en el entorno de pruebas y validar health, DB y logs. |
| 6 | Backups y recuperación | Pendiente | Cifrar volúmenes y snapshots con KMS, habilitar backups automáticos y retención, proteger credenciales de backup y ensayar una restauración en una instancia/base separada. Documentar RPO/RTO. |
| 7 | Perímetro HTTP/TLS relacionado | Pendiente | Hoy Nginx sirve por 80, Tomcat escucha `*:8080` y no hay dominio estable. Para pruebas, restringir 8080 por Security Group según el acceso requerido; para HTTPS con certificado válido, primero asignar un dominio o endpoint estable. No cerrar 8080 hasta verificar el proxy/API. |
| 8 | Verificación y operación | Pendiente | Confirmar desde fuera que 3306 está cerrado, comprobar que el backend sólo conecta con su usuario de runtime, que Flyway puede migrar con la cuenta separada, revisar logs sin secretos y repetir la prueba de restauración según calendario. |

## Orden seguro de ejecución

1. Confirmar que ningún cliente, script u otra aplicación necesita `canopus`@`%` (el backend y Workbench ya usan cuentas nuevas).
2. Revocar `canopus`@`%` y comprobar que no queda esa cuenta; no tocar `root@localhost` ni las cuentas nuevas.
3. Probar otra vez login/operaciones de Canopus, logs Flyway, health y Workbench `AWS_SSH` con `canopus_dba`.
4. Diseñar y probar configuración `prod` aparte; no cambiar el perfil de este entorno friendly sin validar.
5. Completar TLS cuando haya endpoint estable, hardening del servicio y ejercicios de recuperación.

## Sobre la contraseña actual

El usuario informa que las contraseñas nuevas son largas y difíciles de adivinar; sus valores no se inspeccionaron ni se guardaron aquí. La rotación queda aplazada por motivos didácticos, no porque sea un requisito pendiente para mantener el servicio. Adelantarla sólo si hay exposición, reutilización o sospecha de acceso. No incluir valores reales en este documento.

## Referencias

- [instalacion_server.txt](instalacion_server.txt)
- [instalacion_sql_server.txt](instalacion_sql_server.txt)
- [application.properties](canopus-backend/main/src/main/resources/application.properties)
- [application-dev.properties](canopus-backend/main/src/main/resources/application-dev.properties)
- [canopus.service.txt](canopus.service.txt)
