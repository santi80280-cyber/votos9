# SEÑALES VOTOS AI · V7 — Documentación técnica

Versión 7.0 (versionCode 70) · paquete `co.santiago.senalesvotos2` · Android 8.0+ (minSdk 26, targetSdk 34) · Kotlin.

**Principio:** la app observa siempre, aprende siempre y solo opera cuando tiene una expectativa matemática positiva con evidencia suficiente. Los resultados se miden con operaciones reales verificadas, nunca con probabilidades inventadas.

---

## 1. Auditoría técnica de V6.6

| Componente | Estado en V6.6 | Decisión en V7 |
|---|---|---|
| `ChartReader` (velas por color de píxel) | Funciona; es la base de toda la lectura | Se conserva |
| `PriceReader` (OCR ML Kit) | Funciona, pero corre con `Tasks.await` dentro del ciclo de lectura: 1–1,5 s por cuadro en el Redmi 13C | Se pasa a un hilo propio (OCR asíncrono) |
| `CaptureService` (3.300 líneas) | Mezcla captura, OCR, análisis, aprendizaje, ejecución e interfaz en un solo ciclo | Se separan el OCR y el motor; el ciclo solo coordina |
| `MotorV6` (régimen, jugadas, memoria en sombra) | Lectura de régimen y jugadas útiles; la memoria no distingue activos y cuenta como independientes observaciones solapadas | Se reconstruye como `MotorV7`, conservando la lectura |
| Votos, selector, máquina del tiempo, patrones | Ya estaban apagados con V6 (no se borran) | Se conservan para el motor antiguo (interruptor) |
| Ejecución por accesibilidad (`TapService`, `doTap`) | Funciona; verifica la cuenta regresiva de Olymp después del toque | Se conserva y se le agregan comprobaciones previas, modos e interruptor de emergencia |
| Fantasmas, saldo, freno de sesión, escudo, tope diario | Funcionan | Se conservan (son protecciones adicionales) |
| Firma (`app/firma/senalesvotos.jks` + contraseñas en `build.gradle.kts`) | **Riesgo de seguridad**: la clave viajaba dentro del código | Se retira del código y se rota la clave (sección 9) |
| README | Decía "solo muestra señales", pero la app puede tocar Olymp | Corregido (sección 10) |

## 2. Problemas encontrados

1. **OCR bloqueante.** El eje de precios, el saldo, la barra superior y los botones se leían en el mismo hilo que el análisis. Los cuadros llegaron a tardar 3,6 s, y con eso la escala vencía y aparecía "Calentando".
2. **4–5 MB de memoria nueva por cuadro.** Cada lectura creaba un arreglo de píxeles nuevo, lo que obligaba al recolector de memoria a trabajar sin parar y frenaba al celular.
3. **Memoria sin activo.** Lo aprendido en un instrumento se aplicaba a todos los demás.
4. **Observaciones correlacionadas contadas como independientes.** Una jugada a 300 s registrada en cada vela de 10 s se contaba 30 veces sobre el mismo movimiento, lo que inflaba la confianza.
5. **Fuentes mezcladas.** En V6.6 el resultado real se sumaba a la memoria de sombra del mismo evento, y no existía ningún registro de operaciones simuladas.
6. **Probabilidad sin calibrar.** Se mostraba el acierto aprendido como si fuera la probabilidad de ganar.
7. **La exploración de V6.6 operaba en la cuenta.** Con "Aprender operando" la app tocaba Olymp sin evidencia; en la repetición de la grabación eso dio un acierto de 49–51 %.
8. **El riesgo vivía dentro del motor**, y el modo práctica lo relajaba (pausa de 2 min).
9. **El toque se contaba antes de confirmar** que Olymp abrió la operación (la pausa del motor contaba el toque).
10. **Firma expuesta** y README inexacto.
11. **Un turno podía quedar trabado** si el resultado nunca llegaba (se corrigió con una liberación automática).

## 3. Arquitectura V7

```
Captura (ImageReader, cuadro reutilizado)
   │
   ├─► Hilo OCR (1 tarea a la vez; si está ocupado, el cuadro se descarta)
   │      eje de precios + huella del eje · saldo · barra superior · botones · etiqueta exacta del precio
   │
   └─► Ciclo de lectura (nunca espera al OCR)
          ChartReader → precio (cierre en píxeles + escala vigente + desfase aprendido)
          Calidad de lectura (0–100 %)
          │   < 60 %: no se aprende · < 80 %: no se opera
          ▼
       MotorV7 ──► Indicadores · Régimen · Jugadas · Sombra · Modelo logístico · Simulación · Calibración
          │        Selector campeón/candidato · Análisis de pérdidas
          ▼
       RiesgoV7 (fuera del modelo, no se puede saltar)
          ▼
       Comprobaciones de ejecución (activo, vencimiento, frescura, calidad, una abierta)
          ▼
       Modo (Observación / Simulación / Demo / Real) + interruptor de emergencia  ← punto único en doTap
          ▼
       Toque → confirmación "Olymp abrió" → resultado por saldo → memoria REAL + calibración
```

Archivos nuevos (1.300 líneas):

| Archivo | Módulo |
|---|---|
| `MotorV7.kt` | Inteligencia de mercado, motor predictivo, aprendizaje inmediato y supervisado, simulación |
| `MemoriaV7.kt` | Memoria por activo, jerárquica, tres fuentes separadas, migración V6 |
| `IndicadoresV7.kt` | Análisis técnico incremental normalizado |
| `ModelosV7.kt` | Regresión logística en línea, calibrador, selector campeón/candidato, latencias P50/P95/P99 |
| `RiesgoV7.kt` | Protección del capital |
| `AnalisisPerdidas.kt` | Explicación verificable de cada pérdida |
| `AlmacenV7.kt` | Almacenamiento atómico, respaldos, migración, exportar e importar |
| `InformeV7.kt` | Informe en pantalla (solo números medidos) |

## 4. Módulos implementados

**M1 · Market Vision.** Velas, precio, ATR, volatilidad y velocidad (eficiencia ER) en tres marcos (vela del gráfico, ×4 y ×16). La calidad de lectura considera:

- la huella del eje: si las etiquetas se movieron, la escala no se usa;
- la edad de la escala;
- el número de etiquetas;
- el número de velas visibles;
- si hay etiqueta exacta del precio;
- si el activo está identificado.

**M2 · Market Intelligence.** Regímenes: tendencia ▲, tendencia ▼, rango, consolidación (rango con volatilidad baja), transición y caos (mercado desordenado), más la volatilidad baja, media o alta. Los eventos que no son régimen se detectan como jugadas: ruptura, falsa ruptura, retesteo, rebote (reversión en zona), continuación (retroceso terminado), impulso, agotamiento y ritmo. Cada una se mide también al revés.

**M3 · Análisis técnico.** EMA 5/9/13/21/50, RSI 14, MACD 12/26/9, Bollinger 20/2 (posición y ancho), ATR 14, ADX 14 (±DI), estocástico 14, momentum 10, cuerpo y mechas, distancia a soporte o resistencia, eficiencia y volatilidad relativa. Son 18 características normalizadas (en ATR o en escala −3 a 3). Ningún indicador opera solo.

**M4 · Motor predictivo.** Responde SUBE, BAJA, ESPERAR o NO OPERAR. Cada decisión trae:

- la probabilidad del modelo y la probabilidad calibrada;
- la confianza estadística, que es distinta de la probabilidad;
- el valor esperado por unidad;
- la estrategia y el modelo que la propone;
- el contexto (activo, vela, vencimiento y régimen);
- los motivos y los riesgos.

**M5 · Aprendizaje continuo.**
- A · Inmediato: indicadores, zonas y régimen se actualizan con cada precio.
- B · Supervisado: cada jugada se registra en sombra en 7 vencimientos (10–300 s) y cada vela se registra como muestra del modelo logístico; ambas se etiquetan al vencer, con la entrada desplazada por la latencia. El peso de cada observación es la fracción del horizonte que no se solapa con la anterior, para no contar como independiente lo que es el mismo movimiento.
- C · Estratégico: memoria por activo, estrategia, régimen, vela y vencimiento.
- Las fuentes se guardan por separado:
  - **SOMBRA**: observación del precio;
  - **SIM**: operaciones simuladas de los modelos;
  - **REAL**: solo operaciones que Olymp abrió **y** cuyo resultado salió del saldo. Lo no verificado no entrena.

**M6 · Memoria por activo.** Cada activo tiene memoria propia más una memoria general ("*"). La general se transfiere con un tope de 40 observaciones equivalentes, y solo si el activo no la contradice con evidencia (≥ 30 propias y una diferencia mayor a 2 errores estándar). Al cambiar de activo, las velas del anterior quedan 10 minutos en caché.

**M7 · Selector.** El campeón es la memoria bayesiana de estrategias; el candidato es la regresión logística de indicadores. Los dos operan en simulación con la misma latencia y sus resultados son prequenciales (fuera de muestra). El candidato reemplaza al campeón solo si cumple todo esto:

- tiene ≥ 200 operaciones simuladas;
- el mínimo plausible de su acierto (Wilson 95 %) supera el equilibrio;
- su valor esperado por operación es mayor que el del campeón por 0,02;
- su valor esperado es positivo en las dos mitades.

Un campeón logístico que queda bajo el equilibrio vuelve a la memoria bayesiana. En modo Real el cambio no es automático: queda "listo para autorizar".

**M8 · Expectativa.**

- Equilibrio = 1/(1+pago).
- Valor esperado = p·pago − (1−p).
- Intervalos de Wilson del 95 %.
- Brier, log loss y error de calibración (ECE).
- Caída máxima.
- Resultados por estrategia y por régimen.

Para proponer una operación se exige todo esto:

- ≥ 20 observaciones;
- confianza ≥ 70 %;
- probabilidad calibrada ≥ equilibrio + 1 punto;
- valor esperado > 0;
- que los resultados simulados más los reales no estén, con ≥ 20, por debajo del equilibrio.

**M9 · Velocidad.** OCR en su propio hilo con cola de una tarea (descarta cuadros), cuadro reutilizado (sin crear 4–5 MB por lectura), indicadores incrementales, imágenes del gráfico desactivadas con V7 y latencias P50/P95/P99 de cada componente:

- cuadro;
- OCR del eje;
- OCR del saldo;
- OCR de la barra;
- OCR total;
- motor V7;
- lectura→orden;
- toque→abierta;
- guardar memoria.

**M10 · Riesgo** (`RiesgoV7`, fuera del modelo):

- pérdida máxima del día: 8 montos;
- máximo 40 operaciones por día;
- protección de ganancia: tras +5 montos, se detiene si devuelve la mitad;
- 3 pérdidas seguidas → pausa de 15 min;
- caos → fuera del mercado;
- cambio de familia de régimen → espera 2 velas;
- pago mínimo de 80 %;
- separación de 20 s entre operaciones;
- una sola operación abierta (se libera sola si el resultado no llega en vencimiento + 2 min).

La app nunca cambia el monto. Los demás frenos de V6.6 siguen activos: tope diario por saldo, freno de sesión y escudo.

**M11 · Ejecución.** Antes de crear un dictamen comprueba:

