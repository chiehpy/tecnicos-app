package com.enofir.tecnicos_app.core

/**
 * Terminal que vuelve de un rechazo de QA (21-12-2026): al cerrar Reparación se le pregunta al técnico si la
 * abrió. Si la abrió, el MDW/Salesforce ponen firmware, llave y apps en no OK y tiene que pasar de nuevo por
 * Programador y Verificar Apps antes de QA. Una terminal que no se abre no se escanea: si el técnico ya cargó la
 * serie de la placa con ESCANEAR PLACA, se da por abierta y no se pregunta.
 */
object ReaperturaTerminal {

    enum class Decision {
        /** La terminal nunca fue rechazada por QA: no se pregunta ni se manda nada. */
        NO_APLICA,

        /** Rechazada y sin placa escaneada: preguntar «¿Abriste la terminal?». */
        PREGUNTAR,

        /** Rechazada y con placa escaneada: ya se sabe que se abrió. */
        ABRIO,
    }

    fun decidir(qaRejectCount: Int?, seriePlacaCargada: Boolean): Decision = when {
        (qaRejectCount ?: 0) <= 0 -> Decision.NO_APLICA
        seriePlacaCargada -> Decision.ABRIO
        else -> Decision.PREGUNTAR
    }
}
