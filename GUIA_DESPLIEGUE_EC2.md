# Despliegue de Canopus en EC2

Guía para instalar y actualizar Canopus en su propia instancia Ubuntu con
MySQL local, Spring Boot y Angular detrás de Nginx. La instalación actual es
de pruebas: la web es pública por HTTP y MySQL se administra por SSH.

La sección de primera instalación crea un esquema vacío llamado `canopus`.
**No la ejecutes de nuevo en una instalación existente**: para actualizar,
utiliza la sección 7. No borres bases de datos ni sustituyas configuraciones
sin revisar su contenido y sus consecuencias.

## Arquitectura

- MySQL y el backend escuchan en `127.0.0.1`; Nginx sirve el frontend y
  reenvía `/api/` al backend, quitando el prefijo.
- El navegador accede al mismo origen para la web y la API. Cambiar la IP
  pública de EC2 no obliga a modificar ni recompilar Canopus.
- La web de pruebas se publica por HTTP en el puerto 80. HTTP no cifra
  contraseñas ni datos; no uses información real. Cualquiera que pueda acceder
  a la web puede utilizar el registro público. Antes de producción configura
  HTTPS y revisa la política de acceso.
- Se utiliza `canopus_app` para los datos y `canopus_migrator` para Flyway.
  Flyway se ejecuta al arrancar el backend con sus propias credenciales. Estas
  siguen disponibles para el proceso de aplicación: **no es aislamiento
  completo de privilegios**. Para lograrlo hay que ejecutar las migraciones
  en un proceso de despliegue separado.
- No subas contraseñas, claves, archivos de entorno ni tokens al repositorio,
  al servidor web o a este chat.

## 1. Comprobar la instancia

En AWS, limita SSH (22) a tu IP pública. Para el acceso público de pruebas,
permite HTTP (80) desde `0.0.0.0/0`; mantén cerrados al exterior los puertos
8080, 8081, 3306 y 33060. No abras 443 hasta configurar HTTPS. Revisa todos
los Security Groups asociados, ya que sus reglas se combinan. Si prefieres
una prueba privada, cierra también el puerto 80 y usa un túnel web.

Conéctate mediante PuTTY o SSH y comprueba el estado existente:

```bash
cat /etc/os-release
lsblk -o NAME,SIZE,TYPE,FSTYPE,MOUNTPOINTS
df -h /
sudo ss -lntp
sudo systemctl status canopus mysql nginx --no-pager
```

La instalación de referencia usa Ubuntu 24.04. Asegúrate de tener suficiente
espacio en disco; como referencia considera 20 GiB. Si amplías EBS, identifica
el dispositivo y sigue el procedimiento de AWS antes de ampliar el sistema de
archivos.

Instala los componentes que falten:

```bash
sudo apt update
sudo apt install -y mysql-server openjdk-21-jre-headless nginx
sudo systemctl enable --now mysql nginx
```

Si ya hay una instalación de Canopus, conserva o anota sus rutas y configuración
antes de reemplazar el servicio o el sitio de Nginx. El nuevo backend ocupará
el puerto 8080; identifica cualquier otro proceso que lo utilice.

## 2. Crear base de datos y usuarios

Comprueba que MySQL escucha solo en localhost:

```bash
sudo ss -lntp | grep -E ':(3306|33060)\b'
```

Debe mostrar `127.0.0.1` o `::1`, no una escucha pública como `0.0.0.0`.
Si no es así, revisa `bind-address` en la configuración de MySQL y reinicia
MySQL tras validar el cambio. No abras estos puertos en AWS.

Genera tres contraseñas distintas, una por usuario, y guárdalas en un gestor:

```bash
openssl rand -hex 32
```

Ejecuta el comando tres veces. Abre MySQL sin guardar el historial:

```bash
sudo env MYSQL_HISTFILE=/dev/null mysql
```

Primero inspecciona si los nombres ya existen:

```sql
SELECT schema_name FROM information_schema.schemata WHERE schema_name = 'canopus';
SELECT user, host FROM mysql.user WHERE user IN ('canopus_app', 'canopus_migrator', 'canopus_dba');
```

Si no existen, sustituye los marcadores por las contraseñas generadas:

```sql
CREATE DATABASE canopus CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER 'canopus_app'@'localhost' IDENTIFIED BY 'REEMPLAZAR_PASSWORD_APP';
CREATE USER 'canopus_migrator'@'localhost' IDENTIFIED BY 'REEMPLAZAR_PASSWORD_MIGRATOR';
CREATE USER 'canopus_dba'@'localhost' IDENTIFIED BY 'REEMPLAZAR_PASSWORD_DBA';

GRANT SELECT, INSERT, UPDATE, DELETE ON canopus.* TO 'canopus_app'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES
  ON canopus.* TO 'canopus_migrator'@'localhost';
GRANT ALL PRIVILEGES ON canopus.* TO 'canopus_dba'@'localhost';

SHOW GRANTS FOR 'canopus_app'@'localhost';
SHOW GRANTS FOR 'canopus_migrator'@'localhost';
SHOW GRANTS FOR 'canopus_dba'@'localhost';
EXIT;
```