- que el activo está identificado y es el mismo de la decisión;
- que el vencimiento de Olymp coincide con el de la decisión;
- que el precio tiene menos de 2 s;
- que la lectura es ≥ 80 %;
- que no hay otra operación abierta.

Dentro de `doTap` comprueba el interruptor de emergencia, el modo, el tipo de cuenta, la autorización real del día, que Olymp está en primer plano, que el botón está identificado y que no hay una ventana flotante encima. La operación cuenta como ejecutada solo cuando aparece la cuenta regresiva de Olymp.

**M12 · Backtest.** `V7BacktestTest` hace un walk-forward con 50 % de aprendizaje, 25 % de validación y 25 % de prueba, en orden temporal. Simula latencia de 1,5–2,1 s, 3 % de lecturas perdidas, pago de 90 % y empates. Las etiquetas solo existen después del vencimiento, así que no hay información futura.

**M13 · Interfaz.** La burbuja muestra:

- modo, activo, vela, vencimiento y pago;
- la decisión con su razón;
- probabilidad calibrada, confianza y valor esperado;
- los riesgos;
- el mercado (régimen, eficiencia, volatilidad, RSI y ADX);
- marcos y zonas;
- la calidad de lectura;
- el resultado real verificado del activo y el simulado del campeón;
- el estado de protección;
- el mejor vencimiento;
- el estado del aprendizaje y del campeón;
- las latencias.

En la pantalla principal: los 4 modos, el interruptor de emergencia, la autorización real, el informe V7, y exportar o importar la memoria.

## 5. Pruebas automatizadas

204 pruebas en total (las anteriores más las nuevas), todas pasan (`gradle testDebugUnitTest`). Las nuevas son:

- `V7Test`:
  - migración V6 con validación de integridad;
  - memoria por activo y transferencia o contradicción;
  - separación de fuentes;
  - límites de riesgo;
  - calibración;
  - selector (no cambia por rachas y en Real no cambia solo);
  - indicadores normalizados;
  - regresión logística;
  - análisis de pérdidas;
  - persistencia del modelo.
- `V7BacktestTest`: comparación walk-forward V6.6 contra V7 (escribe `/tmp/v7_backtest.txt`).
- `MotorV66` (copia congelada de V6.6, solo en pruebas) para la comparación.

No hay pruebas instrumentadas en un dispositivo: la captura de pantalla, el OCR de ML Kit y los toques por accesibilidad no pueden ejecutarse en este entorno (ver sección 8).

## 6. Resultados de rendimiento (medidos)

Motor V7 por precio en la JVM de pruebas: P50 7 µs · P95 31 µs · P99 64 µs. Esto **no** es el celular. Las latencias reales del Redmi 13C se ven en *Informe V7 → Latencias* después de usar la app.

## 7. Comparación V6.6 vs V7 (walk-forward, grabación de 34 h, memoria desde cero en ambos)

Validación más prueba (la mitad final de la grabación, nunca vista al aprender):

| Vela / vencimiento | V6.6 estricto | V7 |
|---|---|---|
| 10 s / 30 s | 230 ops · −11,5 u | 43 ops · −6,9 u |
| 10 s / 60 s | 211 ops · −11,5 u | 2 ops · −2,0 u |
| 15 s / 60 s | 112 ops · −1,8 u | 18 ops · +1,0 u |
| 10 s / 120 s | 199 ops · +13,8 u | 109 ops · +8,8 u |
| 15 s / 120 s | 170 ops · +1,0 u | 30 ops · +0,4 u |
| 5 s / 30 s | 204 ops · −31,1 u | 2 ops · −0,1 u |
| **Total** | **1.126 ops · −41,1 u** | **204 ops · +1,2 u** |

Lectura honesta:

- V7 opera 5,5 veces menos y pasa de −41,1 u a +1,2 u. Esto viene sobre todo de abstenerse donde no hay evidencia, en especial con velas de 5 s.
- **Ninguna configuración demostró una ventaja estadística.** Los intervalos de confianza del 95 % de ambos motores incluyen el equilibrio de 52,6 %.
- La mejor combinación en esta grabación fue velas de 10 s con vencimiento de 120 s: V7 hizo 83 operaciones en validación con 57,8 % de acierto y 26 en prueba con 53,8 %.
- El objetivo de investigación de 60–70 % **no** se alcanzó con estos datos. Que la app no opere cuando no tiene evidencia es lo que se pidió, no una falla.

## 8. Lo que no se pudo implementar o validar aquí

- **Pruebas en el celular.** La captura, el OCR, los toques y las latencias reales solo se pueden medir en el dispositivo. La validación en simulación y en demo (fases 11 y 12) queda en manos del usuario con el Informe V7.
- **Más datos para el modelo de V7.** La grabación disponible tiene un precio cada 2 s y no trae activo ni indicadores de Olymp. El modelo logístico necesita miles de etiquetas por activo antes de proponer: arranca desde cero y no se migra.
- **Memoria de patrones descubierta por similitud (M6).** Se cubre con la memoria por contexto y con el modelo logístico. La máquina del tiempo y la memoria de patrones de V6 se conservan, pero no participan en V7.

## 9. Seguridad de la firma

- Se retiraron del código el archivo `.jks` y las contraseñas. `build.gradle.kts` lee la firma de `keystore.properties` (fuera del control de versiones, hay un ejemplo en el proyecto) o de variables de entorno. Sin ellas se compila con la firma de depuración.
- `.gitignore` excluye claves, contraseñas y `local.properties`.
- La clave V6 se considera **comprometida**. V7 se firma con una **clave nueva (RSA 4096)** usando la **rotación de clave de Android (APK Signature Scheme v3)**, mediante un *linaje* V6 → V7. Así:
  - V7 se instala encima de V6.6 y conserva la memoria (Android 9+);
  - en el linaje, la clave vieja quedó con `rollback=false` y sin permisos compartidos, de modo que Android rechaza actualizaciones firmadas solo con la clave vieja una vez instalada V7;
  - Android 8.x (API 26–27) no conoce la rotación y sigue viendo la firma vieja (limitación de Android).
- El script `tools/firmar_v7.sh` firma sin contraseñas en el código (las lee de variables de entorno). El flujo de GitHub Actions firma solo con *secrets*.
- La clave nueva, el linaje y las contraseñas se entregan **aparte** (`firma-privada-V7.zip`). No van en el código.

## 10. Señales y operación automática (aclaración del README)

La app tiene dos comportamientos claramente separados:

1. **Señales (siempre):** lee la pantalla, muestra la burbuja y aprende. Así trabaja en los modos Observación y Simulación, y en Demo o Real con "Operar automático" apagado (solo vibra para que toques tú).
2. **Operación automática (opcional):** toca Arriba o Abajo en Olymp mediante el servicio de accesibilidad. Solo ocurre si se cumplen todas estas condiciones:
   - "Operar automático" encendido;
   - modo Demo con cuenta demo, o modo Real con cuenta real y la autorización del día;
   - el interruptor de emergencia apagado;
   - todas las comprobaciones de riesgo y de ejecución superadas.

## 11. Respaldo y migración de memoria

- Al primer arranque, V7 migra la memoria V6.6 (`v6mem`) a la memoria general. Valida cada celda: sin NaN, sin negativos y con formato correcto. Antes guarda una copia intacta en `respaldo_v6_<fecha>.json`. La memoria V6 **no se borra**.
- Archivos: `memoria_v7.json`, `modelo_v7.json` y `ticks_v7.json`. Se escriben de forma atómica (archivo temporal y luego renombrar), con 3 respaldos rotativos. Si un archivo está dañado, se lee el respaldo más reciente que funcione.
- Se guarda cada 60 s y al detener la lectura.
- Exportar e importar: los botones de la pantalla principal generan un JSON completo (memoria, modelo y memoria V6) en Descargas/SenalesVOTOS. La importación se valida antes de escribir.

## 12. Instalación

1. Instala `SenalesVOTOS-AI-V7.0.apk` **encima** de la app actual, sin desinstalar. Así conserva toda la memoria.
2. Si Android no deja instalarla, instala `SenalesVOTOS-AI-V7.0-firma-anterior.apk`. Es la misma app con la firma vieja.
3. Abre la app. El modo inicial es **Simulación**. Inicia la lectura como siempre.
4. Después de unas horas, abre **📊 Informe V7** y revisa: lo simulado del campeón, la calibración y las pérdidas. Pasa a **Demo** cuando el acierto simulado tenga un intervalo por encima del equilibrio.
5. Para la cuenta real: elige el modo Real y toca "Autorizar cuenta REAL por hoy". La autorización vence a medianoche.

---

## 13. V7.1 · Aprender operando en Demo

- **Modo inicial: Demo con "Aprender operando" encendido.** Quien venía de V7.0 en Simulación pasa a Demo automáticamente.
- Cuando el campeón no propone nada, opera la jugada que gana un sorteo de Thompson. Ese sorteo combina la memoria (con un tope de 60 observaciones) con los resultados de **HOY**, que pesan el doble:
  - lo que acaba de ganar se repite;
  - una jugada con ≥ 4 resultados hoy y menos de 35 % de acierto se deja;
  - tras 2 pérdidas seguidas exige más evidencia, pero no se detiene.
- Nunca pasa más de 2 min sin operar: si se cumplen, toma la jugada con mejor acierto entre memoria y sesión.
- **Memoria de sesión:** aprende al instante de cada resultado (por saldo o por precio). La memoria REAL de largo plazo sigue aceptando solo resultados verificados.
- **Riesgo en Demo aprendiendo:**
  - pérdida máxima del día: 60 montos;
  - máximo 300 operaciones por día;
  - pausa de 3 min tras 3 pérdidas seguidas;
  - separación de 10 s;
  - 1 vela de espera tras un cambio de régimen;
  - lectura mínima de 65 %.

  En cuenta Real todo sigue estricto.
- La burbuja muestra "¿Por qué no opera?" con los 3 motivos más frecuentes de los últimos 2 min, y avisa si "Operar automáticamente" está apagado.
- Prueba sobre la grabación (`V71AprenderTest`, memoria desde cero, latencia simulada):

| Vela / vencimiento | Operaciones por hora | Acierto | Espera mediana entre operaciones |
|---|---|---|---|
| 10 s / 30 s | 27,5 | 50,3 % | 50 s |
| 10 s / 60 s | 25,4 | 51,3 % | 70 s |
| 15 s / 60 s | 8,2 | 47,7 % | 150 s |
| 10 s / 120 s | 17,9 | 49,5 % | 130 s |

Aprender operando cuesta acierto (la app prueba). Por eso existe solo en la cuenta demo.

---

## 14. V7.2 · Autoaprendizaje sin enviar datos

- **La app lee su propio historial** (`historial.csv`) al encender y pasa a la memoria V7 los resultados de las versiones anteriores. Lo organiza por activo, estrategia, régimen, vela y vencimiento:
  - lo tocado y verificado con el saldo de Olymp va a la memoria REAL;
  - lo demás va a la memoria SIM.

  Lo hace una sola vez por fila: guarda hasta qué momento importó. Con el historial del 16/11 importa 502 operaciones reales verificadas; las principales son Ritmo con 249/478 e Impulso con 7/15.
