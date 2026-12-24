# Auditoría de Auto-Gym · diciembre de 2026

Revisión hecha el 23 de diciembre de 2026 sobre `main` con el PR 98 (nueva revisión de propuestas) ya incluido. Recorrí la app en un emulador con Android 16 y datos inventados, y leí el código. La sección 5 dice qué quedó sin revisar. No hay cambios de código en esta entrega.

## 1. En un minuto

**Cómo está la app.** El corazón funciona bien: entrenas, registras y los datos quedan guardados aunque el teléfono cierre la app a mitad de una serie. Los problemas serios están casi todos alrededor: la app deja de generar semanas cuando el historial crece, una unidad corregida llega mal al agente y un archivo dañado te deja sin salida. Además, Progreso todavía no responde rápido si estás mejorando.

**Lo primero que haría:**

1. **Quitar el tope que corta la generación de semanas** (punto 1). Con unas 60 series por semana, deja de funcionar cerca de la semana 11.
2. **Respetar la unidad que corriges** (punto 2). Hoy 140 lb se convierten en 140 kg en Progreso, en el CSV y en lo que lee el agente.
3. **Hacer que el fin del descanso siempre te avise** (punto 3). Con el teléfono en silencio no vibra y nadie te lo dice.
4. **Blindar los respaldos y la recuperación** (puntos 4 y 5). Hoy, un archivo dañado también bloquea el botón de restaurar.
5. **Evitar el cierre por accidente y mostrar las repeticiones en el resumen** (puntos 6 y 7). Son dos cambios pequeños que se notan en cada entrenamiento.

**Lo que ya está bien y no tocaría:**

- La notificación y el panel flotante: se registra con un toque y un doble toque no duplica series.
- El guardado: cerré la app a la fuerza en pleno descanso y volvió con las series y la cuenta correctas.
- El aviso de cambio en el descanso («+70 kg» para la serie siguiente).
- **Deshacer** en Hoy (cerrar o repetir la semana, cardio sin cronómetro) y el diálogo que explica qué pierdes al borrar una sesión.
- Cuerpo: el formulario es rápido y las tendencias dicen cuánto cambiaste y desde cuándo.
- La revisión nueva de propuestas: qué cambia, por qué y botones siempre a la vista.
- La clave de Claude: se guarda cifrada y no sale en respaldos ni exportaciones.
- El tema oscuro y el editor de sesiones pasadas, que conserva lo escrito al girar el teléfono.

## 2. Hallazgos

**Prioridad.** Alta: pierde datos, bloquea o te hace creer algo falso. Media: molesta seguido. Baja: detalles.
**Esfuerzo.** Pequeño: un PR corto. Mediano: un PR con varias pantallas o pruebas. Grande: varios PR.

Las rutas de código parten de `app/src/main/java/com/example/workoutpoc/`.

### Prioridad alta

#### 1. La app deja de generar semanas cuando el historial crece

- **Qué pasa.** Al llegar a unas 560–600 series guardadas, aparece «El intercambio supera 1 MiB; reduce su contenido». No hay nada que puedas reducir. Fallan el contexto para un agente externo y la generación dentro de la app.
- **Evidencia.** Con un año inventado, Exportar → «Preparar contexto» falla en el emulador. Medí el momento exacto con una prueba desechable:

  | Series por semana | Última semana que funciona |
  | ---: | ---: |
  | 32 | 18 |
  | 60 | 10 |
  | 80 | 7 |
  | 100 | 6 |

  El límite se comprueba en `exchange/ExchangeModels.kt:75` y `:92`. Se mide el texto con sangrías y saltos de línea, que ocupa unas cuatro veces más que el texto compacto que la app envía a Claude. `agent/GenerateViewModel.kt:142` pasa por la misma comprobación. La generación con Claude no la ejecuté (sin clave); esa parte sale del código.