No uses literalmente los marcadores. El usuario `canopus_dba` es opcional
para administración del esquema mediante túnel SSH; no se configura en la
aplicación. Las migraciones iniciales crean el esquema y los roles necesarios.
Flyway mantiene `baseline-on-migrate=true` por compatibilidad con Canopus:
utiliza un esquema vacío y no lo apuntes a uno existente sin revisarlo.

## 3. Construir y transferir

En PowerShell, desde la raíz local de Canopus:

```powershell
Set-Location C:\work\projects\canopus
.\canopus-backend\mvnw.cmd -f .\canopus-backend\pom.xml -B -pl main -am -DskipTests package
Set-Location .\canopus-frontend
npm run build
```

El JAR es `canopus-backend\main\target\main-1.0-SNAPSHOT.jar` y los estáticos
están en `canopus-frontend\dist\canopus-frontend\browser`.

En EC2, prepara una carpeta temporal con tu usuario SSH:

```bash
mkdir -p /tmp/canopus-frontend
```

Con WinSCP o SFTP transfiere:

1. El JAR a `/tmp/canopus.jar`.
2. El **contenido** de `browser`, incluido `index.html`, a
   `/tmp/canopus-frontend/`.
3. [`etc/systemd/system/canopus.service`](etc/systemd/system/canopus.service)
   a `/tmp/canopus.service`.
4. [`etc/nginx/sites-available/default`](etc/nginx/sites-available/default)
   a `/tmp/canopus-nginx.conf`.

No transfieras `node_modules`, secretos ni el archivo de entorno del equipo.
Comprueba la transferencia:

```bash
ls -l /tmp/canopus.jar /tmp/canopus.service /tmp/canopus-nginx.conf
ls -la /tmp/canopus-frontend
```

## 4. Backend y systemd

Comprueba si ya existe un usuario de sistema `canopus` con `id canopus`. Si
existe, comprueba su finalidad antes de reutilizarlo. Si no existe:

```bash
sudo adduser --system --group --home /opt/canopus --no-create-home canopus
```

Instala el JAR y prepara el directorio de configuración:

```bash
sudo install -d -o root -g canopus -m 750 /opt/canopus
sudo install -o root -g canopus -m 640 /tmp/canopus.jar /opt/canopus/canopus.jar
sudo install -d -o root -g root -m 700 /etc/canopus
```

Si `/etc/canopus/canopus.env` ya existe, **no lo sobrescribas**: guarda una
copia protegida y adapta su contenido. Si no existe, créalo:

```bash
sudo nano /etc/canopus/canopus.env
```

Adapta la plantilla [`etc/canopus/canopus.env.example`](etc/canopus/canopus.env.example):

```ini
SPRING_PROFILES_ACTIVE=prod
DB_URL=jdbc:mysql://127.0.0.1:3306/canopus
DB_USERNAME=canopus_app
DB_PASSWORD=REEMPLAZAR_PASSWORD_APP
FLYWAY_USERNAME=canopus_migrator
FLYWAY_PASSWORD=REEMPLAZAR_PASSWORD_MIGRATOR
APP_JWT_SECRET=REEMPLAZAR_SECRETO_BASE64
SERVER_ADDRESS=127.0.0.1
SERVER_PORT=8080
```

Genera el secreto JWT en el servidor con `openssl rand -base64 48`. Sustituye
los marcadores sin enviar los valores a nadie y conserva el secreto JWT entre
reinicios; si cambia, los tokens existentes dejan de ser válidos. Si necesitas
permitir un cliente web de otro origen, define `CORS_ALLOWED_ORIGINS` con sus
orígenes completos separados por comas. Cuando la web y la API comparten
origen no hace falta incluir la IP pública en CORS.

Protege la configuración:

```bash
sudo chown root:root /etc/canopus/canopus.env
sudo chmod 600 /etc/canopus/canopus.env
```

El repositorio contiene un `etc/canopus/canopus.env` versionado. No copies sus
valores ni lo reutilices como plantilla: si sus credenciales se usaron alguna
vez, considéralas expuestas y rótalas. La plantilla segura es el archivo
`.env.example`. Retirar los secretos del historial requiere una actuación
separada y no sustituye la rotación.

Si el servicio anterior existe, guarda su configuración y deténlo antes de
sustituirla; no elimines su JAR ni sus datos:

```bash
sudo systemctl stop canopus
sudo cp -a /etc/systemd/system/canopus.service /etc/systemd/system/canopus.service.pre-nuevo
```

Ejecuta esos dos comandos solo si existe dicho servicio y el archivo de copia
no existe. Después instala el servicio nuevo:

```bash
sudo install -o root -g root -m 644 /tmp/canopus.service /etc/systemd/system/canopus.service
sudo systemctl daemon-reload
sudo systemctl enable --now canopus
sudo systemctl status canopus --no-pager
sudo journalctl -u canopus -n 100 --no-pager
sudo ss -lntp | grep ':8080'
curl -f http://127.0.0.1:8080/actuator/health
```

Debe escuchar en `127.0.0.1:8080` y responder `UP`. El servicio crea
`/var/log/canopus` para el log de aplicación. Si falla, revisa el journal,
las credenciales y los errores de migración antes de continuar. No expongas
el backend directamente: confía en cabeceras enviadas por Nginx.

## 5. Frontend y Nginx

El sitio de ejemplo sirve desde `/var/www/canopus`:

```bash
sudo install -d -o root -g root -m 755 /var/www/canopus
sudo cp -a /tmp/canopus-frontend/. /var/www/canopus/
```

Revisa primero `/etc/nginx/sites-available/canopus` y los enlaces existentes
en `/etc/nginx/sites-enabled/`. No sobrescribas un sitio existente sin guardar
su configuración. Instala y habilita el ejemplo:

```bash
sudo install -o root -g root -m 644 /tmp/canopus-nginx.conf /etc/nginx/sites-available/canopus
sudo ln -s /etc/nginx/sites-available/canopus /etc/nginx/sites-enabled/canopus
```

Si ya existe el enlace, comprueba que apunta al sitio correcto en lugar de
crearlo de nuevo. Si el sitio `default` está habilitado y no se necesita para
otra aplicación, deshabilita **solo ese enlace**:

```bash
sudo unlink /etc/nginx/sites-enabled/default
```

Comprueba y recarga:

```bash
sudo nginx -t
sudo systemctl reload nginx
curl -f http://127.0.0.1/api/actuator/health
```

La barra final de `proxy_pass` es intencionada: Canopus recibe `/login`, no
`/api/login`. La configuración de Deneb no es intercambiable literalmente,
ya que su backend sí utiliza el prefijo `/api`.

## 6. Acceso a la web y a MySQL

### Web pública de pruebas

Con el puerto 80 habilitado en AWS, consulta la IP pública actual de la
instancia y visita `http://IP_PUBLICA/`. Comprueba la página, registra una
empresa de prueba e inicia sesión. La comunicación HTTP no está cifrada.
Si el puerto 80 está cerrado, también se puede usar un túnel PuTTY con
puerto local `8081` y destino `127.0.0.1:80`, y navegar a
`http://localhost:8081` mientras la sesión SSH permanezca abierta.

### Workbench mediante SSH

MySQL permanece en localhost y sus puertos no se abren en AWS. En MySQL
Workbench crea una conexión **Standard TCP/IP over SSH**:

| Campo | Valor |
|---|---|
| SSH Hostname | IP pública actual de EC2 seguida de `:22` |
| SSH Username | `ubuntu` |
| SSH Key File | Clave privada de la instancia, por ejemplo el archivo `.pem` |
| MySQL Hostname | `127.0.0.1` |
| MySQL Server Port | `3306` |
| Username | `canopus_dba` |
| Default Schema | `canopus` |

Pulsa **Test Connection** e introduce la contraseña de `canopus_dba`.
Workbench crea el túnel y no necesita que PuTTY esté abierto. El `.pem`
funcionó en la prueba; si no acepta un `.ppk`, usa una clave compatible con
Workbench. Protege la clave y no la compartas.

Como alternativa, con PuTTY abierto se puede crear un túnel **Local** desde
`3307` en el PC hasta `127.0.0.1:3306` en EC2. En ese caso Workbench usa
**Standard TCP/IP**, host `127.0.0.1` y puerto local `3307`; cerrar PuTTY
cierra el túnel. No abras el puerto 3307 en AWS.

Si algo falla, revisa `sudo journalctl -u canopus -n 100 --no-pager`,
`sudo nginx -t` y los logs de Nginx. No compartas secretos.

## 7. Actualizaciones

### Compilar y transferir

En PowerShell, desde el PC:

```powershell
Set-Location C:\work\projects\canopus
.\canopus-backend\mvnw.cmd -f .\canopus-backend\pom.xml -B -pl main -am -DskipTests package
Set-Location C:\work\projects\canopus\canopus-frontend
npm run build
```