- **Después de cada operación** la memoria se actualiza sola. En la burbuja aparece "📈 Lo que mejor le ha ido en <activo>": la combinación de vela y vencimiento con el mejor acierto real verificado (Wilson 95 %, con al menos 20 operaciones). Se recalcula con cada resultado; no hay que cambiar código.
- **La sesión pesa ×1 (antes ×2)**, y ya no se vuelve más exigente tras pérdidas seguidas. En 1.926 operaciones reales, después de ganar se acertó 49,6 % y después de perder 51,1 %: las rachas no predicen el siguiente resultado.
- **Análisis de pérdidas:** solo culpa al vencimiento si lo aprendido muestra que otro vencimiento acierta al menos 3 puntos más, con ≥ 30 observaciones.
- **Sin filtros nuevos:** no se filtra activo ni pago. Cada activo tiene su propia memoria y se puede operar en cualquiera.

---

## 15. V7.3 · Multi-operación (interruptor, apagado por defecto)

- **Una operación por cada señal de V7**, sin esperar a que cierre la anterior. Por defecto se permiten 3 abiertas a la vez (configurable de 1 a 10 en Ajustes), separadas al menos una vela (mínimo 5 s). Pueden estar en direcciones distintas: si V7 abrió ▲ y en la siguiente vela ve ▼, abre ▼.
- **Toque para cerrar el recuadro:** 0,65 s después de cada toque en Arriba o Abajo, la app toca la pantalla en el punto definido en Ajustes (por defecto 50 % del ancho y 45 % del alto). Eso cierra el recuadro con la cuenta regresiva y deja libres los botones. Tiene su propio interruptor.
- **Seguimiento individual de cada operación:**
  - entrada: el precio y la hora reales de esa operación;
  - apertura confirmada: el saldo baja en los 5 s siguientes, y esa bajada es el monto real de la operación;
  - resultado por precio: el precio al vencer frente a la entrada de esa misma operación;
  - resultado por saldo: la subida del saldo al vencer, solo si ninguna otra operación vence o se abre en ese instante; si hay choque, queda el resultado por precio, marcado como no verificado;
  - cada resultado enseña a V7 por separado (memoria, sesión, calibración y análisis de pérdidas).
- Se guarda `multi_operaciones.csv`, con una fila por operación: decisión, toque, entrada, salida, movimiento en ATR, si abrió, monto detectado, resultado por precio y por saldo, cuántas había abiertas y si fue exploración. Se exporta con el botón 📤.
- **Siguen activos:** emergencia, modo, riesgo del día, pausa por racha, caos, pago mínimo y tope diario. Con el interruptor apagado, todo funciona como en V7.2 (una operación a la vez).

---

## 16. V7.4 · Libro de cuentas por operación y memoria rápida

- **Libro de cuentas (multi-operación):** cada operación guarda su monto y su pago al abrir. Entre dos lecturas estables del saldo se prueban todas las combinaciones gana, empata o pierde de las que vencieron (hasta 8). Si una sola combinación explica el cambio del saldo, el resultado de cada una queda verificado por saldo. Si hay varias o ninguna, no se adivina: queda el resultado por precio, marcado.
- El CSV multi agrega estas columnas:
  - pago;
  - ganancia si gana;
  - resultado en dinero;
  - cuadre;
  - saldo tras el cuadre.

  Si el archivo existente es de V7.3, se conserva como `multi_operaciones_v73.csv`.
- **Rachas:** en 1.926 operaciones reales, la racha más larga fue de 11 ganadas y 10 perdidas, y hubo 47 rachas de 5 o más. Con el mismo acierto al azar se esperan 10,2 / 10,2 y 60 rachas. Las rachas observadas son las que produce el azar.
- **Memoria rápida + revisión tras 2 pérdidas** (interruptor experimental, apagado): suma lo de los últimos 8 min (vida media) y, tras 2 pérdidas seguidas, elige la jugada que va ganando ahora. En la grabación de 34 h, sin la memoria rápida y con ella:

| Vela / vencimiento | Sin memoria rápida | Con memoria rápida |
|---|---|---|
| 10 s / 30 s | 48,0 % | 46,0 % |
| 15 s / 30 s | 48,4 % | 49,0 % |
| 10 s / 60 s | 53,1 % | 51,5 % |

  Acierto tras 2 pérdidas: 49,4 / 46,9 / 55,5 % sin la memoria rápida, y 46,2 / 50,4 / 46,5 % con ella. **No mejoró**, y por eso viene apagada. Se deja para medirla en vivo.

---

## 17. V7.5 · Límites que no se quedan pegados y canal MM20

- **Límites del día:** se evalúan siempre con los topes actuales de Ajustes. Antes, un límite alcanzado quedaba "pegado" todo el día y sobrevivía al reinicio, aunque se subiera el tope. Hay topes separados para demo (60 montos y 300 operaciones) y real (8 y 40); 0 = sin límite. El botón **Reiniciar** de la burbuja pone en cero los contadores del día. No borra la memoria.
- **Canal MM20 de máximos y mínimos** (interruptor, encendido):
  - el techo es la media simple de 20 velas de los máximos y el piso, la de los mínimos;
  - precio debajo del piso: solo ventas; precio encima del techo: solo compras; dentro del canal: ambas;
  - las jugadas contra el canal no se operan, pero sí se aprenden en sombra;
  - jugada nueva **"Canal"**: con el canal inclinado a favor, se activa si el precio rompe el mínimo (o el máximo) de 10 velas, o si retestea el canal y rechaza;
  - se dibuja sobre el gráfico (puntos en los huecos entre velas y una banda en la zona libre con la regla) y aparece en la burbuja.

## 18. V7.6 — Cruce de EMAs 4 / 8 / 16

- **Qué es:** tres medias exponenciales sobre el cierre de cada vela: EMA 4 (rápida, azul), EMA 8 (media, amarilla) y EMA 16 (lenta, lila).
- **Señal:** en la vela en que las tres quedan alineadas por primera vez.
  - EMA4 > EMA8 > EMA16 → compra ▲.
  - EMA4 < EMA8 < EMA16 → venta ▼.

  La señal no se repite mientras sigan alineadas. No se usa en régimen "caos".
- **Integración:** es una jugada más (`cruce_ema`) dentro del motor V7.
  - Pasa por los mismos filtros que las demás: canal MM20 (no opera contra tendencia), confianza, riesgo y memoria por activo/régimen.
  - El aprendizaje en sombra la mide en 10–300 s.
  - "Aprender operando" la prueba y la memoria decide en qué contexto vale. Su inversa `cruce_ema_inv` también se mide.
- **Gráfico:** cuando está activa, las tres EMAs reemplazan a M1/M2. Se dibujan como puntos en los huecos entre velas y como continuación con etiqueta 4/8/16 en la zona libre.
- **Burbuja:** línea "EMA 4/8/16" con el estado (alineadas ▲/▼ o entrelazadas) y las velas desde el último cruce.
- **Switch:** "✖ CRUCE EMA 4/8/16" (clave `v76Cruce`, activo por defecto).
- **Backtest sobre la grabación (/tmp/v6series.csv, entrada +2 s):** 49–52 % según vela y vencimiento; con vela de 15 s y 60 s, 52.2 %. No hay ventaja demostrada todavía. La app la medirá por contexto en demo.

## 19. V7.7 — Supervisor Adaptativo de Rachas (SAR)

**Archivos nuevos:** `SupervisorSAR.kt`, `BacktestSAR.kt`, `app/src/test/.../V77Test.kt` (16 pruebas), `app/src/test/resources/reales_historial.csv` (2.638 operaciones reales del historial).

**Archivos modificados:**
- `MotorV7.kt`: instancia `sar`; campo `sarId/pSar/sarEstado` en `Decision`; `observar` por vela; `tick` resuelve virtuales; `supervisar()` al final de `evaluarVela`; resultados reales, confirmación y descarte; causas de pérdidas; persistencia en `modelo_v7.json`.
- `RiesgoV7.kt`: `rachaMax = 0` desactiva la pausa fija por pérdidas seguidas.
- `CaptureService.kt`: switch, pausa fija apagada con SAR, una sola abierta en amarillo/rojo, guarda de ejecución en rojo, línea en la burbuja, CSV de trazabilidad, latencia, reinicio, cuenta real deshabilitada.
- `InformeV7.kt`: sección SAR.
- `MainActivity.kt`: switch `v77Sar`.

**Qué significa cada probabilidad.** Estas magnitudes no se mezclan:

| Nombre | Qué es |
|---|---|
| `Decision.p` | Éxito estimado por el motor (memoria bayesiana + calibrador por tramos), en la dirección elegida. |
| `Decision.conf` | Confianza bayesiana de que la jugada supera el equilibrio. |
| `pSube` | Probabilidad direccional de los logísticos (por horizonte). |
| `pCal` | Probabilidad calibrada de éxito del SAR. |
| `evCal` | Rentabilidad esperada por unidad: `pCal·pago − (1 − pCal)`. |

La columna `probabilidad` del historial (67 % de media) es la del sistema de votos anterior. Su `p_calibrada` (50 % fijo) es del calibrador antiguo con A = B = 0. Ninguna de las dos describe las decisiones V7. El SAR escribe las suyas en `sar_decisiones.csv`.

**Calibración (1).**
- Es jerárquica: global → estrategia → (memoria V7 real + simulada, tope 60) → estrategia·régimen → estrategia·régimen·volatilidad·tramo de confianza·vencimiento.
- Cada nivel usa solo su residuo, así los datos no se cuentan dos veces. El prior es k = 20.
- Tiene olvido 0,997 por actualización y se recorta a 5–95 %.
- Solo aprende con resultados reales verificados (peso 1) y virtuales (peso 0,5), y siempre después de que el veredicto quedó guardado. Es prequencial, sin fuga.
- Bloqueo por calibración solo con evidencia ≥ 30 y límite superior 95 % bajo el equilibrio.

**Deterioro (2).** La puntuación D suma componentes interpretables en tres familias:

| Familia | Componente | Puntos |
|---|---|---|
| Resultados | z de los últimos 20 reales (≤ 15 min) contra lo esperado ≤ −1,645 con n ≥ 10 | +2 |
| Resultados | ese mismo z ≤ −1,0 | +1 |
| Resultados | CUSUM (k = 0,10, h = 3,0) | +1 |
| Resultados | 5 de las últimas 6 perdidas | +0,5 |
| Mercado | ≥ 2 cambios de familia de régimen en 5 min | +0,5 |
| Mercado | volatilidad ×1,6 | +0,5 |
| Mercado | régimen caos hace < 2 min | +0,5 |
| Estrategia | la estrategia, en reciente, con z ≤ −1,28 | +0,5 |
| Estrategia | ≥ 60 % de las pérdidas recientes por falsa ruptura o entrada tardía | +0,5 |

Niveles: normal < 1,25 ≤ moderado < 2,5 ≤ significativo.

Montecarlo del CUSUM: con el acierto esperado, la falsa alarma llega en promedio cada ~156 operaciones (mediana 115). Con 40 % de acierto se detecta en ~42.

**Riesgo y estados (3).** R se calcula así:
- min(D, 4)
- +1,5 calibración con evidencia (+0,5 si débil)
- +0,5 si la esperanza calibrada es < 0
- +1,5 episodio desfavorable (−0,5 favorable, −0,25 recuperación)
- +0,75 los horizontes 30/60/120 en contra (+0,25 moderado)
- +0,5 régimen recién cambiado

