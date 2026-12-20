# Señales VOTOS AI · V7 · Android

App Android que lee el gráfico de Olymp Trade en tu pantalla, aprende de cada escenario y muestra una burbuja flotante con SUBE, BAJA, ESPERAR o NO OPERAR.

**Dos comportamientos separados:**
1. **Señales (siempre):** lee, muestra y aprende. En los modos Observación y Simulación nunca toca Olymp.
2. **Operación automática (opcional):** toca Arriba o Abajo en Olymp con el servicio de accesibilidad. Solo pasa en modo Demo (cuenta demo) o Real (cuenta real con la autorización del día), con "Operar automático" encendido, el interruptor de emergencia apagado y todas las comprobaciones de riesgo y ejecución superadas.

La documentación técnica completa está en `DOCUMENTACION_V7.md`. La firma NO va en el código: lee la sección 9 de esa documentación.

## Obtener el APK (sin instalar nada en tu computador)

1. Entra a github.com con tu cuenta y crea un repositorio nuevo, por ejemplo `senales60s` (privado).
2. Sube todo el contenido de esta carpeta, incluida la carpeta oculta `.github`.
3. GitHub compila solo. En 4 a 6 minutos aparece el APK en la pestaña **Releases** del repositorio, como `Senales60s.apk`.
4. Ábrelo desde el celular y descárgalo. Android pedirá permitir "instalar apps desconocidas" para el navegador: acéptalo solo para esto.

## Primer uso

1. Abre Señales 60s y toca **1. Permitir la burbuja sobre otras apps**.
2. Toca **2. Iniciar lectura de pantalla** y acepta la captura (pantalla completa o la app de Olymp Trade).
3. Abre Olymp Trade con gráfico de velas japonesas, velas de 15 s o 30 s, y 30 a 60 velas visibles.
4. Vuelve un momento a Señales 60s y mira "Lo que ve la app": el recuadro amarillo debe cubrir el gráfico y los celestes deben marcar las velas. Si no, ajusta la zona en Ajustes.

## Qué analiza

Tendencia (EMA 5/13), impulso de 3 velas, RSI 14, Bollinger, racha de velas, rechazo por mechas, estocástico y MACD. Combina todo en una probabilidad y solo da señal si supera el mínimo rentable según tu payout. Bloquea la señal con volatilidad extrema, velas gigantes o tras 3 pérdidas seguidas (pausa de 15 min).

## Límites

- Si Olymp Trade bloquea la captura de pantalla, la vista previa sale negra y la app no puede leer nada.
- La lectura es por colores de píxel: funciona con velas verdes y rojas; si cambias el tema de colores del gráfico, puede fallar.
- La probabilidad es una estimación del modelo. Tu acierto real es el que marcas con Gané / Perdí.
