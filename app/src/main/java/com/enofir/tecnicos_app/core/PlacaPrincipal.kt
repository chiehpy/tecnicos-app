package com.enofir.tecnicos_app.core

import java.text.Normalizer

/**
 * Serie de la placa principal (dueño, 15-12-2026): sólo se carga si la terminal se abrió.
 * Casi todo repuesto implica abrirla (impresora, display, carcasas, placa IO, gomas tamper (Conductive Foam)...).
 * NO la abren sólo los externos: tapa de impresora, tapa de batería, batería, rodillo, siliconas de apoyo (almohadilla, goma superior e inferior),
 * lente de cámara (visor) y el film. Si alguno de los elegidos la abre, la app no pregunta
 * «¿Se abrió la terminal?»: pide la serie directo.
 */
object PlacaPrincipal {
    private val NO_ABREN = listOf(
        "tapa impresora", "tapa de impresora", "bateria",
        "rodillo", "almohadilla", "silicona", "goma superior", "goma inferior", "lente de camara", "visor", "film",
    )

    private fun norm(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
            .lowercase().replace(" - usado", "").trim()

    /** El repuesto, por su nombre, implica abrir la terminal. */
    fun abre(nombre: String): Boolean {
        val n = norm(nombre)
        return n.isNotEmpty() && NO_ABREN.none { n.contains(it) }
    }

    /** Alguno de los repuestos elegidos implica abrir la terminal. */
    fun abreLaTerminal(nombres: List<String>): Boolean = nombres.any(::abre)
}