Transiciones:
- **ROJO** si R ≥ 4, D ≥ 1,25 y hay ≥ 2 familias de evidencia, y no está en enfriamiento.
- **AMARILLO** con deterioro moderado. Bloquea solo la señal con calibrada < equilibrio − 2 puntos, con calibración negativa comprobada, en episodio desfavorable o con contradicción multihorizonte sin calibrada que compense. Además limita a una operación abierta.
- **VERDE** opera normal y solo niega con calibración negativa comprobada.

**Pausa (3/6).**
- Dura 60 s. Al terminar se evalúa la recuperación. Si el deterioro sigue, se amplía una sola vez hasta 120 s en total. Al llegar a 120 s pasa a amarillo sí o sí.
- Después hay un enfriamiento de 60 s en que no vuelve a rojo, salvo que lleguen ≥ 2 resultados reales nuevos. Así no hay ciclos.
- Durante la pausa todo el motor sigue: lectura, indicadores, sombras, logísticos, simuladas.
- Cada señal bloqueada se sigue como virtual (`sar_virtuales.csv`), marcada y separada de las reales.

**Recuperación (7).** Hacen falta 2 puntos:
- virtuales de la pausa ≥ 3 con media posterior ≥ equilibrio: +1
- deterioro disipado: +1 (bajando: +0,5)
- cambio de familia de régimen: +0,5
- volatilidad normal: +0,5

Una sola ganancia virtual nunca basta. Amarillo → verde exige deterioro normal y (≥ 3 resultados con ≥ 2 ganados, o 3 min).

**Episodios (5).**
- Clave: régimen · volatilidad · alineación EMA 4/8/16.
- Beta con olvido 0,99 y máximo 400 claves.
- Se clasifica con ≥ 30 de evidencia y límites al 95 %.

**Multihorizonte (9).**
- Usa los logísticos de 30/60/120 s con la misma vela.
- Peso = fiabilidad comprobada ((acierto − 50 %) / 6 puntos, 0–1) × evidencia (nEval / 1000). Es cero si el acierto es ≤ 50 % o el Brier ≥ 0,25.
- Sin peso total ≥ 0,3 no opina.
- Nunca cambia el vencimiento: está probado en `motorNoCambiaVencimientoYSigueAnalizandoEnPausa`.

**Rendimiento.**
- El SAR es O(1), con estadísticas en memoria. Los CSV se escriben en el hilo de guardado.
- Presupuesto de 20 ms; si se excede, no se entra en esa vela.
- Medido en la JVM de pruebas: 7 µs de media por evaluación. En el teléfono se ve en Informe → Latencias "supervisor SAR (µs)".

**Prueba retrospectiva cronológica (4).** Los resultados llegan al vencer y las bloqueadas se tratan como virtuales con su resultado registrado.

| Muestra | Operaciones | Omitidas | Ganadoras evitadas | Perdedoras evitadas | Neto sin SAR | Neto con SAR | Máx. caída sin → con SAR | Pausas |
|---|---|---|---|---|---|---|---|---|
| Todo el historial real | 2.638 | 283 | 148 | 135 | −107,60 u | −106,62 u | 125,8 → 124,8 u | 17 (3.948 s) |
| Solo V7 | 803 | 56 | 24 | 32 | −40,27 u | −30,47 u | 53,5 → 43,7 u | 3 (520 s) |

Ninguna de las dos diferencias es estadísticamente significativa (24/56 = 43 % frente a 50 %, p ≈ 0,2). El SAR no crea ventaja: en el mejor caso reduce algo las pérdidas en los tramos malos. Hay que medirlo fuera de muestra en demo.

**Cuenta real:** queda deshabilitada en V7.7 hasta validar el SAR fuera de muestra.

## 20. V7.8: ajustes tras la sesión del 19–20/11

| | Antes | Ahora |
|---|---|---|
| Sesión V7.7 | 63 reales, 30 ganadas (47,6 %), −4,94 u | |
| Escudo de ganancias | Convirtió 83 señales V7 en "prueba" (ganaron 32/65 = 49 %) | Con el SAR encendido ya no frena señales del motor V7 (`sarManda` en CaptureService) |
| Latencia SAR en el teléfono | P95 2,8 ms · P99 7,9 ms · máx 17,6 ms, con presupuesto de 20 ms | Presupuesto 50 ms medido solo sobre el cálculo; formateo rápido `fm()` en lugar de `String.format` en la ruta de decisión; los registros se arman en el hilo de guardado (cola de funciones) |
| Episodio | régimen·volatilidad·EMA | Se agrega zona·dirección (RSI ≥ 50 / < 50 × dirección). Lo aprende solo y solo marca "desfavorable" con evidencia ≥ 30 y límite superior al 95 % bajo el equilibrio. Motivo: vender con el RSI abajo 76/160 = 47,5 %, comprar con el RSI arriba 77/146 = 52,7 % (V7.6 + V7.7) |
| "Aprender operando" | Thompson y elección forzada con la memoria en sombra, que diluía lo real | Lo real verificado suma aparte (×1,5, tope 40). Canal decía 54 % con 2/10 reales; Cruce EMA 52 % con 18/30 |

Backtest cronológico V7: neto −40,27 → −33,27 u; caída máxima 53,5 → 46,5 u. Latencia del SAR en la JVM: 3,5 µs de media.

## 21. V7.9: seguimiento alineado con Olymp

El banner "EN OPERACIÓN" estaba desfasado de Olymp en tres cosas:

1. **Reloj:** contaba desde el toque, no desde que Olymp abría. Mostraba 43 s cuando Olymp marcaba 00:38–00:39, y 32 s cuando marcaba 00:28.
2. **Precio de entrada:** usaba el precio leído por OCR al tocar. Una venta abierta en 7482,62 en Olymp quedó en ~7483,20, y el banner decía "+0,18 ATR" cuando en realidad perdía 2,1 ATR.
3. **Máximo y mínimo:** una lectura suelta del OCR quedaba como extremo. Por ejemplo, "mín −5,04 ATR" cuando el gráfico nunca llegó ahí.

Cambios:

- **`CaptureService.alinearConOlymp`:** 1,5 s después de abrir, lee por accesibilidad la cuenta regresiva de Olymp ("00:58"). Calcula el vencimiento real como lectura + segundos + 0,5 s. También toma el precio de entrada que muestra Olymp, y si la 1.ª lectura falla usa la 2.ª, a los 8 s.
  - Con eso corrige el seguimiento, el vencimiento de la operación (`g.horizonMs`) y su ventana.
  - Solo acepta un cambio de vencimiento de hasta 15 s y una entrada a menos de 6 ATR del precio vivo.
  - Con varias operaciones abiertas (multi) no toca el reloj.
- **`LiveTester.alinearOlymp`:** reinicia los extremos desde la entrada correcta.
- **Filtro de lecturas sueltas en `LiveTester`:** si una lectura se aparta más de 1,5 ATR de la mediana de las 3 últimas, se usa la mediana. Un pico real dura varias lecturas y se conserva.
- **Latencia nueva:** "desfase reloj Olymp (ms)".

## 22. V7.10: dirección por la tendencia de 3 minutos

**Problema.** El filtro de dirección del canal MM20 (máximos y mínimos de 20 velas) va retrasado. El 20/11 marcó "solo ventas" con el precio subiendo, y la venta se perdió.

**Prueba con las grabaciones del 18 al 20/11.** Son unas 14.600 velas de 10 s de Compound Index. Acierto de cada lectura de tendencia según el vencimiento:

| Lectura | 30 s | 60 s | 120 s |
|---|---|---|---|
| Última vela | 49,7 % | 49,9 % | 50,2 % |
| 1 min | 50,3 % | 50,3 % | 51,2 % |
| 3 min | 51,1 % | 51,6 % | 52,8 % |
| 5 min | 51,0 % | 51,5 % | 52,3 % |

**Qué no sirve.** Con las EMAs alineadas, la posición de la entrada no cambia el resultado: techo del rango, distancia a la EMA16 o carrera previa dan entre 49 % y 52 % en todos los quintiles. Un filtro de "no comprar arriba" no mejora.

**Cambios.**
- **`MotorV7.tendencia3m`:** mide el movimiento del cierre actual contra el de hace 3 min, en ATR. Si el último dato tiene más de 4 min (hueco en los datos), no opina.
  - Con tendencia clara (≥ 0,5 ATR) se descartan las jugadas en contra, igual que hacía antes el canal. En sombra siguen aprendiendo.
  - Con tendencia débil (0,15–0,5 ATR), en "aprender operando" suma hasta 4 pseudo-observaciones a favor de las jugadas que van con la tendencia y 4 en contra de las otras.
- **El canal se conserva** como jugada "Canal" y en el dibujo. El rótulo del gráfico ahora dice "tend. 3 min ▲/▼".
- **Burbuja:** nueva línea "Tendencia 3 min: ▲/▼ x ATR → solo compras / solo ventas / débil".
- **Switch:** `v75Canal` pasa a ser "No operar contra la tendencia de 3 min".

**Pruebas (`V710Test`).** Con tendencia clara nunca opera en contra. En tendencia sostenida, casi todo va a su lado. Sin tendencia, opera a ambos lados.

## 23. V7.11: jugadas de los videos, bandas ±2σ y piloto de temporalidad

**Jugadas nuevas** (`MotorV7.jugadasVideos`, cada una con su "_inv"; acierto medido en las grabaciones de Compound Index del 18 al 20/11):

| Jugada | Video | Regla | Acierto medido |
|---|---|---|---|
| `agot2s` / `agot2s_osc` | 2 | Precio ≥ 2σ del promedio de 120 velas; vela más chica que la anterior; sin máximo (o mínimo) nuevo frente a las 3 anteriores; la vela gira → operar en contra. Es `_osc` si además el RSI > 65 o el estocástico > 80 (< 35 / < 20 en el otro lado) | Velas de 10 s: 55–61 % (178 casos); `_osc` 57–63 % (131) |
| `barrido` | 5 | En las 3 velas previas barrió el mínimo (o máximo) de 10 velas y ahora cierra con cuerpo más allá del máximo (o mínimo) de las 4 anteriores | Velas de 60 s: 54–55 % a 2–5 velas (89) |
| `dos_prom` | 1 | Cierre del mismo lado de los promedios de 120 y de 30 velas, con vela de ese color | Velas de 30 s: 52–53 % a 3–5 velas (1.596) |
| `media20` | 3 | Tendencia según la SMA200; retroceso a la SMA20 y cambio de color | En 10 s funciona al revés: `media20_inv` 55 % a 1 vela (570) |

**Bandas ±2σ.**
- Puntos durazno en el gráfico, con el promedio en gris azulado y etiquetas +2σ y −2σ.
- En la burbuja: "Promedio 120 velas ±2σ: el precio está a x σ".
- Switch `v711Bandas`.

