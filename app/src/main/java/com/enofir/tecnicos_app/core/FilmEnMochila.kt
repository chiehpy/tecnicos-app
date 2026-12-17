package com.enofir.tecnicos_app.core

/**
 * Rol Film (17-12-2026): quien pega el film tiene que ver cuántos le quedan en SU mochila.
 * El film sale de la mochila del técnico que completa el paso; sin mochila activa no se descuenta
 * de ninguna y, con la mochila activa y sin film, Salesforce rechaza el paso.
 */
object FilmEnMochila {
    /** Id de Repuesto__c «Film pantalla» AR, a 15 caracteres (misma clave que el saldo de la mochila). */
    const val FILM_ID = "a03Vr00000lGEGz"

    /**
     * @param consultada false si la consulta al MDW falló (no se sabe el saldo).
     * @param saldo saldo por repuesto de la mochila activa, o null si el técnico no tiene mochila activa.
     */
    fun texto(consultada: Boolean, saldo: Map<String, Int>?): String = when {
        !consultada -> "Cantidad de films: no se pudo consultar"
        saldo == null -> "Cantidad de films: sin mochila activa"
        else -> "Cantidad de films: ${saldo[FILM_ID] ?: 0}"
    }
}
