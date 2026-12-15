package com.example.tecnicos_app

import com.enofir.tecnicos_app.core.PlacaPrincipal
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Repuestos que implican abrir la terminal (dueño, 15-12-2026). */
class PlacaPrincipalReglaTest {
    @Test
    fun abrenLaTerminal() {
        listOf(
            "Impresora", "Display", "Carcasa frontal + Display (amarilla)", "Carcasa posterior (blanca)",
            "Placa IO", "Conductive Foam", "Flex BEyF", "Pila", "Camara posterior",
        ).forEach { assertTrue(it, PlacaPrincipal.abre(it)) }
    }

    @Test
    fun noAbrenLaTerminal() {
        listOf(
            "Tapa impresora (amarilla)", "Tapa bateria (blanca)", "Tapa de batería", "Rodillo",
            "Almohadilla de apoyo", "Goma superior", "Goma inferior", "Lente de camara (MP)", "Film pantalla", "Rodillo - USADO", "Bateria",
        ).forEach { assertFalse(it, PlacaPrincipal.abre(it)) }
    }

    @Test
    fun alcanzaConUnoQueAbra() {
        assertTrue(PlacaPrincipal.abreLaTerminal(listOf("Rodillo", "Display")))
        assertFalse(PlacaPrincipal.abreLaTerminal(listOf("Rodillo", "Tapa impresora (amarilla)")))
        assertFalse(PlacaPrincipal.abreLaTerminal(emptyList()))
    }
}