**Piloto de temporalidad.**
- **`PilotoTemporalidad`:** muestreo de Thompson con prior Beta(10,10) sobre 7 combinaciones de vela y vencimiento: 10/30, 10/60, 15/60, 30/60, 30/120, 60/120 y 60/180 s.
  - Aprende de los resultados reales verificados, con olvido de 0,995 por operación. Arranca con la memoria V7 real, con tope de 40 operaciones por combinación.
  - **Permanencia mínima:** 20 min y 15 operaciones.
  - **Permanencia máxima:** 60 min.
  - **Urgencia:** desde los 5 min si el SAR está en rojo, o si la combinación actual tiene ≥ 15 operaciones y va más de 3 puntos bajo el equilibrio. En urgencia nunca repite la misma combinación.
  - Un cambio manual del usuario reinicia la permanencia.
- **`AccionesOlymp`:** hace los cambios con toques.
  1. Busca por texto el control de la vela (barra de arriba) o del vencimiento (55–85 % de la altura de la pantalla) y lo toca.
  2. Busca la opción por texto ("30s", "30 s", "1m", "1 min", "01:00"…) o, si no hay opciones, usa los botones + y −.
  3. Verifica leyendo la pantalla otra vez.
  - Si no encuentra un control por su texto, usa la posición donde el usuario lo tocó por última vez (`TapService.clicsUsuario`, eventos `typeViewClicked`).
  - Si falla, cierra el selector y anota en `piloto_diagnostico.txt` los textos que vio.
- **`CaptureService.pilotoTick`:** revisa cada 30 s.
  - Solo cambia en demo.
  - Nunca con una operación abierta, en multi, ni dentro de los 20 s siguientes a un toque.
  - Mientras cambia, bloquea las entradas.
  - Después de 3 fallos seguidos se detiene esa sesión.
  - Registra los cambios en `piloto_cambios.csv`, y aparecen en la burbuja y en el Informe V7.
- **Switch:** `v711Piloto`.

**Pruebas (`V711Test`, 6).** Detección de las 4 jugadas; permanencia mínima y urgencia; elegir la mejor combinación cuando todas tienen datos; explorar las que no tienen datos; tratar 26 s como 30 s; cambio manual.

**Pendiente.** Cambio automático de activo.

## 24. V7.12: piloto ajustado a la pantalla real de Olymp y exportación de SAR y piloto

**Sesión del 20 al 21/11 (V7.11).** 218 operaciones, todas con vela de 10 s y vencimiento de 30 s: el piloto no llegó a cambiar nada. Resultado: 103 ganadas (47,2 %), −17,75 u, con un pago medio de 94 %.

| Grupo | Resultado |
|---|---|
| Barrido (nueva) | 23/37 (62 %) +7,71 u; en rango 22/34 (65 %) |
| Media20 (nueva) | 10/16 (62,5 %) |
| Media20 al revés (nueva) | 8/14 (57 %) |
| Ruptura al revés | 7/12 (58 %) |
| Dos promedios al revés | 4/13 (31 %) −5,28 u |
| Cruce EMA en rango | 10/23 (43 %) |
| Ritmo | 1/6 |
| Régimen rango | 65/146 (44,5 %) −19,67 u |
| Régimen transición | 34/67 (50,7 %) |

Medidas a 60 s, esas mismas operaciones dan 51,3 % frente a 47,2 % a 30 s. Es la tercera sesión seguida en que 60 s supera a 30 s (antes 54,8/51,5 y 52,1/48,8).

**Pantalla de Olymp (capturas del 21/11).**
- **Vela:** el botón "▯ 20s" abre el panel "PERÍODO DE TIEMPO", con una fila deslizable: 5s 10s 15s 20s 30s 1m 2m 5m.
- **Vencimiento:** la caja "Duración 25s" abre un panel con una fila deslizable (5 seg, 15 seg, 30 seg, 45 seg, 1 m…), una rueda h/min/seg y el botón "Finalizar".

**`AccionesOlymp`, reescrita.**
- La caja del vencimiento se busca por la etiqueta "Duración" y el valor que tiene debajo.
- Lee etiquetas como "30 seg", "1 m" y "2 min.".
- Si la opción no está a la vista, desliza la fila hasta 4 veces, hacia el lado que corresponde.
- Después de elegir toca "Finalizar". Si el panel sigue abierto usa el botón atrás, que también cierra el panel de la vela. Recién entonces verifica.
- `TapService` suma `deslizar` y `atras`.

**Exportación.** El autoguardado no incluía los archivos del SAR ni del piloto. Ahora exporta:
- `senalesvotos_sar_decisiones.csv`
- `senalesvotos_sar_virtuales.csv`
- `senalesvotos_sar_eventos.csv`
- `senalesvotos_piloto_cambios.csv`
- `senalesvotos_piloto_diagnostico.txt`

**Siembra del piloto.** Donde no hay operaciones reales, el piloto parte de lo medido en sombra para ese par vela·vencimiento, con un peso de 15 observaciones.

## 25. V7.13: la experiencia real pasa de un vencimiento a otro

- **`MemoriaV7.realTransferido`:** toma los resultados REALES de la misma jugada, en el mismo activo y régimen, pero con otra vela o vencimiento. Los cuenta a la mitad si es la misma vela con otro vencimiento, y a un cuarto si es otra vela. La celda exacta no se suma de nuevo, y otro régimen no se transfiere.
- **"Aprender operando"** (sorteo de Thompson y elección forzada) suma esa experiencia a la real propia, con el mismo ×1,5 y un tope de 40 operaciones.
  - Ejemplo: Barrido en rango con 23/37 reales a 10 s/30 s entra con ~½ de ese peso al pasar a 60 s.
- **El supervisor SAR ya transfería** por su nivel estrategia·régimen, que agrupa todas las velas y vencimientos.

## 26. V7.14: esperar una vela tras un impulso estirado, última operación en la burbuja y protección del permiso de toques

**Sesión corta del 21/11 (V7.13).** 7 operaciones a 60 s, 3 ganadas. La primera fue una venta por "impulso" a las 07:55: rompió el mínimo de 20 velas en régimen rango, con RSI 31 y el precio por debajo de la banda inferior (bollinger −1,5). La vela siguiente fue verde y el precio subió.

**Grabaciones del 18 al 21/11** (velas de 10 s, 1.414 impulsos con el precio estirado):

| Qué hace el bot | Acierto a 60 s |
|---|---|
| Entra en la misma vela | 49,9 % |
| Espera una vela; esta confirma y entra | 51,4 % (731) |
| Espera una vela; esta gira y opera en contra | 53,8 % (675) |

**Cambios.**
- **`MotorV7.esperaTrasEstirado`:** aplica a las jugadas de seguimiento (impulso, ruptura, ritmo, dos promedios, cruce EMA y canal). Cuando el precio ya está estirado a su favor (≥ 1,5σ del promedio de 120 velas, o RSI ≥ 68 / ≤ 32), la jugada queda pendiente una vela.
  - Si la vela siguiente confirma, la jugada entra con la nota "confirmado tras esperar 1 vela".
  - Si la vela siguiente gira, entra la jugada nueva `giro_impulso`, al lado contrario.
  - En la burbuja aparece "⏸ Esperando 1 vela…". Switch `v714Espera`.
- **Última operación en la burbuja V7.** Se mantiene hasta la siguiente operación y muestra:
  - ✓ GANÓ / ✗ PERDIÓ, la entrada (precio de Olymp si se leyó), el cierre y la diferencia de saldo;
  - si el precio leído por la app coincide con el saldo de Olymp;
  - la coincidencia acumulada de la sesión.
- **Permiso de toques.**
  - Botón "3b": pide batería sin restricciones (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) y abre el inicio automático de MIUI.
  - Si Android apaga el servicio mientras el modo automático está encendido, llega una notificación con vibración que abre los ajustes de accesibilidad.
  - `Fallos` guarda cualquier cierre inesperado de la app en `fallos.txt`, que se exporta.
- **Piloto.** El diagnóstico del 21/11 mostró que el panel de período abría bien y la opción estaba a la vista, pero la verificación se hacía con el panel todavía abierto. Ahora el piloto cierra con atrás cuando ve "PERÍODO DE TIEMPO" o "Cerrar hoja", y solo después verifica.

## 27. V7.15: cuidar la ganancia de una racha

Regla pedida por el usuario para proteger el capital. Funciona en demo, en real y en "aprender operando". Switch `v715CuidarRacha`, encendido por defecto.

- Lleva 3 o más ganadas reales seguidas: sigue operando.
- La primera pérdida después de esa racha pausa las entradas 2 minutos.
- Durante la pausa todo lo demás sigue funcionando: lectura del mercado, sombra, simuladas, memoria y supervisor.
- La racha vuelve a contar desde cero después de cada pérdida.
- La regla se aplica en `RiesgoV7`: contador `rachaGanadas` y `pausaRachaHasta`, que se guardan y se reinician con el día. Por eso tiene prioridad sobre las propuestas y sobre "aprender operando".
- La burbuja muestra "racha N ganadas" y, en pausa, "🛡 pausa X s tras cortar racha".
- Pruebas en `V715Test`:
  - pausa de 2 min tras 3 ganadas y una pérdida;
  - una racha de 5 sigue operando y solo pausa al perder;
  - con 2 ganadas no pausa;
  - apagado no pausa;
  - la racha se reinicia después de la pausa.

## 28. V7.16: regla de parada con alarma, archivo único, recorrido visual y chequeo de integridad

**Regla de parada tras la racha** (interruptor `v716Parada`, encendido; funciona en demo y real y solo si "Cuidar la ganancia" está encendido):
1. 3 o más ganadas seguidas → pierde una → pausa de 2 min (V7.15).
2. Al volver, el bot queda *vigilando*: si pierde 2 seguidas, espera 2 min más (`espera_ultima`).
3. Tras la espera hace **una** operación. Si la pierde, **se detiene** (`parado`): no abre operaciones, sigue leyendo y aprendiendo.
4. Si gana en cualquier punto de la cadena, vuelve a lo normal.
5. La parada no se borra al cambiar de día ni al reiniciar la app: solo con **Reiniciar** (burbuja) o apagando el interruptor.
6. Al detenerse avisa una vez: notificación de alta prioridad (canal "Bot detenido (alarma)"), vibración y sonido de alarma durante 12 s.

**Eventos de la sesión** (`eventos_sesion.csv`: `epoch_ms,tipo,hasta_ms,detalle`): `pausa_racha`, `espera_ultima`, `parada`, `recupera`, `reanuda`.

**Archivo único**: en cada guardado completo (cada 30 min y al detener, o con los botones nuevos) se escribe `Descargas/SenalesVOTOS/auto2/senalesvotos_TODO_<sesión>.zip` con TODOS los reportes (livianos y pesados), el recorrido, el chequeo de integridad y `LEEME_indice.txt`. El nombre lleva la sesión, así que no se crean copias "(1)", "(2)". Los archivos sueltos se siguen guardando como antes. El zip se escribe en flujo para no llenar la memoria.

**Recorrido visual** (`senalesvotos_recorrido_<sesión>.html`, plantilla en `assets/recorrido.html`): se abre sin internet. Muestra:
- velas de 5 s a 1 min con EMA 4/8/16;
- cada operación como recuadro entrada → vencimiento (verde ganó, rojo perdió) con el porqué (columna `ver`), el SAR y la integridad;
- frenos del SAR con lo que habría pasado (operaciones virtuales), pausas, espera y parada, y el estado del SAR en una franja;
- navegador de la sesión completa, lista de operaciones, estrategias, comportamiento del activo por bloques de 10 min y una lectura rápida automática.

