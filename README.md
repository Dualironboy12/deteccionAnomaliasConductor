# Driver Monitor MVP (Android)

![Android](https://img.shields.io/badge/Android-API%2028%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.1-7F52FF?logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4)
![Estado](https://img.shields.io/badge/Estado-MVP%20Experimental-F59E0B)

> *Monitoreo de conductor 100% en el dispositivo para detectar microsueños y maniobras bruscas en tiempo real, sin depender de la nube ni de Google Play Services.*

## Destacados

- **Detección de microsueños en tiempo real:** analiza el cierre bilateral sostenido de ojos (`≥ 1.5 s`) combinando *blendshapes* (`eyeBlinkLeft`/`eyeBlinkRight`) y *Eye Aspect Ratio* (EAR) con MediaPipe Face Landmarker ejecutado localmente.
- **Bostezos y cabeceos experimentales:** estima apertura de boca (`jawOpen` + MAR) y caída de pitch respecto a una línea base; se muestran en el HUD, se registran y disparan una alerta de depuración, sin sustituir la alarma crítica de cierre ocular.
- **Detección de movimientos bruscos:** identifica frenones, volantazos e impactos experimentales usando únicamente los sensores inerciales del teléfono (acelerómetro, giroscopio y gravedad), con autocalibración de orientación para soporte fijo.
- **Privacidad total y sin GMS:** todo corre en el teléfono (probado en Android 15 / LineageOS sin Google Play Services); no sube video, no guarda coordenadas GPS (solo velocidad opcional como contexto) y `allowBackup="false"`.
- **HUD en vivo sobre la cámara:** muestra en tiempo real el estado ocular, barra de progreso hacia el umbral de alerta, valores de `Blink`, `EAR`, bostezo, cabeceo, tamaño de rostro y salud independiente de `Cámara`, `IMU` y `GNSS`.
- **Recolección y replay determinista:** exporta sesiones locales en ZIP (CSV/JSON) para re-ejecutar y calibrar umbrales offline con el módulo puro de Kotlin (`:core`).

## Descripción general

**Driver Monitor MVP** es una aplicación Android experimental diseñada para evaluar, en condiciones reales y controladas, la detección de somnolencia y maniobras bruscas usando únicamente un teléfono montado en soporte fijo.

El proyecto separa la lógica de detección en un módulo puro de Kotlin (`:core`) independiente de Android, lo que permite correr exactamente los mismos algoritmos en tiempo real dentro de la app (`:app`) y de forma determinista offline sobre sesiones grabadas para ajustar umbrales con evidencia estadística.

> **Aviso experimental:** esta aplicación es un prototipo de investigación y validación en piloto. No sustituye la atención del conductor ni constituye un sistema certificado de seguridad vehicular. Las detecciones de movimiento brusco (especialmente impactos) son experimentales y están pensadas para calibración en campo.

### Cómo funciona

1. **Visión ocular (**`Cámara`**):** CameraX captura frames de la cámara frontal con `STRATEGY_KEEP_ONLY_LATEST` y los envía a `face_landmarker.task` (MediaPipe en modo `LIVE_STREAM`). `EyeClosureDetector` valida calidad del rostro, controla huecos temporales (`450 ms`) y aplica histéresis bilateral sobre `Blink` y `EAR` usando reloj monotónico. En la misma observación, `YawnDetector` y `HeadNodDetector` marcan bostezos y cabeceos experimentales.
2. **Dinámica vehicular (**`IMU`**):** `OrientationCalibrator` estima el eje vertical desde la gravedad y proyecta el eje frontal del soporte. `MotionDetector` separa una rama filtrada (frenones y volantazos) de una rama rápida (impactos experimentales), absteniéndose de etiquetar volantazos si el dispositivo no tiene giroscopio.
3. **Contexto opcional (**`GNSS`**):** usa `LocationManager` nativo (sin GMS) solo para obtener velocidad como contexto con caducidad; si no hay señal o permiso, el monitoreo continúa en modo degradado.

## Uso

1. Coloca el teléfono en un **soporte fijo en orientación vertical** apuntando al conductor (condiciones diurnas en esta fase).
2. En la pestaña **Inicio**, ajusta las opciones de la sesión (grabación local, delegado CPU/GPU, frecuencia IMU 50/100 Hz, sonido de depuración) y toca **Iniciar sesión**.
3. En la pestaña **Sesión** verás:
   - El estado independiente de **Cámara**, **IMU** y **GNSS** (`ACTIVE`, `DEGRADED`, `UNAVAILABLE`).
   - La vista previa de la cámara frontal con el **HUD de factores en vivo** (`Blink I/D`, `EAR I/D`, `jawOpen`/MAR, pitch de cabeceo, tamaño/zona del rostro y barra de cierre continuo).
   - Botones de **marcas de referencia** (`Marca ojos`, `Marca frenón`, `Marca giro`, `Marca bostezo`, `Marca cabeceo`) para anotar pruebas controladas o con copiloto, y **Recalibrar IMU**.
4. Al tocar **Detener sesión** (o al salir de la app), la sesión se cierra automáticamente y queda disponible en **Resumen** para **Exportar ZIP** o **Borrar**.

Consulta el protocolo de pruebas de campo en [`docs/protocolo-piloto.md`](./docs/protocolo-piloto.md).

## Instalación y requisitos

### Requisitos mínimos

- **Android 9.0+ (API 28)** — requerido por MediaPipe Tasks Vision.
- Cámara frontal y acelerómetro (giroscopio y GPS opcionales).
- No requiere conexión a internet ni Google Play Services.

### Instalar el APK compilado

Con el teléfono conectado por USB y depuración ADB activa:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Desarrollo y compilación

Si quieres compilar el proyecto desde el código fuente o ejecutar las pruebas unitarias:

### Requisitos de desarrollo

- JDK 21 (el proyecto compila a bytecode JVM 17)
- Android SDK (API 35) configurado en `local.properties` (`sdk.dir=/ruta/a/tu/Android/Sdk`)

### Comandos principales

```bash
# Ejecutar pruebas unitarias de detectores y replay determinista (:core)
./gradlew :core:test

# Compilar APK de depuración (:app)
./gradlew :app:assembleDebug
```

### Estructura del proyecto

```text
.
├── core/                         # Módulo Kotlin puro (sin dependencias de Android)
│   └── src/main/kotlin/.../
│       ├── drowsiness/           # EyeClosureDetector, YawnDetector y HeadNodDetector
│       ├── motion/               # OrientationCalibrator y MotionDetector
│       ├── replay/               # Codec CSV/JSON y SessionReplayer determinista
│       └── model/                # Modelos de observaciones, eventos y resúmenes
├── app/                          # Aplicación Android (Jetpack Compose + CameraX + MediaPipe)
│   └── src/main/
│       ├── assets/               # Modelo local face_landmarker.task
│       └── kotlin/.../
│           ├── sensors/          # FaceVisionSource, ImuSource, GnssSource
│           ├── session/          # MonitoringSessionController
│           ├── alerts/           # CabinAlertManager (avisos no bloqueantes)
│           ├── storage/          # SessionRecorder (almacenamiento privado + ZIP)
│           └── MainActivity.kt   # UI Compose (Inicio / Sesión / Resumen)
└── docs/
    └── protocolo-piloto.md       # Protocolo de pruebas controladas y en calle
```

## Feedback y contribuciones

Este proyecto está en fase piloto activa. Si pruebas la app en otro dispositivo Android, encuentras falsos positivos/negativos o tienes sugerencias de calibración:

- Abre un **Issue** describiendo el modelo de teléfono, versión de Android y el comportamiento observado.
- Usa las exportaciones ZIP (sin video ni coordenadas GPS) junto con `SessionReplayer` para proponer ajustes reproducibles de umbrales.
