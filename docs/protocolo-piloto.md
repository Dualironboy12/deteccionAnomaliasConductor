# Protocolo del piloto MVP (Android 15 · privado)

## 1. Preparación antes de salir
- **Equipos:** hasta 3 teléfonos de referencia, empezando por el equipo con LineageOS (Android 15, sin GMS). Instalar `app/build/outputs/apk/debug/app-debug.apk` (o release firmado).
- **Montaje:** soporte rígido fijo en tablero o parabrisas, en vertical, con la pantalla orientada hacia el conductor sin obstruir la visión de la vía.
- **Primera apertura sin internet:** activar modo avión, abrir la app, conceder permiso de cámara (y ubicación opcional), presionar **Probar alerta** y confirmar que se oye y vibra.
- **Calibración:** con el vehículo detenido, iniciar sesión y verificar que el estado de IMU pase a `CALIBRATED` y que el rostro aparezca dentro del encuadre con luz suficiente.

## 2. Etapas de validación
1. **Viabilidad en hardware (60 min):** mantener la app visible con cámara e IMU activas (con cargador conectado). Registrar FPS útil de rostro, frecuencia real de IMU (50 vs 100 Hz), CPU vs GPU, estado térmico, batería/hora y comportamiento al salir o apagar la pantalla (debe detener y liberar cámara y sensores).
2. **Ojos en entorno controlado (auto detenido o simulador):** realizar cierres bilaterales actuados de ≥1.5 s usando **Marca ojos** con un observador. Incluir controles negativos: parpadeo normal, hablar, mirar espejos, lentes transparentes/oscuros y baja luz (debe pasar a `DEGRADED` sin disparar falsa alarma de somnolencia).
3. **Bostezos y cabeceos (experimental, auto detenido):** con un observador, actuar un bostezo sostenido (**Marca bostezo**) y un cabeceo (**Marca cabeceo**). Controles negativos: hablar, mirar el tablero y bajar la vista un instante. Estas señales usan banner y sonido de depuración; no sustituyen la alarma crítica de cierre ocular.
4. **Maniobras en espacio privado cerrado (conductor descansado):** ejecutar frenones controlados, volantazos/cambios de carril bruscos, curvas normales y topes usando **Marca frenón** / **Marca giro** con un copiloto o segundo teléfono fijo de referencia. Repetir sin permiso de ubicación para validar modo degradado sin GNSS.
5. **Observación en calle con voluntarios:** trayectos normales con luz diurna, sin provocar maniobras ni pedir que el conductor toque la pantalla en marcha. Al terminar, exportar el ZIP local y revisar falsos positivos y cobertura ocular.
6. **Impactos (experimental):** nunca provocar colisiones. Reproducir grabaciones externas o simuladas con `SessionReplayer` y registrar la tasa de falsos candidatos por hora en calle.

## 3. Tabla de resultados por equipo y condición
| Equipo / OS | Condición | Rostro útil (/s) | Cobertura ojos (%) | p95 latencia cierre (ms) | Falsas alarmas ojos (/h) | IMU real (Hz) | Giroscopio | Térmico máx. | Notas |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| LineageOS (Android 15) | Día · 60 min | | | | | | | | |
| Equipo 2 | Día · sin GNSS | | | | | | | | |
| Equipo 3 | Día · calle | | | | | | | | |