Comprueba `BUILD SUCCESS` y que termina la compilación Angular. El comando de
empaquetado omite las pruebas del backend; ejecútalas por separado cuando
corresponda.

En EC2, comprueba el espacio con `df -h /`. Prepara la carpeta temporal:

```bash
mkdir /tmp/canopus-actualizacion
```

Si ya existe, **no mezcles** archivos: revisa su contenido y utiliza otra
carpeta vacía, o vacía solo los archivos de esta carpeta cuando hayas
confirmado que no necesitas conservarlos. Ajusta las rutas de los comandos
siguientes si usas otro nombre. `/tmp` puede limpiarse al reiniciar EC2.

Con WinSCP copia el JAR
`canopus-backend\main\target\main-1.0-SNAPSHOT.jar` a esa carpeta y copia la
carpeta completa `canopus-frontend\dist\canopus-frontend\browser` dentro de
ella. No copies secretos ni `node_modules`. Comprueba:

```bash
ls -lh /tmp/canopus-actualizacion/main-1.0-SNAPSHOT.jar
ls -lh /tmp/canopus-actualizacion/browser/index.html
```

### Actualizar el backend

Antes de sustituir el JAR, guarda una copia. Las rutas `.anterior` siguientes
se usaron en la prueba y pueden existir: comprueba primero con los comandos
siguientes. Si existen, elige otros nombres y ajusta los comandos; **no
sobrescribas las copias anteriores**.

```bash
sudo ls -lh /opt/canopus
if sudo test -e /opt/canopus/canopus.jar.anterior; then echo "La copia ya existe"; else echo "No existe copia anterior"; fi
```

Solo si la copia no existe:

```bash
sudo cp -a /opt/canopus/canopus.jar /opt/canopus/canopus.jar.anterior
sudo ls -lh /opt/canopus
sudo systemctl stop canopus
sudo systemctl is-active canopus
```

El estado debe ser `inactive`. Si un paso falla, detente antes de continuar.
Instala el JAR y arranca:

```bash
sudo install -o root -g canopus -m 640 /tmp/canopus-actualizacion/main-1.0-SNAPSHOT.jar /opt/canopus/canopus.jar
sudo systemctl start canopus
```

Espera unos 30 segundos y comprueba el estado y la salud:

```bash
sudo systemctl is-active canopus
curl -i http://127.0.0.1:8080/actuator/health
```

Debe aparecer `active` y `UP`. Flyway aplica las migraciones pendientes. Si
falla, revisa `sudo journalctl -u canopus -n 100 --no-pager` y corrige la
causa antes de volver a arrancar o actualizar el frontend.

### Actualizar el frontend

Comprueba que no existe el respaldo:

```bash
if sudo test -e /var/www/canopus.anterior; then echo "La copia ya existe"; else echo "No existe copia anterior"; fi
```

Si existe, elige otro nombre que no exista. Después guarda la versión actual
y copia la nueva:

```bash
sudo cp -a /var/www/canopus /var/www/canopus.anterior
sudo cp -R /tmp/canopus-actualizacion/browser/. /var/www/canopus/
```

Este procedimiento superpone los archivos sin borrar los antiguos y no es una
publicación atómica; para cambios futuros que requieran retirar archivos o
evitar versiones mezcladas, prepara un procedimiento de publicación por
versiones antes de desplegar. No es necesario recargar Nginx si solo cambian
los estáticos.

Comprueba el sitio y la API:

```bash
curl -I http://127.0.0.1/
curl -i http://127.0.0.1/api/actuator/health
```

Ambos deben responder `200`, con `UP` para la API. Abre la web en el navegador,
recarga con **Ctrl+F5**, inicia sesión y verifica los datos. Mantén las copias
anteriores hasta confirmar el resultado.

Restaurar un JAR o frontend anterior no revierte migraciones de base de datos.
Para datos que ya no sean desechables, define copias de MySQL y prueba su
restauración antes de cada migración.

## 8. Después de una parada y paso a producción

Al arrancar la instancia comprueba `sudo systemctl is-active mysql nginx canopus`.
La IP pública puede cambiar sin Elastic IP; consulta la nueva dirección para
la web, PuTTY, WinSCP y el SSH Hostname de Workbench. El origen permitido de
SSH depende de la IP pública de tu PC, no de la de EC2. No hace falta editar
Canopus por un cambio de IP del servidor.

La web ya está publicada por HTTP para pruebas. Antes de usar datos reales o
pasar a producción, configura dominio y HTTPS, restringe el acceso según tus
necesidades, establece backups probados, monitorización y actualizaciones.
Revisa la separación de migraciones, los secretos y la recuperación; esta
instalación no es una arquitectura de producción terminada.
