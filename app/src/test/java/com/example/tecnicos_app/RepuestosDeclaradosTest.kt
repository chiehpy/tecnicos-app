package com.example.tecnicos_app

import com.enofir.tecnicos_app.core.RepuestosDeclarados
import com.enofir.tecnicos_app.core.RepuestosDeclarados.Declarado
import com.enofir.tecnicos_app.core.RepuestosDeclarados.Efecto
import com.enofir.tecnicos_app.core.RepuestosDeclarados.Renglon
import com.enofir.tecnicos_app.model.RecoveredPartItem
import com.enofir.tecnicos_app.model.TerminalLookupCs
import com.google.gson.Gson
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class RepuestosDeclaradosTest {

    // Ids de 18 en el lookup, de 15 o 18 en el catálogo: se cruzan por los primeros 15.
    private val DISPLAY = "a03Vr00000lGEHkIAO"
    private val BATERIA = "a03Vr00000lGEHlIAO"
    private val FLEX = "a03Vr00000lGEHmIAO"
    private val DESCONOCIDO = "a03Vr00000ZZZZZIAO"

    private val catalogo = listOf(
        RecoveredPartItem("P-DISP", "Display", sfId = DISPLAY.take(15), stock = 7),
        RecoveredPartItem("P-BAT", "Bateria", sfId = BATERIA, stock = 3),
        RecoveredPartItem("P-FLEXU", "Flex BEyF", sfId = FLEX, stock = 0),
    )

    private fun filas(vararg d: Declarado) = RepuestosDeclarados.agrupar(d.toList(), catalogo)

    // ---------- parseo ----------

    @Test fun parse_ausente_null_o_mal_formado_es_vacio() {
        assertTrue(RepuestosDeclarados.parse(null).isEmpty())
        assertTrue(RepuestosDeclarados.parse(JsonParser.parseString("null")).isEmpty())
        assertTrue(RepuestosDeclarados.parse(JsonParser.parseString("{}")).isEmpty())
        assertTrue(RepuestosDeclarados.parse(JsonParser.parseString("\"x\"")).isEmpty())
        assertTrue(RepuestosDeclarados.parse(JsonParser.parseString("[]")).isEmpty())
    }

    @Test fun fuera_del_catalogo_muestra_el_nombre_de_salesforce_no_el_id() {
        // 26-11-2026: el film (fuera del catálogo de Reparación) salía como «Repuesto a03...».
        val json = """[{"sfId":"$DESCONOCIDO","qty":1,"tecnico":"Bruno Hoquigaray","name":"Film pantalla"},
                       {"sfId":"$DISPLAY","qty":1,"tecnico":"Pablo Scarone","name":"Nombre largo SF"}]"""
        val f = RepuestosDeclarados.agrupar(RepuestosDeclarados.parse(JsonParser.parseString(json)), catalogo)
        assertEquals("Film pantalla", f[0].nombre)
        assertEquals("Display", f[1].nombre)   // si está en el catálogo, manda el nombre de la app
        // MDW viejo, sin name: sigue el Id como antes
        assertEquals("Repuesto $DESCONOCIDO", filas(Declarado(DESCONOCIDO, 1, null))[0].nombre)
    }

    @Test fun parse_tolerante_por_elemento() {
        val json = """[
            {"sfId":"$DISPLAY","qty":1,"tecnico":"Pablo Scarone"},
            {"sfId":"$BATERIA","qty":2,"tecnico":null},
            {"sfId":"$FLEX"},
            {"qty":1},
            {"sfId":"  "},
            "basura",
            {"sfId":"$DISPLAY","qty":0,"tecnico":"  "}
        ]"""
        val r = RepuestosDeclarados.parse(JsonParser.parseString(json))
        assertEquals(
            listOf(
                Declarado(DISPLAY, 1, "Pablo Scarone"),
                Declarado(BATERIA, 2, null),
                Declarado(FLEX, 1, null),
                Declarado(DISPLAY, 1, null),
            ),
            r
        )
    }

    @Test fun gson_lookup_sin_declaredParts_no_rompe() {
        val cs = Gson().fromJson("""{"id":"500x","status":"Testeo"}""", TerminalLookupCs::class.java)
        assertEquals("500x", cs.id)
        assertNull(cs.declaredParts)
        assertTrue(RepuestosDeclarados.parse(cs.declaredParts).isEmpty())
    }

    @Test fun gson_lookup_con_declaredParts() {
        val cs = Gson().fromJson(
            """{"id":"500x","declaredParts":[{"sfId":"$DISPLAY","qty":1,"tecnico":"Pablo Scarone"}]}""",
            TerminalLookupCs::class.java
        )
        assertEquals(listOf(Declarado(DISPLAY, 1, "Pablo Scarone")), RepuestosDeclarados.parse(cs.declaredParts))
    }

    @Test fun gson_lookup_declaredParts_con_formato_inesperado_no_rompe() {
        val cs = Gson().fromJson("""{"id":"500x","declaredParts":"no es lista"}""", TerminalLookupCs::class.java)
        assertEquals("500x", cs.id)
        assertTrue(RepuestosDeclarados.parse(cs.declaredParts).isEmpty())
    }

    // ---------- agrupado ----------

    @Test fun agrupa_mismo_repuesto_sumando_cantidades_y_cruza_con_catalogo() {
        val f = filas(
            Declarado(DISPLAY, 1, "Pablo Scarone"),
            Declarado(BATERIA, 1, null),
            Declarado(DISPLAY, 1, "Pablo Scarone"),
        )
        assertEquals(2, f.size)
        assertEquals(DISPLAY, f[0].sfId)
        assertEquals(2, f[0].qty)
        assertEquals("Display", f[0].nombre)
        assertEquals("Pablo Scarone", f[0].tecnico)
        assertSame(catalogo[0], f[0].parte)
        assertEquals("Bateria", f[1].nombre)
    }

    @Test fun tecnico_null_o_vacio_dice_ya_declarado() {
        val f = filas(Declarado(BATERIA, 1, null), Declarado(DISPLAY, 1, "Pablo Scarone"))
        assertEquals("Ya declarado", RepuestosDeclarados.lineaTecnico(f[0]))
        assertEquals("Consumido por Pablo Scarone", RepuestosDeclarados.lineaTecnico(f[1]))
        val vacio = RepuestosDeclarados.Fila(BATERIA, 1, "  ", null)
        assertEquals("Ya declarado", RepuestosDeclarados.lineaTecnico(vacio))
    }

    @Test fun repuesto_fuera_del_catalogo_se_muestra_y_se_manda() {
        val f = filas(Declarado(DESCONOCIDO, 1, "Ana"))
        assertNull(f[0].parte)
        assertEquals("Repuesto $DESCONOCIDO", f[0].nombre)
        assertEquals(listOf(DESCONOCIDO), RepuestosDeclarados.armarEnvio(f, emptyList()))
    }

    // ---------- renglones y tildes ----------

    @Test fun sin_declarados_renglones_iguales_que_hoy() {
        val r = RepuestosDeclarados.renglones(emptyList(), listOf(2, 0, 1))
        assertEquals(listOf(Renglon.Ninguno, Renglon.Parte(2), Renglon.Parte(0), Renglon.Parte(1)), r)
        val sel = RepuestosDeclarados.seleccionInicial(r, false) { it == 0 }
        assertArrayEquals(booleanArrayOf(false, false, true, false), sel)
        assertEquals(emptyList<String>(), RepuestosDeclarados.armarEnvio(emptyList(), emptyList()))
        assertEquals(listOf("X"), RepuestosDeclarados.armarEnvio(emptyList(), listOf("X")))
        assertEquals(setOf(1, 3), RepuestosDeclarados.pretildarSinDeclarados(setOf(1, 3), catalogo, emptyList()))
    }

    @Test fun declarados_arriba_de_todo_y_tildados() {
        val f = filas(Declarado(DISPLAY, 1, "Pablo"), Declarado(BATERIA, 1, null))
        val r = RepuestosDeclarados.renglones(f, listOf(2, 0, 1))
        assertEquals(Renglon.Encabezado(RepuestosDeclarados.ENCABEZADO_DECLARADOS), r[0])
        assertEquals(Renglon.YaDeclarado(f[0]), r[1])
        assertEquals(Renglon.YaDeclarado(f[1]), r[2])
        assertTrue(r[3] is Renglon.Encabezado)
        assertEquals(Renglon.Ninguno, r[4])
        assertEquals(listOf(Renglon.Parte(2), Renglon.Parte(0), Renglon.Parte(1)), r.drop(5))

        val sel = RepuestosDeclarados.seleccionInicial(r, false) { false }
        assertTrue(sel[1]); assertTrue(sel[2])
        assertFalse(sel[0]); assertFalse(sel[3]); assertFalse(sel[4])
        // Aun con "Ninguno" elegido antes, los declarados arrancan tildados.
        val selNinguno = RepuestosDeclarados.seleccionInicial(r, true) { true }
        assertTrue(selNinguno[1]); assertTrue(selNinguno[2]); assertTrue(selNinguno[4])
        assertFalse(selNinguno[5])
    }

    @Test fun declarado_se_puede_destildar_para_revertirlo_y_volver_a_tildar() {
        val f = filas(Declarado(DISPLAY, 1, "Pablo"), Declarado(BATERIA, 1, null))
        val r = RepuestosDeclarados.renglones(f, listOf(0, 1, 2))
        val sel = RepuestosDeclarados.seleccionInicial(r, false) { false }
        val efecto = RepuestosDeclarados.tocar(r, sel, 1, checked = false) { 5 }
        assertEquals(Efecto.QUITA_DECLARADO, efecto)
        assertFalse(sel[1])
        assertEquals(listOf(f[1]), RepuestosDeclarados.declaradosConservados(r, sel))
        // Sólo se reenvía el que quedó: el destildado lo borra Salesforce.
        assertEquals(listOf(BATERIA), RepuestosDeclarados.armarEnvio(RepuestosDeclarados.declaradosConservados(r, sel), emptyList()))
        assertEquals(Efecto.OK, RepuestosDeclarados.tocar(r, sel, 1, checked = true) { 5 })
        assertTrue(sel[1])
        assertEquals(f, RepuestosDeclarados.declaradosConservados(r, sel))
    }

    @Test fun quitar_todos_los_declarados_con_ninguno_manda_lista_vacia() {
        val f = filas(Declarado(DISPLAY, 1, "Pablo"))
        val r = RepuestosDeclarados.renglones(f, listOf(0, 1, 2))
        val sel = RepuestosDeclarados.seleccionInicial(r, false) { false }
        RepuestosDeclarados.tocar(r, sel, 1, checked = false) { 5 }
        // Sin nada elegido todavía: no se puede confirmar.
        assertFalse(RepuestosDeclarados.hayAlgoElegido(r, sel))
        RepuestosDeclarados.tocar(r, sel, r.indexOf(Renglon.Ninguno), checked = true) { 5 }
        assertTrue(RepuestosDeclarados.hayAlgoElegido(r, sel))
        val conservados = RepuestosDeclarados.declaradosConservados(r, sel)
        assertTrue(conservados.isEmpty())
        assertEquals(emptyList<String>(), RepuestosDeclarados.armarEnvio(conservados, emptyList()))
    }

    // ---------- contador y sugeridos ----------

    @Test fun cantidad_a_aplicar_suma_unidades_de_declarados_tildados_y_partes_nuevas() {
        val f = filas(Declarado(DISPLAY, 1, "Pablo"), Declarado(DISPLAY, 1, "Pablo"), Declarado(BATERIA, 1, null))
        val r = RepuestosDeclarados.renglones(f, listOf(0, 1, 2))
        val sel = RepuestosDeclarados.seleccionInicial(r, false) { false }
        assertEquals(3, RepuestosDeclarados.cantidadAAplicar(r, sel))      // Display x2 + Bateria
        RepuestosDeclarados.tocar(r, sel, r.indexOf(Renglon.Parte(2)), true) { 5 }
        assertEquals(4, RepuestosDeclarados.cantidadAAplicar(r, sel))
        RepuestosDeclarados.tocar(r, sel, 1, checked = false) { 5 }        // quita Display x2
        assertEquals(2, RepuestosDeclarados.cantidadAAplicar(r, sel))
    }

    @Test fun textos_del_contador() {
        assertEquals("No vas a aplicar ningún repuesto", RepuestosDeclarados.textoCantidad(0))
        assertEquals("Vas a aplicar 1 repuesto", RepuestosDeclarados.textoCantidad(1))
        assertEquals("Vas a aplicar 5 repuestos", RepuestosDeclarados.textoCantidad(5))
    }

    @Test fun sugeridos_van_bajo_su_encabezado_y_sin_sugeridos_no_hay_encabezados() {
        val r = RepuestosDeclarados.renglones(emptyList(), listOf(2, 0, 1), sugeridas = setOf(2))
        assertEquals(
            listOf(
                Renglon.Ninguno,
                Renglon.Encabezado(RepuestosDeclarados.ENCABEZADO_SUGERIDOS), Renglon.Parte(2),
                Renglon.Encabezado(RepuestosDeclarados.ENCABEZADO_OTROS), Renglon.Parte(0), Renglon.Parte(1),
            ),
            r
        )
        // Un encabezado no cuenta ni se tilda.
        val sel = RepuestosDeclarados.seleccionInicial(r, false) { false }
        assertEquals(0, RepuestosDeclarados.cantidadAAplicar(r, sel))
    }

    @Test fun ninguno_no_quita_los_declarados() {
        val f = filas(Declarado(DISPLAY, 1, "Pablo"))
        val r = RepuestosDeclarados.renglones(f, listOf(0, 1, 2))
        val sel = RepuestosDeclarados.seleccionInicial(r, false) { it == 1 }
        val posNinguno = r.indexOf(Renglon.Ninguno)
        val posBateria = r.indexOf(Renglon.Parte(1))
        assertTrue(sel[posBateria])
        RepuestosDeclarados.tocar(r, sel, posNinguno, checked = true) { 5 }
        assertTrue(sel[posNinguno])
        assertTrue(sel[1])                // el declarado sigue
        assertFalse(sel[posBateria])      // lo nuevo se limpia
        assertTrue(RepuestosDeclarados.ningunoElegido(r, sel))
        assertTrue(RepuestosDeclarados.partesTildadas(r, sel).isEmpty())
        // Tildar algo nuevo destilda Ninguno.
        RepuestosDeclarados.tocar(r, sel, posBateria, checked = true) { 5 }
        assertFalse(sel[posNinguno])
        assertTrue(sel[posBateria])
    }

    @Test fun declarado_no_se_bloquea_por_saldo_cero_pero_lo_nuevo_si() {
        // FLEX: saldo 0 en la mochila del técnico actual.
        val f = filas(Declarado(FLEX, 1, "Pablo"))
        val r = RepuestosDeclarados.renglones(f, listOf(0, 1, 2))
        val saldo: (Int) -> Int? = { origIdx -> if (origIdx == 2) 0 else 5 }
        val sel = RepuestosDeclarados.seleccionInicial(r, false) { false }
        assertTrue(sel[1])
        // Volver a tildar un declarado (sin saldo) no se bloquea.
        RepuestosDeclarados.tocar(r, sel, 1, checked = true, saldoDe = saldo)
        assertTrue(sel[1])
        // Otra unidad del mismo repuesto sin saldo: bloqueada como hoy.
        val posFlexNuevo = r.indexOf(Renglon.Parte(2))
        assertEquals(Efecto.BLOQUEADO_SIN_SALDO, RepuestosDeclarados.tocar(r, sel, posFlexNuevo, true, saldo))
        assertFalse(sel[posFlexNuevo])
        // Se puede confirmar sólo con lo declarado y se manda.
        assertTrue(RepuestosDeclarados.hayAlgoElegido(r, sel))
        assertEquals(listOf(FLEX), RepuestosDeclarados.armarEnvio(f, emptyList()))
    }

    @Test fun encabezado_no_se_tilda() {
        val f = filas(Declarado(DISPLAY, 1, null))
        val r = RepuestosDeclarados.renglones(f, listOf(0))
        val sel = RepuestosDeclarados.seleccionInicial(r, false) { false }
        RepuestosDeclarados.tocar(r, sel, 0, checked = true) { 5 }
        assertFalse(sel[0])
    }

    @Test fun sin_declarados_y_sin_nada_tildado_no_se_puede_confirmar() {
        val r = RepuestosDeclarados.renglones(emptyList(), listOf(0, 1))
        val sel = RepuestosDeclarados.seleccionInicial(r, false) { false }
        assertFalse(RepuestosDeclarados.hayAlgoElegido(r, sel))
    }

    // ---------- envío ----------

    @Test fun envio_declarados_por_unidad_mas_nuevos() {
        val f = filas(
            Declarado(DISPLAY, 1, "Pablo"),
            Declarado(DISPLAY, 1, "Pablo"),
            Declarado(BATERIA, 2, null),
        )
        // Display: id del catálogo (el mismo que la app manda hoy); Bateria x2; + nuevo Flex
        // + otra unidad de Display tildada abajo.
        val envio = RepuestosDeclarados.armarEnvio(f, listOf(FLEX, DISPLAY.take(15)))
        assertEquals(
            listOf(DISPLAY.take(15), DISPLAY.take(15), BATERIA, BATERIA, FLEX, DISPLAY.take(15)),
            envio
        )
    }

    // ---------- repetidos (caso 00041343, 16-12-2026) ----------

    private val POST_USADA = "a03Vr00000lGEHkIAO"
    private val POST_NUEVA = "a03Vr00000lGEZZIAO"
    private val catalogoVariantes = listOf(
        RecoveredPartItem("111018119U", "Carcasa posterior Amarilla - MP - USADO(Bottom Case Y)", sfId = POST_USADA, stock = 3),
        RecoveredPartItem("111018119", "Carcasa posterior (amarilla)", sfId = POST_NUEVA, stock = 3),
        RecoveredPartItem("112020225", "KEY-FPC MP", sfId = FLEX, stock = 3),
    )

    @Test fun nombre_base_ignora_color_marca_usado_y_parentesis() {
        assertEquals("carcasa posterior", RepuestosDeclarados.nombreBase("Carcasa posterior Amarilla - MP - USADO(Bottom Case Y)"))
        assertEquals("carcasa posterior", RepuestosDeclarados.nombreBase("Carcasa posterior (amarilla)"))
        assertEquals("placa io", RepuestosDeclarados.nombreBase("Placa IO (IO Board) N950 - MP"))
        assertNotEquals(RepuestosDeclarados.nombreBase("Almohadilla de apoyo superior"), RepuestosDeclarados.nombreBase("Almohadilla de apoyo inferior"))
    }

    @Test fun pretildado_no_suma_la_misma_pieza_con_otra_ficha() {
        // Declarada la USADA; el pretildado por falla elegía la NUEVA (otro Id): se sumaba dos veces.
        val f = RepuestosDeclarados.agrupar(listOf(Declarado(POST_USADA, 1, "Pablo")), catalogoVariantes)
        assertTrue(RepuestosDeclarados.yaDeclarada(catalogoVariantes[0], f))   // mismo Id
        assertTrue(RepuestosDeclarados.yaDeclarada(catalogoVariantes[1], f))   // misma pieza, otra ficha
        assertFalse(RepuestosDeclarados.yaDeclarada(catalogoVariantes[2], f))  // otra pieza
        assertEquals(setOf(2), RepuestosDeclarados.pretildarSinDeclarados(setOf(0, 1, 2), catalogoVariantes, f))
    }

    @Test fun lo_ya_puesto_no_se_ofrece_abajo_con_ninguna_ficha() {
        // Declarada la USADA: la USADA (mismo Id) y la NUEVA (mismo nombre) salen de la lista; el resto queda.
        val f = RepuestosDeclarados.agrupar(listOf(Declarado(POST_USADA, 1, "Pablo")), catalogoVariantes)
        assertEquals(setOf(0, 1), RepuestosDeclarados.indicesOcultos(catalogoVariantes, f))
        val orden = listOf(0, 1, 2).filter { it !in RepuestosDeclarados.indicesOcultos(catalogoVariantes, f) }
        val r = RepuestosDeclarados.renglones(f, orden, setOf(2))
        assertTrue(r.none { it is Renglon.Parte && it.origIdx in setOf(0, 1) })
        assertTrue(r.any { it == Renglon.Parte(2) })
        // Sin declarados no se oculta nada.
        assertTrue(RepuestosDeclarados.indicesOcultos(catalogoVariantes, emptyList()).isEmpty())
    }

    @Test fun repetidos_se_detectan_y_se_quitan_pero_los_declarados_quedan() {
        val f = RepuestosDeclarados.agrupar(listOf(Declarado(POST_USADA, 1, "Pablo")), catalogoVariantes)
        val r = RepuestosDeclarados.renglones(f, listOf(0, 1, 2))
        val sel = RepuestosDeclarados.seleccionInicial(r, false) { false }
        RepuestosDeclarados.tocar(r, sel, r.indexOf(Renglon.Parte(1)), true) { 5 }   // otra ficha de la misma pieza
        RepuestosDeclarados.tocar(r, sel, r.indexOf(Renglon.Parte(2)), true) { 5 }   // pieza distinta
        val conservados = RepuestosDeclarados.declaradosConservados(r, sel)
        assertEquals(listOf(1), RepuestosDeclarados.repetidos(r, sel, catalogoVariantes, conservados))
        RepuestosDeclarados.quitarRepetidos(r, sel, catalogoVariantes, conservados)
        assertEquals(setOf(2), RepuestosDeclarados.partesTildadas(r, sel))
        assertEquals(f, RepuestosDeclarados.declaradosConservados(r, sel))
        assertTrue(RepuestosDeclarados.repetidos(r, sel, catalogoVariantes, conservados).isEmpty())
    }

    @Test fun si_quito_el_declarado_su_pieza_ya_no_cuenta_como_repetida() {
        val f = RepuestosDeclarados.agrupar(listOf(Declarado(POST_USADA, 1, "Pablo")), catalogoVariantes)
        val r = RepuestosDeclarados.renglones(f, listOf(0, 1, 2))
        val sel = RepuestosDeclarados.seleccionInicial(r, false) { false }
        RepuestosDeclarados.tocar(r, sel, 1, checked = false) { 5 }                    // revierte la usada
        RepuestosDeclarados.tocar(r, sel, r.indexOf(Renglon.Parte(1)), true) { 5 }     // y pone la nueva
        assertTrue(RepuestosDeclarados.repetidos(r, sel, catalogoVariantes, RepuestosDeclarados.declaradosConservados(r, sel)).isEmpty())
    }

    @Test fun pretildado_de_sugeridos_no_duplica_un_declarado() {
        val f = filas(Declarado(DISPLAY, 1, "Pablo"))
        assertEquals(setOf(1), RepuestosDeclarados.pretildarSinDeclarados(setOf(0, 1), catalogo, f))
    }
}