Botones: "📊 Ver el recorrido de la sesión" y "📦 Enviar TODO en un solo archivo (zip)".

**Chequeo de integridad**: compara el resultado oficial de Olymp con el que da el precio visto por el bot (entrada de Olymp → precio 1,5 s después del vencimiento), cuenta las diferencias a favor y en contra y el deslizamiento de la entrada. Hay señal de sesgo solo si hay ≥ 8 diferencias y |a favor − en contra| > 2·√diferencias.
- Medido en las 289 operaciones del 20–21 nov: 85 % de coincidencia con +1,5 s, y diferencias parejas (21 a favor / 18 en contra) → sin sesgo.
- El desfase de ~1–2 s viene del tiempo entre el toque y el cierre real de Olymp.

Pruebas: `V716Test` (cadena completa hasta la parada, ganar en la última oportunidad, ganar al volver, interruptor apagado, persistencia, CSV con comillas, integridad). Total: 253 pruebas.

## 29. V7.17: brújula de tendencia

Archivo `BrujulaV7.kt`; interruptor `v717Brujula`, encendido (demo y real).

**Cómo calcula el puntaje.** Antes de cada entrada combina dos lecturas:
1. **Marcador por dirección:** acierto de SUBE y acierto de BAJA en los últimos 20 min. Cuenta reales y fantasmas ya vencidas (desde 65 s antes de decidir hacia atrás), con un mínimo de 3 por lado.
2. **Proyección del precio de 5 min:** eficiencia direccional entre −1 y +1, igual a (precio ahora − precio hace 5 min) / suma de los movimientos minuto a minuto.

Puntaje de la entrada = (acierto de su dirección − acierto de la contraria) + eficiencia × dirección.

**Qué decide con el puntaje.**
- Si es ≤ umbral (−0,3 al inicio), la entrada queda en **fantasma**: se registra y se resuelve por precio, pero no arriesga dinero.
- En "aprender operando" la brújula filtra las candidatas: elige la mejor que vaya con el mercado y mide en fantasma la mejor de las que iban en contra (como mucho una por minuto).
- Con puntaje ≥ 0,3 la razón de la entrada dice "a favor".
- Todo lo demás queda igual: SAR, pausas, parada y estrategias.

**Cómo aprende sola.** Con las últimas 30 frenadas (mínimo 15) y al menos 10 nuevas desde el último ajuste:
- si las frenadas habrían ganado ≥ 56 %, el umbral baja 0,1 (frena menos, tope −0,8);
- si ganaban ≤ 46 %, sube 0,05 (afina, tope −0,2).

Persiste en `modelo_v7.json`.

**Registro y vista.**
- `brujula.csv` guarda: estado por minuto, frena, frena_res y ajuste. Va en el zip y en el recorrido: franja de tendencia arriba, rombos de las entradas en fantasma y la sección "Brújula".
- La burbuja muestra "🧭 Tendencia SUBE · SUBE 17/26 · BAJA 3/18 · precio ▲ · frenos acertados x/y".

**Evidencia.** Sobre 419 operaciones reales del 19 al 22 de noviembre:

| | Operaciones | Acierto | Resultado |
|---|---|---|---|
| Sin brújula | 419 | 51 % | −7,9 u |
| Con brújula | 289 | 54,0 % | +12,1 u |
| Frenadas | 130 | 43,8 % | −20 u |

En la sesión del 22 de noviembre habría dejado en fantasma la #71 y de la #75 a la #79, salvo la #77 (una compra).

**Pruebas.** `V717Test`. Total: 261 pruebas.

## 30. V7.18: mapa del mercado en vivo (aprende durante la sesión)

La sesión del 22/11 (08:15–08:54, velas de 10 s muy grandes, 9/23) mostró que el mercado puede pasar de "sigue la tendencia" a "va y viene":
- Las compras después de subir fuerte ganaron 3 de 9.
- Las compras después de una caída ganaron 3 de 4.

La brújula V7.17 asumía continuación y su ajuste necesitaba ≥ 15 frenadas, así que reaccionaba tarde.

**Mapa en vivo** (dentro de `BrujulaV7`):
- **Escenarios.** Cada 10 s el bot clasifica el escenario: U/D/F según si en 5 min subió, bajó o fue de lado (eficiencia ±0,35), y u/d/f según la vela de 20 s (±0,5 del movimiento típico por minuto).
- **Lecturas virtuales.** En cada escenario lanza una lectura virtual a 30 s y a 60 s, y al vencer anota si el precio subió.
- **Memoria.** Las anotaciones pierden peso con una vida media de 15 min. El mapa se alimenta siempre, también en pausa o parado, y se guarda.
- **Probabilidad.** P(sube | escenario) = (subidas + 5) / (total + 10).

**Regla de fantasma.** Una entrada queda en fantasma si:
- el mapa dice que en este escenario esa dirección gana < 47 % (con ≥ 15 lecturas efectivas), o
- va contra la tendencia (puntaje ≤ umbral) y el mapa NO dice que esa dirección gana > 53 % en este escenario.

**Evidencia** (420 operaciones reales, 19–22/11):

| Versión | Operaciones | Acierto | Resultado |
|---|---|---|---|
| Base | 420 | 50,5 % | −10,8 u |
| Brújula sola | 290 | 53,1 % | +7,2 u |
| Brújula + mapa | 268 | 55,2 % | +17,6 u |

Las 152 frenadas iban al 42 %. Por sesión del 22/11:
- 08:15: −3,7 → −1,6 u
- 01:18: −0,7 → +8,0 u

**Dónde se ve:**
- Burbuja: "📈 Mapa en vivo (tras subir): sube 43 %".
- `brujula.csv`: estado por minuto con el resumen del mapa y el motivo de cada fantasma.
- Recorrido: motivo de cada rombo y la nota "📈 Mapa en vivo".

**Pruebas:** `V718Test`. Total: 266 pruebas.

## 31. V7.19: sondeo antes de operar y aviso de toques

**Sondeo** (interruptor `v719Sondeo`, encendido). El bot observa 90 s (`MotorV7.cfg.sondeoS`) sin abrir operaciones:
- con el primer precio de la sesión;
- al cambiar de activo;
- tras más de 5 min sin leer precio.

Mientras sondea:
- La burbuja dice "🔎 Sondeando el mercado antes de operar: N s · precio subiendo ▲ (tras subir + vela arriba) · mueve 0,45 por minuto".
- Todo lo demás sigue aprendiendo: sombras, mapa en vivo y SAR.

**Lectura con poco historial.** `BrujulaV7.recorrido`:
- Si no hay 5 min de precio, usa lo que haya desde 90 s, con pasos de 30 s.
- Con eso la brújula (eficiencia) y el mapa (escenario) opinan al terminar el sondeo, en vez de esperar 5 min.
- Antes, en los primeros 5 min de cada sesión la brújula no tenía precio para opinar.

**Aviso de toques.** Si el permiso de accesibilidad no se conecta en los primeros 20 s (pasa a veces tras actualizar la app):
- avisa con una notificación;
- la burbuja muestra "⚠ SIN PERMISO DE TOQUES".

Antes solo avisaba si el permiso se caía después de haber funcionado.

**Pruebas:** `V719Test`. Total: 270 pruebas.

## 32. V7.20: selector de personalidad (se ajusta solo)

Archivo `PersonalidadV7.kt`, dentro de la brújula. Interruptor `v720Personalidad`, encendido por defecto.

**Jugadores virtuales.** Cada 10 s el bot juega en fantasma con dos jugadores:
- **SEGUIDOR:** va con el movimiento de 5 min (eficiencia > 0,35).
- **CONTRARIO:** va contra el extremo de 2 min (z ≥ 1,5) o, si no hay extremo, contra el movimiento de 5 min.

Cada lectura se resuelve a 30 s y a 60 s. Las operaciones reales cuentan doble para la familia que jugó.

**Memoria que se ajusta sola.** El bot mide en paralelo con memorias de 3, 6 y 12 min. Usa la que mejor viene acertando a quién le va a ir bien (meta-aprendizaje con vida media de 20 min). Así decide solo qué tan rápido cambiar de personalidad.

**Personalidad.**
- Para fijar personalidad pide al menos 6 lecturas efectivas por jugador.
- Es **SEGUIDOR** o **CONTRARIO** si un jugador le saca ≥ 6 puntos al otro; si no, es **MIXTA**.

**Decisión.**
- Las entradas del estilo que va perdiendo quedan en fantasma.
- En modo CONTRARIO no se frena por ir contra la tendencia, porque eso es lo que funciona en vaivén.
- Lo demás de la brújula y el mapa sigue igual.

**Registro y vista.**
- `brujula.csv` lleva el evento `personalidad` en cada cambio y el estado por minuto.
- En el recorrido aparece una segunda franja arriba: azul = seguidor, violeta = contrario.
- La burbuja muestra "🎭 …".

**Evidencia.** Simulación con 522 operaciones reales de 11 sesiones (19 al 22/11):

| Memoria | Resultado |
|---|---|
| Sin personalidad (base) | −21,4 u |
| Fija de 15 min | −20,9 u |
| Fija de 3 min | −13,7 u |
| Meta 3/6/12 | −13,7 u (elige 3 min el 94 % del tiempo) |

En la sesión del 22/11 09:49 el resultado pasa de −11,8 a −8,4 u.

**Otros cambios.**
- La burbuja muestra "✋ MODO MANUAL" cuando AUTO está apagado.
- El recorrido incluye el toque y si Olymp abrió la operación.

**Pruebas.** `V720Test`. Total: 276 pruebas.

## 33. V7.21: arranque cuidadoso, personalidad estable y reanudar solo

### Arranque cuidadoso
Interruptor `v721Arranque`, encendido por defecto.

**Cuándo se activa.** Mientras la ganancia de la sesión sea menor que el colchón (1,5 u, `MotorV7.cfg.colchonU`), la entrada solo pasa si:
- la personalidad está definida, la entrada es de ese estilo y el acierto en fantasma de ese estilo es ≥ `umbralArranque` (58 % al inicio); **o**
- el precio está de lado y el mapa en vivo da ≥ ese umbral con ≥ 15 lecturas. Esta vía no vale si es la entrada forzada de "2 min".

La ganancia de la sesión se cuenta desde el último sondeo (`pnlBase`). Con colchón opera normal. Si lo pierde, vuelve a cuidarse.

**Cómo se ajusta solo.** Las entradas frenadas por el arranque se miden en fantasma, sobre las últimas 20:
- si ganaban ≥ 62 %, el umbral baja 2 puntos (mínimo 54 %);
- si ganaban ≤ 45 %, sube 2 puntos (máximo 64 %).

**Simulación sobre 12 sesiones, con personalidad y colchón de 1,5 u:**

| Umbral | Resultado total | Operaciones |
|---|---|---|
| Sin arranque | −23,4 u | ~545 |
| 55 % | −11,2 u | 108 |
| 58 % | −1,9 u | 87 |
| 62 % | +3,0 u | 59 |

Costo: algunas sesiones casi no operan mientras no haya colchón.

