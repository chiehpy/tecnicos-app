package com.example.tecnicos_app

import com.enofir.tecnicos_app.core.FilmEnMochila
import org.junit.Assert.assertEquals
import org.junit.Test

class FilmEnMochilaTest {
    private val film = FilmEnMochila.FILM_ID

    @Test fun muestraLaCantidadDeFilmsDeSuMochila() {
        assertEquals("Cantidad de films: 118", FilmEnMochila.texto(true, mapOf(film to 118, "otro" to 5)))
        assertEquals("Cantidad de films: 1", FilmEnMochila.texto(true, mapOf(film to 1)))
    }

    @Test fun sinFilmEnLaMochilaDiceCero() {
        assertEquals("Cantidad de films: 0", FilmEnMochila.texto(true, mapOf("otro" to 5)))
        assertEquals("Cantidad de films: 0", FilmEnMochila.texto(true, mapOf(film to 0)))
    }

    @Test fun mochilaInactivaOConsultaFallida() {
        assertEquals("Cantidad de films: sin mochila activa", FilmEnMochila.texto(true, null))
        assertEquals("Cantidad de films: no se pudo consultar", FilmEnMochila.texto(false, null))
    }
}
