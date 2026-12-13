# Modo viaje en Room Lab

En **Ajustes → Reproducción → Modo viaje**, activa **Precarga automática** y elige entre 15, 30, 60, 90 o 120 minutos. El valor inicial es 30. Para prepararla en casa, deja desactivada la opción **Solo al usar Android Auto** y reproduce una lista con suficiente duración. La precarga se pausa cuando se detiene la reproducción.

El teléfono que reproduce mantiene la reserva. Los cambios de orden en la cola, incluidos los de invitados, modifican la prioridad del próximo audio. La cifra en Ajustes y en la cabecera de la plantilla de Android Auto incluye lo que resta de la canción actual y audio completo de la cola. Puede superar el objetivo si ya había descargas. Una duración desconocida interrumpe el recuento. Al perder cobertura, con el salto activado, el contador puede incluir pistas completas después de un hueco.

La sección **Modo viaje** queda al final de Reproducción, después de Crossfade. **Objetivo de reserva** muestra la duración elegida. Bajo **Precarga automática** se muestran minutos y segundos de audio completo y una barra de progreso durante la reproducción local. Con un receptor remoto, cambia la salida al teléfono para preparar la reserva.

## Límites de la prueba

- Por defecto, la precarga adicional requiere Wi-Fi sin medición. La autorización para datos móviles solo afecta a la reserva. La reproducción normal mantiene su configuración.
- La sesión de precarga tiene un presupuesto aproximado de 500 MiB de escritura y se detiene si quedan menos de 256 MiB libres. Al desactivar el modo, salir de la sesión exclusiva del coche o reiniciar el servicio se reinicia el presupuesto.
- El audio queda en la caché normal y puede eliminarse por falta de espacio o al limpiar la caché. Para conservar una canción usa la descarga permanente.
- Se inspeccionan hasta 120 posiciones desde el tema actual. Si el reproductor espera ocho segundos sin red validada, puede ir a la siguiente canción local de esa ventana. Al agotarse las opciones espera la red. No cambia a otra lista de la biblioteca.
- Los directos y fuentes HLS quedan fuera de la precarga. Cast, DLNA y el control de un reproductor enlazado quedan fuera de esta prueba.
- La opción exclusiva del coche usa la sesión de plantillas de Android Auto. No se activa por una conexión Bluetooth convencional.
- Esta rama conserva las salas existentes. La reserva de audio no mantiene conectados a los invitados cuando cae Internet.

## Prueba de cobertura con el vehículo detenido

1. Con Wi-Fi, usa una cola de más de 30 minutos que combine descargas y canciones en streaming. Selecciona una reserva de 15 minutos. Comprueba que el contador sube y que las descargas existentes no aparecen duplicadas.
2. Añade una canción al principio de la cola y observa cómo cambia el tiempo disponible. Espera a que la reserva esté lista.
3. Sin cambiar el enlace con el coche, quita el acceso a Internet. En Android Auto inalámbrico, apagar el Wi-Fi del teléfono también puede cortar la proyección. Para aislar el ensayo usa USB o corta Internet en el punto de acceso.
4. Verifica la reproducción más allá de un cambio de pista. Con un hueco seguido de una descarga, comprueba el salto tras ocho segundos de espera. Repite con el salto apagado.
5. Recupera la conexión permitida y comprueba que vuelve a llenarse la reserva sin repetir la cola. Verifica también la pausa, la pantalla bloqueada y la desconexión del coche con el modo exclusivo activo.