- **Por qué importa.** Corta la función principal antes de terminar un ciclo de 12 semanas. Además, cada generación envía todo el historial, así que cada semana cuesta más.
- **Propuesta.** Primero, medir el texto compacto. Con eso, un año a 27 series por semana ocupa 593 KiB y cabe. Después, enviar completas las últimas 6–8 semanas y un resumen de las anteriores. El servidor de `mcp/` tiene el mismo tope y hay que cambiarlo a la vez.
- **Esfuerzo:** pequeño el primer paso, mediano el segundo. **Prioridad:** alta.
- **Estado (2026-12-23).** Resuelto. Se mide el texto compacto, en la app y en el servidor. Las últimas 8 semanas entrenadas van completas (7 o 6 si no caben) y las anteriores, resumidas. Con 100 series por semana caben casi cuatro años; un año cuesta por solicitud menos que antes un ciclo de 12 semanas. Ver [historial resumido](../JSON_EXCHANGE.md#summarised-history).

#### 2. Si corriges la unidad de una serie, Progreso y el agente la ignoran

- **Qué pasa.** Registras 140 kg, lo corriges a 140 lb y la sesión lo muestra bien. Pero Progreso sigue diciendo «140 kg × 12» y suma 3360 de volumen. El CSV y el agente también reciben kilos.
- **Evidencia.** Visto en el emulador al corregir una serie y abrir el ejercicio en Progreso. Una prueba desechable confirmó que la exportación, el CSV y las gráficas salen en kilos. Esos cuatro sitios leen la unidad del plan, no la corregida: `exchange/WorkoutResultsExport.kt:53`, `history/HistoryCsv.kt:38`, `catalog/Exposures.kt:53` y `catalog/ExerciseHistory.kt:22`.
- **Además, la app puede olvidar tu unidad.** Al corregir una serie, guarda lb como preferencia de ese ejercicio. Si el ejercicio todavía no está en el catálogo, no guarda nada y no avisa (`catalog/CatalogRepository.kt:101`). Y el catálogo solo se llena al abrir Progreso → Ejercicios o la pantalla de estancamiento (`catalog/CatalogViewModel.kt:30`). Lo confirmé con una prueba desechable. Le pasa a quien entrena ejercicios nuevos sin pasar por Progreso.
- **Por qué importa.** 140 lb son 63,5 kg. El agente puede recetarte más del doble de lo que levantaste. También incumple lo acordado en [mejoras del plan](AUTOGYM_MEJORAS_PLAN_Y_ENTRENAMIENTO.md): el contexto debe incluir la unidad corregida.
- **Propuesta.** Una sola función que diga la unidad real de cada serie, usada en los cuatro sitios y con prueba en cada uno. No hace falta tocar los datos guardados: la unidad correcta ya está ahí. Llenar el catálogo al guardar un programa o aprobar una semana, no al mirar una pantalla. En el editor, aclarar que cambiar de kg a lb no convierte el número.
- **Esfuerzo:** pequeño. **Prioridad:** alta.

#### 3. Con el teléfono en silencio, el fin del descanso no avisa

- **Qué pasa.** Al llegar a cero, la app solo vibra. En modo silencio Android descarta esa vibración, no hay sonido y la app no lo advierte.
- **Evidencia.** Emulador en silencio: el sistema marcó la vibración como `ignored_for_ringer_mode`. La causa es que se pide como «notificación» (`timer/RestHaptics.kt`). El código del reloj la pide como «alarma».
- **Por qué importa.** Mucha gente entrena con el teléfono en silencio. Descansas de más sin enterarte.
- **Propuesta.** Pedir la vibración como alarma, igual que en el reloj, y dar en Ajustes la opción de sumar un sonido corto. Si el teléfono tiene la vibración apagada, decirlo una vez al empezar.
- **Sin comprobar.** Con la pantalla apagada y el ahorro de batería forzado, la vibración sí llegó en el emulador. Un teléfono real puede dormirse más; el propio `README.md` lo reconoce. Vale la pena probarlo en el Samsung.
- **Esfuerzo:** pequeño. **Prioridad:** alta.
- **Estado (2026-12-23).** Resuelto, salvo el sonido opcional, que queda por decidir. La vibración se pide como alarma y llega también en silencio; si el teléfono la va a descartar, la sesión lo dice una vez. Falta probarlo en un teléfono físico. Ver [fin del descanso](../REST_ALERT.md).

#### 4. Un solo archivo dañado bloquea la app y también el rescate

- **Qué pasa.** Si se daña el archivo de la sesión actual, Hoy muestra errores junto a «Aún no hay programa» y «Registra tu primera medición». Parece que perdiste todo, aunque el resto esté intacto. Exportar y restaurar un respaldo también fallan. La única salida es desinstalar.
- **Evidencia.** Dañé `workout.json` a propósito en el emulador y probé Hoy, Sesiones, Ajustes, exportar y restaurar. Es el comportamiento descrito en [respaldo completo](../FULL_BACKUP.md): restaurar se cancela si cualquier archivo actual no se puede leer.
- **Por qué importa.** Es poco probable, porque la app escribe con cuidado. Pero, si pasa, el respaldo no sirve justo cuando lo necesitas.
- **Propuesta.** Una pantalla de rescate que diga qué está dañado y qué sigue bien. Que guarde una copia del archivo dañado y permita restaurar encima. Y nunca mostrar «Aún no hay programa» cuando la lectura falló.
- **Esfuerzo:** mediano. **Prioridad:** alta.
- **Estado (2026-12-23).** Resuelto. La app dice qué parte no se puede leer y el resto se sigue usando. **Recuperar datos** permite restaurar un respaldo encima o seguir solo sin lo dañado, siempre con una copia del archivo antes. Un archivo de una versión más nueva o un fallo de lectura pasajero no se tratan como daño. Ver [respaldo completo](../FULL_BACKUP.md#when-a-local-file-cannot-be-read).

#### 5. El respaldo automático puede hacerte restaurar una copia vieja

- **Qué pasa.** Si reinstalas la app, deja de reemplazar su respaldo y empieza a sumar archivos. El que no lleva número, el que cualquiera elegiría, es el de la instalación **anterior**. Además, el respaldo solo se hace al terminar un entrenamiento. No se hace antes de borrar una sesión o un plan, ni antes de reemplazar una semana. El siguiente entrenamiento pisa la única copia donde aún estaba lo borrado.
- **Evidencia.** Con la carpeta vacía: dos entrenamientos dejaron un archivo, correcto. Reinstalé e hice otros dos: quedaron cinco archivos, y el que no tiene número era el viejo. La app solo busca su nombre exacto, no los que Android numera (`backup/BackupExporter.kt:64`).
- **También.** La pantalla dice que el último respaldo «está en Descargas → Auto-Gym» aunque esa instalación nunca haya hecho uno. Y un respaldo de una versión nueva no se abre en una más vieja. Eso es a propósito y el mensaje lo explica, pero solo guardas un archivo: si vuelves a una versión anterior, no tienes con qué restaurar.
- **Propuesta.** Guardar las últimas cinco copias con la fecha en el nombre. Hacer una antes de borrar o reemplazar. Mostrar en pantalla cuándo fue la última de verdad.
- **Esfuerzo:** mediano. **Prioridad:** alta.
- **Estado (2026-12-23).** Resuelto. Las copias llevan la fecha en el nombre, se hacen también antes de borrar, reemplazar o restaurar, y se conservan las últimas cinco más la que aún tenga algo borrado. La pantalla muestra cuándo se hizo la última. Ver [copias automáticas](../FULL_BACKUP.md#automatic-copies).

### Prioridad media

#### 6. Un toque termina el entrenamiento, sin preguntar

- **Qué pasa.** «Terminar entrenamiento» está justo debajo de «Deshacer última serie» y actúa al instante. No existe «Continuar». Si entras a un día por error y lo terminas sin series, Hoy pasa al siguiente y en Sesiones queda un «No realizado». Aun así, la tarjeta verde felicita con «Entrenamiento parcial · Resultado guardado».
- **Evidencia.** Lo terminé con 3 de 7 series en un toque (`presentation/WorkoutScreen.kt:319`). Se puede reparar: eliges el día otra vez o borras la sesión, pero nada te lo indica.
- **Propuesta.** Preguntar solo si faltan series: «Te faltan 4 series. ¿Terminar?». Si no hay ninguna serie, ofrecer «Descartar». Y dejar «Continuar entrenamiento» en el resumen hasta que lo cierres.
- **Esfuerzo:** pequeño; mediano con «Continuar». **Prioridad:** media.

#### 7. El resumen y el detalle de una sesión no muestran las repeticiones

- **Qué pasa.** Cada serie muestra peso objetivo y real, RIR y duración. Faltan las repeticiones, que son la mitad del resultado.
- **Evidencia.** Resumen al terminar, y Progreso → Sesiones. Corregí las repeticiones de una sesión pasada y, al guardar, el detalle no muestra el cambio. Debajo de cada serie sin duración pone «Sin dato», sin decir de qué (`presentation/SessionReviewContent.kt:53`).
- **Propuesta.** Una línea por serie: «140 kg × 12 · RIR 2» y debajo «Objetivo: 140 kg × 10 · RIR 2» solo si fue distinto.
- **Esfuerzo:** pequeño. **Prioridad:** media.

#### 8. Progreso no responde «¿estoy mejorando?»

- **Qué pasa.** Abre en una lista técnica: «Cada ejercicio tiene un ID estable…» y «ID squat · 208 series registradas». Al entrar a un ejercicio, primero ves un formulario para editarlo. Con un año de datos, la gráfica aparece después de seis pantallas. La lista por semanas empieza por la más vieja. Y la mejora se marca con una flecha hacia **abajo**, en verde.
- **Evidencia.** Recorrido con 52 semanas inventadas. Textos en `catalog/CatalogScreen.kt:52` y `:57`; flecha en `catalog/PhaseComparisonSection.kt:57`.
- **Por qué importa.** Es la pregunta que trae a la persona a esta pestaña.
- **Propuesta.** En la lista, una frase por ejercicio: «Sentadilla · 80 kg × 8 · +5 kg en 4 semanas», con los más recientes arriba. Al entrar: resultado, gráfica e historial. La edición, detrás de un botón. Los ID no se muestran.
- **Esfuerzo:** mediano. **Prioridad:** media.

#### 9. Adherencia crece sin fin y empieza por lo más viejo

- **Qué pasa.** Primero salen metas y cinco líneas de leyenda. Luego, la semana 1. Con un año, la semana actual queda debajo de unas 200 tarjetas. Un día de solo cardio dice «Series prescritas: 0/0 completadas · 0 omitidas · 0 sin registro». Los botones repiten «Quitar «no realizado» de Semana 1 · intento 1 · Día B».
- **Evidencia.** `planning/AdherenceScreen.kt:85`, `:107` y `:114`; recorrido con 52 semanas.
- **Propuesta.** La semana actual arriba y abierta; las anteriores, en una línea («Semana 3 · 3 de 4 días»). No mostrar ceros. Botón corto: «Quitar marca».
- **Esfuerzo:** mediano. **Prioridad:** media.

#### 10. En Sesiones, lo útil queda al final

- **Qué pasa.** Cada fila dice «2026-12-22 04:47 · Recomposición (ficticio) · Semana 1 · intento 2 · Día A». Debajo: «Parcial (terminada antes) · 3 completadas · 0 omitidas · 4 sin registro». Una sesión completa dice «Completado» dos veces, en el texto y en la etiqueta. Arriba, el tiempo activo se corta desde la primera hora: tres horas se leen «3:00:0».
- **Evidencia.** `history/HistoryScreen.kt:230`. El título se arma en `history/SessionHistory.kt:60`. El recuadro corta el texto sin avisar (`ui/Components.kt:292`).
- **Propuesta.** «Día A · mar 22 dic» como título y «Semana 1 · 3 de 7 series · 42 min» debajo. El programa, solo si tienes más de uno. El estado, una sola vez. El tiempo, como «3 h». La misma fecha en el resto de la app; el respaldo hoy dice «2026-12-23 06:11 GMT».
- **Esfuerzo:** pequeño. **Prioridad:** media.

#### 11. Si Android cierra la app, la notificación no vuelve sola

- **Qué pasa.** Los datos se salvan, pero desaparecen notificación, panel y vibración. Al reabrir, la cuenta sigue bien en pantalla. Aun así, no vuelve ningún aviso hasta que tocas «Iniciar — Notificación» de nuevo. Nadie te lo dice.
- **Evidencia.** Cerré el proceso en pleno descanso y reabrí la app. El servicio no pide volver (`overlay/WorkoutOverlayService.kt:89`).
- **Propuesta.** Al abrir la app con una sesión en curso, recuperar el modo que usabas. Si no se puede, mostrar «Se cerró el aviso. Reactivar».
- **Esfuerzo:** pequeño. **Prioridad:** media.

#### 12. Regenerar una semana a propósito se presenta como error

- **Qué pasa.** Pides otra versión de la semana 2 y la revisión abre con «No se puede aprobar todavía» en rojo. Abajo, un botón sí te deja reemplazarla. Los cambios se comparan con la semana 1, no con la semana 2 que vas a perder.
- **Evidencia.** Propuesta de una semana ya guardada en el emulador; `proposal/ProposalScreen.kt:284`. El PR 98 no cambia este mensaje.
- **Propuesta.** Un aviso neutro: «Esto reemplaza tu Semana 2» y qué registros se borran. Comparar con la versión guardada. El rojo queda para problemas reales.
- **Esfuerzo:** mediano. **Prioridad:** media.

#### 13. «12 preguntas del agente» que el agente no hizo

- **Qué pasa.** Hoy dice 4 preguntas pendientes y, después de mirar Progreso, dice 12. No cambió nada en tu plan. Son preguntas fijas de la app: cuatro generales y una por cada ejercicio sin equipo indicado. Las de equipo aparecen cuando Progreso llena el catálogo, como en el punto 2.
- **Evidencia.** `questions/PlanningQuestions.kt` y `catalog/CatalogViewModel.kt:30`; lo vi en el emulador: Hoy y Agente dicen 4; abres Progreso → Ejercicios, y los dos dicen 12.
- **Por qué importa.** Un número que crece solo termina ignorado, y tapa las preguntas que sí importan.
- **Propuesta.** En Hoy, mostrar solo las que cambian la próxima semana, como «Completa 4 datos para tu plan». Las de equipo, dentro de cada ejercicio y con respuesta en un toque.
- **Esfuerzo:** pequeño. **Prioridad:** media.

#### 14. Empezar desde cero exige un archivo que nadie te dio

- **Qué pasa.** Una app vacía te pide importar un programa. No ofrece un ejemplo ni explica cómo conseguir uno. Con el archivo listo, son unos nueve toques hasta la primera serie. Si eliges un archivo equivocado, lo toma por una semana de Obsidian: «0 días · 2 advertencias» y un botón para guardarlo.
- **Evidencia.** Instalación limpia. La app ya trae ejemplos en `assets/examples`, pero ninguna pantalla los usa. El caso del archivo equivocado sale de `exchange/ImportKind.kt`.
- **Propuesta.** Un botón «Probar con un ejemplo» y tres líneas sobre cómo pedir tu plan. Si el archivo no trae ningún día, decir «No reconozco este archivo» y no dejar guardarlo.
- **Esfuerzo:** pequeño. **Prioridad:** media.

#### 15. La app todavía se presenta como un prototipo

- **Qué pasa.** Se llama «Workout Notification PoC» en el menú del teléfono, en la notificación y en los permisos. Si niegas las notificaciones, lees «el registro en la Activity sigue disponible» y «para probar el modo A». Esos dos avisos empujan «Completar» fuera de la pantalla. Hay además un «mantener el demo en segundo plano».
- **Evidencia.** `app/src/main/AndroidManifest.xml:10`, `presentation/WorkoutScreen.kt:73` y `:142`, `overlay/WorkoutOverlayService.kt:44`.
- **Propuesta.** Nombre «Auto-Gym» en todas partes y un solo aviso: «Sin notificaciones no verás el descanso fuera de la app. Activar». **No cambies el identificador interno** (`com.example.workoutpoc`): Android lo tomaría como otra app y quien la usa empezaría sin datos.
- **Esfuerzo:** pequeño. **Prioridad:** media.

#### 16. Los botones ±15 s a veces no hacen nada, o hacen lo contrario

- **Qué pasa.** El descanso solo se ajusta entre 45 y 120 s, como acordaste. Pero en 120 s, «+15 s» no hace nada y no lo explica. En un programa importado con 180 s, «+15 s» **baja** el descanso a 120.
- **Evidencia.** El primer caso, en el emulador. El segundo, con una prueba desechable: 180 y 240 pasan a 120, y con «−15 s», 30 sube a 45 (`domain/WorkoutReducer.kt:329`).
- **Propuesta.** Desactivar el botón al llegar al límite y no mover nunca el descanso en sentido contrario. **Decide tú** si 120 s sigue siendo el máximo: en series pesadas puede quedarse corto.
- **Esfuerzo:** pequeño. **Prioridad:** media.

#### 17. El peso de la serie en curso solo cambia de 2,5 en 2,5

- **Qué pasa.** Pasar de 60 a 80 kg son ocho toques. No se puede escribir el número, ni en la app ni en el panel.
- **Evidencia.** `presentation/WorkoutControls.kt:23`. El paso sale de `planning/SessionPlanConversion.kt:62`.
- **Propuesta.** Tocar el número en la app y escribirlo. En el panel y la notificación, dejar los botones como están.
- **Esfuerzo:** pequeño. **Prioridad:** media.

#### 18. Los comentarios para el agente se envían siempre y no se pueden ver

- **Qué pasa.** Guardas «me molesta el hombro» y ya no puedes leerlo, corregirlo ni quitarlo. El agente lo recibe en todas las semanas siguientes, aunque ya no te duela. Si giras el teléfono mientras escribes, se borra.
- **Evidencia.** Ninguna pantalla lista los comentarios guardados. La función para darlos por resueltos existe, pero nadie la llama (`data/SessionCommentRepository.kt:52`). Lo del giro lo vi en el emulador.
- **Propuesta.** En Agente, una lista «Lo que el agente tiene en cuenta» con editar y «Ya no aplica». Conservar el borrador.
- **Esfuerzo:** mediano. **Prioridad:** media.

#### 19. La entrega a testers depende de pruebas incompletas

- **Qué pasa.** Cada cambio en `main` llega a los testers como versión de desarrollo. No se construye ni se entrega la app del reloj, y las pruebas en dispositivo no se corren. Con esa versión, alguien con tu teléfono desbloqueado, un cable y la depuración USB activada puede copiar los datos de la app.
- **Evidencia.** `.github/workflows/firebase-distribution.yml:99` solo construye `:app:assembleDebug`. `app/build.gradle.kts` no define una versión final. El issue 56 sigue abierto por una prueba de dispositivo que falla a veces.
- **Propuesta.** Correr en cada cambio unas pocas pruebas de dispositivo: registrar, cerrar a la fuerza y restaurar. Entregar juntos teléfono y reloj. Preparar una versión final **con la misma firma**, para no perder datos al actualizar.
- **Esfuerzo:** mediano. **Prioridad:** media.

### Prioridad baja

| Detalle | Dónde | Arreglo |
| --- | --- | --- |
| Con letra al 200 % se parten palabras («Compl/etado», «Progres/o») y se cortan las repeticiones en la notificación | Hoy, barra inferior, notificación | Días en dos filas y texto adaptable |
| En una pantalla de 360 × 640, «Completar serie» queda a medias | Sesión | Botón fijo abajo |
| «Trabajo 2/4» cuenta también las aproximaciones | Sesión y descanso | Contar solo las de trabajo |
| «Iniciar espera» no dice de qué | Sesión | «Máquina ocupada» |
| Con una sola propuesta pendiente hay que pasar por la lista | Hoy → propuestas | Abrirla directo |
| «Volver a Programas» y «Cerrar sesión» no dicen lo que hacen | Lector de pantalla y sesión sin empezar | «Volver a Plan» y «Descartar» |
| En Cuerpo, cualquier cambio dibuja una línea de esquina a esquina: «Masa libre de grasa · sin cambio» sale cayendo | Progreso → Cuerpo (`body/BodyScreen.kt:203`) | Línea plana si el cambio redondea a cero, y una escala mínima |
| Al importar un plan ves «Revisar intercambio», «PlanOutline» y el JSON completo | Plan → Importar | Mostrar nombre, semanas y objetivo, como con un programa |
| Un programa importado sin plan no se puede borrar | Plan | Mismo botón que ya tienen los planes |
| Un año de historial suma cerca de medio segundo al abrir (3,1 s contra 2,2–2,9 s, en emulador) | Inicio | Medir en un teléfono real antes de tocar nada |
| Generar exige dejar la app abierta de 1 a 3 minutos; si Android la cierra, la respuesta ya pagada se pierde (solo visto en el código) | Generar semana | Seguir en segundo plano y avisar al terminar |

## 3. Ideas nuevas

No son fallos. Cada una nace de algo que vi en el recorrido.

1. **Resumen al cerrar la semana.** «3 de 4 días, subiste en 5 ejercicios, bajaste en 1». Hoy, al terminar la semana, solo aparece «Semana 2 sin planificar».
2. **Copia fuera del teléfono.** Elegir una carpeta, por ejemplo la de tu nube, para el respaldo automático. Hoy la copia automática vive en el mismo teléfono: si lo pierdes, pierdes todo lo que no hayas exportado a mano.
3. **Cambiar de ejercicio en plena sesión.** Si la máquina está ocupada, solo puedes esperar, posponer u omitir. Falta «Hoy hago este otro», con el cambio visible para el agente.
4. **Retoques a mano de tu semana.** Cambiar series, pesos o un ejercicio sin pasar por el agente ni por un archivo. Hoy no se puede crear ni ajustar un plan dentro de la app.
5. **Última vez, a la vista.** Mostrar en cada serie «La última vez: 60 kg × 9». La app ya guarda el dato, pero hay que salir a Progreso para verlo.

## 4. Orden sugerido

Cada paso es un PR que se puede revisar solo.

| Paso | Qué incluye | Puntos | Esfuerzo |
| ---: | --- | --- | --- |
| 1 | Medir el contexto compacto, en la app y en `mcp/` | 1 | Pequeño |
| 2 | Unidad corregida en Progreso, CSV y agente, y catálogo lleno desde el principio | 2, parte del 13 | Pequeño |
| 3 | Aviso en silencio, límites de ±15 s y recuperar la notificación | 3, 11, 16 | Mediano |
| 4 | Respaldo antes de borrar, y copias ordenadas | 5 | Mediano |
| 5 | Pantalla de rescate | 4 | Mediano |
| 6 | Confirmar al terminar y repeticiones en el resumen | 6, 7 | Pequeño |
| 7 | Nombre Auto-Gym y textos de prototipo | 15 | Pequeño |
| 8 | Sesiones, preguntas de Hoy y semana regenerada | 10, 12, 13 | Mediano |
| 9 | Progreso y Adherencia | 8, 9 | Mediano |
| 10 | Primer uso con ejemplo y archivos equivocados | 14 | Pequeño |
| 11 | Peso escrito y comentarios visibles | 17, 18 | Mediano |
| 12 | Historial resumido para el agente | 1 | Mediano |
| 13 | Entrega y pruebas | 19 | Mediano |

## 5. Qué revisé y qué no

| Parte | Cómo | Resultado |
| --- | --- | --- |
| Hoy | Emulador: vacía, con 1 a 4 días, semana cerrada, semana terminada y un año | Puntos 6, 12 y 13 |
| Cerrar y repetir semana, con **Deshacer** en repetir | Emulador | Bien |
| Plan, semana y planes de 12 semanas | Emulador. No borré un plan entero | Punto 14 |
| Sesión en la app | Emulador: registrar, cambiar peso, omitir, posponer, espera, pausa, corregir, deshacer, terminar | Puntos 6, 7, 16 y 17 |
| Cardio | Emulador: con cronómetro, terminado antes, y sin cronómetro | Bien |
| Notificación y panel flotante | Emulador: abierta, panel, sin permiso, nombres largos, letra al 200 % | Puntos 3, 11 y 15 |
| Pantalla de bloqueo | Solo código y pruebas del PR 95 | Sin recorrer |
| Progreso: Ejercicios, Sesiones, Adherencia, Cuerpo | Emulador, con 3 días y con 52 semanas. No guardé una medición | Puntos 2, 8, 9 y 10, y detalles |
| Editar y borrar una sesión pasada | Emulador, girando el teléfono a mitad | Punto 7 |
| Agente, preguntas y Ajustes | Emulador | Puntos 13 y 18 |
| Generar semana | Solo hasta el punto en que pide la clave. Nunca puse una | Punto 1 |
| Revisión de propuestas | Emulador: revisar, aprobar y reemplazar una semana. Pedir cambios necesita clave | Punto 12 |
| Importar y exportar | Emulador: programa, archivo equivocado, plan (solo revisión) y contexto. El CSV, con una prueba, sin pulsar el botón | Puntos 1, 2 y 14 |
| Respaldo y restauración | Emulador: revisión con datos sanos, archivo dañado y reinstalación | Puntos 4 y 5 |
| Migración de Obsidian y estancamiento | Solo código | Sin recorrer |
| App del reloj | Compila; código leído. No hay emulador de reloj | Sin recorrer |
| Letra 130 % y 200 %, tema oscuro, pantalla pequeña, horizontal, giro | Emulador, en Hoy, sesión, notificación y panel | Detalles |
| Lector de pantalla | Revisé etiquetas y tamaños en la estructura de la pantalla. No lo escuché con TalkBack | Detalles |
| Cierre forzado y ahorro de batería | Emulador | Puntos 3 y 11 |
| Rendimiento con un año | Emulador: 52 semanas, 27 series por semana. No es una medida de teléfono real | Detalles |

**Lo que falta por comprobar:** un teléfono físico (vibración en silencio y con la pantalla apagada), el reloj, una generación real con clave, una generación sin red o cortada a la mitad, y TalkBack en uso. Tampoco volví a correr todas las pruebas automáticas: esta entrega no cambia código.
