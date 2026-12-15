package com.enofir.tecnicos_app.core

/**
 * Serie de la placa principal (15-12-2026). Se escanea con el botón ESCANEAR PLACA mientras la terminal
 * está abierta: voluntaria en Reparación, obligatoria en Recovery. Viaja con el cierre (mainBoardSerial).
 */
object PlacaPrincipal {
    // Sólo letras, números y guiones (la serie real es como 321082097B253300080474). Rechaza otros QR,
    // como el del WiFi ("WIFI:T:WPA;S:...") o una URL, que el 15-12 quedó grabado como serie.
    private val SERIE = Regex("^[A-Z0-9-]{6,40}$")

    fun serieValida(serie: String?): Boolean = serie != null && SERIE.matches(serie.trim().uppercase())
}