### Personalidad estable
Histéresis en la personalidad:
- un estilo nuevo debe sostenerse 60 s para tomar el mando;
- para volver a MIXTA, la diferencia debe bajar de 2 puntos.

En la sesión de las 13:38 la personalidad cambió 34 veces en una hora.

### No forzar en MIXTA
`noForzarEnMixta`: sin estilo definido no se fuerza la entrada de "2 min sin operar", salvo que haya una señal confirmada.

### Reanudar solo tras una parada
Interruptor `v721Reanudar`, **apagado** por defecto. Si lleva ≥ 10 min parado y hay un estilo definido con ≥ 60 % en fantasma:
- vuelve a operar en arranque cuidadoso;
- avisa con una notificación.

### Burbuja
Muestra "🛫 Arranque cuidadoso · sesión ±x u" o "✅ Con colchón".

### Nota
El motor solo procesa cuando la calidad de lectura es ≥ 0,6. Si el gráfico no está en pantalla (por ejemplo, viendo el historial de Olymp), la brújula y la personalidad no aprenden en ese rato. Por eso el registro de la brújula se cortó a las 14:41 del 22/11.

### Pruebas
`V721Test`. Total: 282 pruebas.

## 34. V7.22 · Detector de cambio de mercado (fin de racha)
- **Cuándo se activa:** después de una buena racha (4 de 5 ganadas o colchón ≥ 1,5 u), si los resultados se apagan
  (de las últimas 4 solo 2 ganadas, de las últimas 6 máximo 3, y ya devolvió ≥ 1 u desde el máximo) **y** el mercado lo
  confirma: la ventaja entre Seguidor y Contrario se cerró 20 puntos o más, o el precio pasó de tendencia a ir de lado.
  Si los resultados empeoran mucho (6 últimas con ≤ 2 ganadas) entra aunque el mercado no lo confirme.
- **Qué hace:** 5 min en fantasma (sigue leyendo, simulando y aprendiendo), la personalidad vuelve a MIXTA y olvida el
  85 % de lo anterior para reaprender rápido con la memoria corta.
- **Cuándo retoma:** a los 5 min si ya hay estilo claro (líder ≥ umbral de arranque, 54–64 %); si no, a los 10 min como
  máximo. Retoma en arranque cuidadoso: vuelve a armar colchón antes de operar normal.
- **Visible en:** burbuja (🔄), eventos `cambio_mercado` / `retoma` en eventos_sesion.csv y en el recorrido.
- **Interruptor:** "🔄 DETECTOR DE CAMBIO DE MERCADO" (v722Cambio, encendido por defecto).
- APK solo arm64-v8a (Redmi 13C) para que pese ~11 MB.

## 35. V7.23 · Consejo de agentes + juez
- **Agentes (mismo gráfico, distinta mirada):** Tendencia (recorrido 5 min), Extremos (z del precio frente a 3 min),
  Impulso (empuje de 20 s), Retroceso (retroceso corto dentro de la tendencia), Mapa (mapa en vivo del escenario) y
  Marcador (qué dirección viene ganando en 20 min). Cada uno vota SUBE, BAJA o se abstiene.
- **Aprende en la sesión:** cada 10 s cada agente deja una lectura en fantasma al vencimiento en uso; su acierto pierde
  peso con vida media de 6 min. El juez pesa a cada agente por su ventaja sobre el 50 %; los que aciertan menos no cuentan.
- **Modos:** interruptor "🏛 CONSEJO DE AGENTES" (encendido = observador) y "🏛 EL CONSEJO DECIDE" (activo). En observador
  opina y registra, sin tocar operaciones. En activo deja en fantasma la entrada cuando el juez está claramente en contra
  (apoyo ≤ umbral, más agentes en contra que a favor, juez con ≥ 8 lecturas y ≥ 52 % de acierto).
- **Se ajusta solo:** si lo que vetaba empieza a ganar (≥ 56 %), veta menos; si sigue perdiendo (≤ 44 %), afina.
- **Dónde se ve:** burbuja (línea 🏛 con el acierto del juez, los 3 mejores agentes y cómo terminaron las entradas a favor
  / en contra), consejo.csv en el zip TODO y en los datos del recorrido.
- Orden en la cadena: estrategia → riesgo → brújula → arranque → consejo → SAR.

## 36. V7.24 · Cinta de medias, escalas y rango (consejo de 9 agentes)
- **Cinta:** 6 medias exponenciales sobre muestras de 5 s (periodos 3, 5, 8, 13, 21, 34 ≈ 15 s a 3 min). Ordenadas
  (rápida arriba = ▲, abajo = ▼) y abriéndose (ancho > 105 % del de hace 20 s) → vota esa dirección; enredada → se calla.
- **Escalas:** cambio del precio a 15 s, 1 min y 4 min; vota solo si los tres van al mismo lado y el de 1 min supera 0,3
  del movimiento normal por minuto (como el escáner multi-temporalidad, adaptado a una sola gráfica).
- **Rango:** con la cinta enredada (de lado), si el empujón de 20 s es fuerte (> 0,4), apuesta a que se devuelve.
- El juez los pesa igual que a los demás: solo cuentan cuando vienen acertando más del 50 % en fantasma.
- Reproducción con precios grabados: sesión 16:24 (tendencia) Cinta 59 %, Escalas 62 %, juez 64 %; sesión 19:54 (de lado)
  Cinta 35 %, Escalas 38 % → el juez no les da peso en ese mercado.
- Recorrido: botón "Cinta de medias" (encendido) dibuja la cinta verde/roja/gris; EMA 4/8/16 queda opcional.

## 37. V7.25 · Niveles fijos, agentes Bordes y Persigue (consejo de 11)
- **Niveles fijos en pantalla** (interruptor "📏 NIVELES FIJOS", encendido): la capa visual dibuja los niveles del
  LevelTracker (quietos hasta una ruptura real; al romperse cambian de papel ↺) en lugar de las zonas que se recalculan.
- **Bordes:** rango de 4 min (sin los últimos 15 s); con la cinta enredada vota el rebote en el 12 % del borde; con la cinta
  ordenada y abriéndose, la ruptura a favor de la tendencia.
- **Persigue:** empujón de 20 s > 0,5 del movimiento normal a favor de la cinta → lo sigue. Memoria larga propia (vida media
  30 min). Si acierta ≥ 55 % con ≥ 20 lecturas en fantasma, puede proponer entradas reales (separadas ≥ 40 s) cuando
  ninguna otra estrategia lo hace; pasan por riesgo, brújula, arranque, consejo y SAR como cualquier entrada.
  Interruptor "🏃 PERSIGUE PUEDE OPERAR" (encendido); apagado = solo fantasma.
- Simulación previa (85 h grabadas, 1–24 nov, decisión cada 10 s, 30 s): Bordes de lado 50–52 %; Persigue sin filtro 49,9 %;
  Persigue con la puerta del 55 % → 6,3 op/h y 50,8 %; con 58 % → 3,8 op/h y 53,3 %. Se deja en 55 % por pedido, para
  medirlo en demo.

## 38. V7.26 · Capas estables y tarjeta fluida
- **Capas estables:** si en un cuadro no se lee la escala del eje, se conserva la última capa buena hasta 4 s; con la capa
  del cerebro V6 elegida ya no se cambia a la capa técnica (H/LH/LL, VAH/POC/VAL, BOS, ZZ) en los cuadros malos. Un cuadro
  sin velas no borra el dibujo: se oculta solo tras 3 s seguidos sin lectura. El dibujo se envía como máximo 4 veces/s.
- **Tarjeta fluida (evita "la aplicación no responde"):** medidor, votos y título se calculan en el hilo de lectura; el hilo
  principal solo pinta. La tarjeta se repinta como máximo cada 350 ms (abierta, cada 1 s), nunca mientras se toca o se
  desplaza (espera 1,5 s), solo cambia los textos que cambiaron, y el detalle/estadísticas (tope 5.000 caracteres) solo
  se pintan con la tarjeta abierta.

## 39. V7.27 · Vuelta atrás de V7.26 y lectura protegida
- Se quitan los cambios de V7.26 que empeoraron la lectura: ya no se conserva una capa vieja 4 s (quedaba corrida encima de
  velas y eje), ya no se limita el dibujo a 4 veces/s y la tarjeta vuelve a pintarse de inmediato.
- Se mantiene: los cálculos pesados de la tarjeta fuera del hilo principal, no repintar mientras se toca/desplaza la tarjeta
  (evita "no responde"), detalle solo con la tarjeta abierta, y no saltar a la capa técnica en cuadros malos.
- **Zona de lectura protegida:** la capa visual no dibuja nada desde 4 % antes del eje de precios hacia la derecha (ahí lee
  el OCR el eje y la etiqueta del precio). Las etiquetas de niveles van a la izquierda de la zona libre y las de las EMA
  dicen "ema4/ema8/ema16" (antes "4/8/16": el OCR podía tomarlas como números del eje).
- **Ritmo de lectura fijo:** un cuadro cada 150 ms descontando lo que tardó el anterior (antes: lo que tardara + 200 ms).
- Burbuja: "Lectura X % (…) · N precios/min" para vigilar la lectura en vivo.
- Medición del motor con el consejo (escritorio, 1.164 precios): 0,12–0,33 ms por precio con o sin consejo; el consejo no es lo
  que frena la lectura.

## 40. V7.28 · La app ya no se cierra por memoria
- **Causa:** cada reporte se leía ENTERO a memoria para copiarlo a Descargas. La grabación de precios ya pasa de 50 MB y los
  registros (SAR, brújula, consejo) crecen sin fin: cada 2 min (livianos) y cada 30 min (grabación + TODO) la app pedía
  más de 150 MB de golpe → Android la cerraba; mientras tanto el teléfono se ponía lento y la lectura del precio caía
  (sesión 21:37: de 28 a 1 precio por minuto).
- **Arreglo:** todos los reportes se copian EN FLUJO desde el disco (64 KB a la vez) al guardarlos y al armar el TODO.zip;
  el recorrido lee el historial línea a línea. Los registros que crecen (SAR, brújula, consejo, filtradas, etc.) se recortan
  a los últimos 1,5 MB cuando pasan de 4 MB; historial y grabación no se recortan. Guardado automático liviano cada 5 min;
  los pesados solo al detener o con los botones. El hilo de guardado corre con prioridad baja.
- **Medición nueva:** lectura.csv (en el TODO): por minuto, precios leídos, cuadros, ms por cuadro, memoria usada y calidad.
- Ritmo de lectura: meta de 200 ms por cuadro descontando lo que tardó (mín. 60 ms de respiro).

