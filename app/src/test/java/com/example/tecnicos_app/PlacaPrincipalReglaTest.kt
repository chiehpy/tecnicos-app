package com.example.tecnicos_app

import com.enofir.tecnicos_app.core.PlacaPrincipal
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Validación de la serie de la placa principal (15-12-2026). */
class PlacaPrincipalReglaTest {
    @Test
    fun aceptaSeriesDePlaca() {
        listOf("321082097B253300080474", "pcb-prueba-rec1", "NCB901503884", " 321082097b2533 ")
            .forEach { assertTrue(it, PlacaPrincipal.serieValida(it)) }
    }

    @Test
    fun rechazaOtrosQr() {
        listOf(
            "WIFI:T:WPA;S:RED;P:CLAVE;;", "https://enofir.com", "", "ABC", "SERIE CON ESPACIOS", null,
            "X".repeat(41),
        ).forEach { assertFalse(it.toString(), PlacaPrincipal.serieValida(it)) }
    }
}
