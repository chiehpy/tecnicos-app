package com.example.tecnicos_app

import com.enofir.tecnicos_app.model.TerminalEventRequest
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Serie de la placa principal (15-12-2026): viaja como mainBoardSerial sólo si el técnico la cargó. */
class PlacaPrincipalTest {
    @Test
    fun viajaComoMainBoardSerial() {
        val json = Gson().toJson(TerminalEventRequest(action = "COMPLETE", serial = "S1", role = "Reparación", mainBoardSerial = "PCB-1"))
        assertEquals("PCB-1", Gson().fromJson(json, Map::class.java)["mainBoardSerial"])
    }

    @Test
    fun sinPlacaNoViaja() {
        val json = Gson().toJson(TerminalEventRequest(action = "COMPLETE", serial = "S1", role = "Reparación"))
        assertFalse(json.contains("mainBoardSerial"))
    }
}