## 41. V7.29 · Lectura continua, capa limpia, temporalidad fija y guardado sin pérdida
- **Seguir el eje sin OCR** ("🎯", encendido): con la última escala leída se guarda la huella del eje (píxeles claros por
  renglón, sin el rótulo del precio). Si en un cuadro las etiquetas ya no están en su sitio, se busca cuántos píxeles se
  corrió el eje (±120) y, si coincide ≥ 80 % y las firmas de las etiquetas corridas confirman, la escala se ajusta
  (a' = a − b·d) sin esperar al OCR, hasta 20 s desde la última lectura OCR. Con zoom no coincide y se espera el OCR.
  Probado con pantallazos reales: corrimientos de −55 a +100 px detectados exactos; zoom rechazado (≤ 0,53).
- **OCR con prioridad para el precio:** saldo cada 1,5 s solo con un resultado por leer (si no, cada 10 s); barra superior y
  botones cada 10 s.
- **Protección de lectura** ("📵", encendida): tras un hueco de precio > 3 s, 5 s de precio continuo antes de operar;
  "aprender operando" pide ≥ 20 precios en el último minuto y no compra/vende contra eficiencia 5 min ≤ −0,5. Burbuja:
  "📵 Sin lectura del precio hace N s".
- **Capa limpia** ("🧼", encendida): en pantalla EMA 4/8/16, el soporte y la resistencia fijos más cercanos y la operación;
  canal, bandas y medias viejas no se dibujan (se siguen calculando).
- **Piloto:** ya no cambia vela ni vencimiento salvo que se encienda "🎛 EL PILOTO PUEDE CAMBIAR".
- **Guardado:** copias en flujo (V7.28) y la parte vieja de los registros que crecen se ARCHIVA comprimida en archivo/ (va en
  el TODO); no se borra nada. Historial y grabación intactos.
- lectura.csv agrega eje_ocr_min y eje_seguido_min (cuántas veces por minuto se leyó el eje por OCR y cuántas se siguió por píxeles).

## 42. V7.30 · Exploración con criterio, freno de sesión y contexto de entrada
- **Exploración con criterio** ("🎓", encendida): "aprender operando" solo hace operaciones reales con jugadas que en los
  últimos minutos (memoria rápida) tienen ≥ 8 lecturas y acierto ≥ equilibrio, y que no van contra la cinta abriéndose.
  Lo forzado por "2 min sin operar" que no convence se prueba en fantasma.
- **Freno de sesión** ("🛑", encendido): al perder 4 u desde la referencia (inicio o último freno), 5 min en fantasma
  aprendiendo y retoma solo; la nueva referencia es el saldo de ese momento. Evento "freno_sesion"; línea roja en la burbuja.
  Persigue tampoco opera durante el freno.
- **Contexto de entrada** (ContextoV7): zona en el rango de 2 min (a favor / medio / en contra) × movimiento de los 30 s
  previos (venía a favor / quieto / venía en contra); lecturas fantasma cada 10 s para ambas direcciones, reales ×2, vida
  media 20 min. Por defecto SOLO MIDE (burbuja "🧩 Mejor… · peor…"); el interruptor "🧩 … DECIDE" lo vuelve filtro.
- Simulación con el motor sobre 85 h grabadas (vela 15 s / 30 s, payout 95 %, sin la regla de parada):
  hoy 780 ops 52,4 % +17,6 u (caída máx. 23,0) · criterio 490 ops 53,5 % +20,9 u (18,0) · contexto como filtro 747 ops
  51,1 % −2,1 u (28,4) · freno 831 ops 52,6 % +21,2 u (23,7) · las tres 330 ops 52,7 % +9,3 u (18,6).

## 43. V8.0 · Fase 1: ablación, exploración con presupuesto, esperas medidas y vencimientos en fantasma
- **Ablación de V7.30** (motor completo sobre 85 h grabadas, quitando un módulo a la vez, vela 15 s / 30 s, pago 95 %):
  el único efecto claro es la BRÚJULA (sin ella: 653 ops, 46,9 %, −56,3 u, frente a ~450 ops y 48–52 %). El arranque
  cuidadoso dejaba al bot hasta 2 h sin operar (1.ª operación a los 7–9 min de mediana). Persigue operando restó
  (sin él 53,7 % / +16,0 u en una corrida). Repetir V7.30 con otra semilla del sorteo Thompson dio de −22,9 a +13,6 u:
  las diferencias menores a ±25 u entre configuraciones son ruido.
- **Exploración con presupuesto** ("🧪", encendida; reemplaza el sorteo, las entradas forzadas y la exploración con
  criterio): toma la jugada con mayor estimación combinada (memoria + sesión + últimos minutos + real + tendencia),
  sin azar; opera si la estimación ≥ equilibrio − 1 punto, o si lleva 3 min sin operar y la estimación ≥ 50 %;
  nunca contra la cinta abriéndose; separación ≥ 45 s; si la exploración pierde 3 u en la última hora, solo fantasma.
- **Reconocimiento de 150 s** al arrancar (sondeo); arranque cuidadoso y Persigue operando quedan APAGADOS por defecto
  (claves nuevas v80Arranque / v80Persigue; se pueden encender).
- **Esperas medidas:** cada tramo ESPERA (sin ventaja) / BLOQUEADO (riesgo, lectura, freno, sondeo) / OPERA con inicio, fin,
  segundos y motivo en esperas.csv; burbuja "⏳ Esperando ventaja m:ss · motivo" o "⛔ Bloqueado m:ss · motivo".
- **Vencimientos en fantasma:** cada 15 s la mejor dirección del motor se mide a 30, 60, 90, 120, 180 y 300 s
  (HorizontesV8; sesión y acumulado persistido); burbuja "📏 …" y vencimientos_fantasma.csv cada 5 min. No cambia Olymp.
- **Resultados de la simulación (85 h):** V8.0 hace la 1.ª operación a los ~2,6 min (V7.30: 7–9 min), ~14–17 op/h,
  acierto 49,7–53,1 % según pequeñas variaciones de parámetros (−58 a +53 u: ruido de trayectoria). Sesión del 25/11:
  V7.30 23 ops 56,5 % +2,35 u, 1.ª a 9,2 min · V8.0 53 ops 56,6 % +5,50 u, 1.ª a 2,7 min. Ninguna muestra ventaja robusta.
- MotorV7.rnd ahora se puede fijar (pruebas reproducibles). Pruebas: V80Test (3) + AblacionTest. Total 312.

## 44. V8.0.1 · Freno igual que Olymp, detector menos sensible y vencimientos de las reales
- **Freno de sesión con cuenta propia.** Antes usaba el P&L diario de RiesgoV7, que se reinicia a medianoche: la sesión
  del 27–28 nov frenó diciendo "perdió 4 u" cuando Olymp iba −2,2 u. Ahora el freno suma cada operación real UNA vez
  (por id), con el resultado verificado por saldo cuando lo hay, y al frenar escribe cuántas fueron verificadas.
- **Detector de cambio de mercado menos sensible.** Exige devolver ≥ 2 u desde el máximo (antes 1), máx. 1 ganada de las
  últimas 4 (antes 2) y ≥ 20 min desde el cambio anterior; la fantasma dura 3–5 min (antes 5–10). Con los eventos de la
  sesión del 26–27 nov: de 10 activaciones (71 min) quedarían ~4 de 3–5 min.
- **Vencimientos de las operaciones reales.** Cada operación que Olymp abre se mide también por precio a 30/60/90/120/180/300 s
  desde su entrada: burbuja "📏 Tus operaciones reales medidas a…" y vencimientos_reales.csv (sesión y acumulado).
  El vencimiento real sigue siendo el que se pone en Olymp (vencimientoAuto): la app no lo cambia sola.
- Pruebas: V801Test (4). Total 316.

## 45. V8.1 · Dirección y momento de entrada (operando de verdad en demo)
Motivo: en 4.046 operaciones reales la "probabilidad" del motor no distingue (≤55 %: 50,3 % · >70 %: 50,4 %) y las
pérdidas de las capturas del 28 nov fueron entradas tarde (vender tras caer 6 ATR) o contra un movimiento fuerte.
Módulo EntradasV81 (interruptor "🎯 ENTRADAS V8.1", encendido):
- **A · Retroceso:** las señales normales se alternan 1 a 1: "inmediata" (como siempre) o "retroceso" (espera ≤ 45 s a que
  el precio vuelva ≥ 0,3 ATR en contra; si se va ≥ 1 ATR a favor o pasa el tiempo, no entra). Al entrar se revisan otra vez
  las puertas de seguridad y la regla de no ir contra la tendencia clara de 3 min.
- **B · No perseguir:** si el precio ya corrió ≥ 2 ATR a favor de la señal en 30 s, no entra.
- **C · Giro tras extremo:** tras ≥ 2 ATR en 30 s entra al rebote (separación 90 s), con las mismas puertas de seguridad
  y sin ir contra una tendencia clara de 3 min.
- **D · Confianza real:** el % que muestra cada entrada sale de lo ganado de verdad por tipo de entrada × movimiento previo
  (Beta 1/1, olvido 0,5 % por operación, persistido en el modelo).
- Registro: entradas_v81.csv (cada operación con su tipo de entrada, movimiento previo, espera, confianza y resultado) y
  burbuja "🎯 Entradas V8.1 (sesión): inmediata · retroceso · giro · no perseguí · sin retroceso".
- Pruebas: V81Test (4). Total 320.

## 46. V8.2 · Sin exploración y giro tras extremo como jugada principal (vencimiento 30 s)
Motivo (sesión 28 nov 09:47): 3 exploraciones BAJA en mercado alcista perdidas en 5 min → presupuesto agotado → 24 min
quieto; luego un giro perdido y freno. En 4.091 operaciones reales: exploración 48,7 % (n 1.753) vs señales 50,6 %;
tendencia de 5/15 min sin efecto (46–53 %). Giro tras extremo (≥ 2 ATR en 30 s) en 88 h de precios: rebote a 30 s 53,2 %
(n 1.086), a 120 s 54,4 %. El usuario decide seguir en 30 s.
- **Sin exploración** (interruptor "🚫 SIN EXPLORACIÓN", encendido): el motor ya no abre operaciones "para probar";
  opera solo sus señales (alternando inmediata / retroceso) y el giro.
- **Giro primero:** en cada cierre de vela el giro va antes que la señal normal, y además se vigila **entre velas** (cada
  precio), con separación de 90 s y las puertas de seguridad (freno, una abierta, lectura, sondeo, riesgo).
- **Excepción a la regla de tendencia de 3 min para el giro:** un extremo de 2 ATR casi siempre deja esa tendencia
  "clara" y la regla lo bloqueaba; con 3 min de 2–4 ATR a favor del extremo el rebote acertó 56,1 % (n 383).
  Para las señales normales la regla sigue igual.
- Pruebas: V82Test (2) y V710Test ajustado al giro. Total 322.

## 47. V8.2.1 · Giro con el ATR de la vela
El giro medía el extremo contra el ATR de 1 min (≈ 0,85) en vez del de la vela de 15 s (≈ 0,38, el de la prueba de 88 h y
el que muestra la burbuja): pedía más del doble de movimiento y casi nunca entraba (sesión 28 nov 11:20: 0 operaciones en
10 min). Ahora usa micro.atr() y respeta la pausa roja del SAR (no su veredicto amarillo). Repetición con los precios de 4 sesiones: 12–21 giros por hora.

## 50. V8.2.1-R · Regreso a la V8.2.1
A pedido del usuario se vuelve al código exacto de la V8.2.1 (la sesión 11:41–12:41 en que el bot ganó las 3 que hizo):
se retiran la V8.3 (no_ejecutadas, reconocimiento corto, giro 1,5 ATR, aprendizaje del giro por tipo) y la V8.4 (cambio de
ejecución). Solo cambia versionCode (108) para instalar encima de la V8.4 sin perder la memoria.
