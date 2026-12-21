package com.example.tecnicos_app

import com.enofir.tecnicos_app.core.ReaperturaTerminal
import com.enofir.tecnicos_app.core.ReaperturaTerminal.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaperturaTerminalTest {

    @Test fun sinRechazoDeQaNoSePregunta() {
        assertEquals(Decision.NO_APLICA, ReaperturaTerminal.decidir(null, false))
        assertEquals(Decision.NO_APLICA, ReaperturaTerminal.decidir(0, false))
        assertEquals(Decision.NO_APLICA, ReaperturaTerminal.decidir(0, true))
    }

    @Test fun rechazadaSinPlacaSePregunta() {
        assertEquals(Decision.PREGUNTAR, ReaperturaTerminal.decidir(1, false))
        assertEquals(Decision.PREGUNTAR, ReaperturaTerminal.decidir(3, false))
    }

    @Test fun rechazadaConPlacaEscaneadaSeDaPorAbierta() {
        assertEquals(Decision.ABRIO, ReaperturaTerminal.decidir(1, true))
    }
}
