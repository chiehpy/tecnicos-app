package com.enofir.tecnicos_app.core

import com.enofir.tecnicos_app.model.RecoveredPartItem
import com.google.gson.JsonElement

/**
 * Repuestos ya declarados en el caso (`cs.declaredParts` de `GET terminal/lookup`).
 *
 * Cada COMPLETE de Reparación con repuestos borra los del caso y reinserta lo enviado
 * (Salesforce conserva el técnico original de lo que se reenvía). Por eso, en un rebote,
 * lo ya declarado se muestra arriba, tildado y fijo, y se reenvía siempre junto con lo nuevo.
 * Sin `declaredParts` (MDW viejo, caso sin repuestos, Chile) todo queda igual que antes.
 *
 * Lógica pura, sin Android.
 */
object RepuestosDeclarados {

    /** Un elemento crudo de `declaredParts`. */
    /** [nombre]: Name de la ficha en Salesforce (lo manda el MDW desde el 26-11-2026; puede faltar). */
    data class Declarado(val sfId: String, val qty: Int, val tecnico: String?, val nombre: String? = null)

    /** Un renglón de la sección «Ya en la terminal»: un repuesto (Id de Repuesto__c) con su cantidad total. */
    data class Fila(
        val sfId: String,
        val qty: Int,
        val tecnico: String?,
        /** Parte del catálogo de la app con el mismo Id, o null si la app no lo conoce. */
        val parte: RecoveredPartItem?,
        /** Name de Salesforce, para lo que no está en el catálogo de la app (ej. el film). */
        val nombreSf: String? = null,
    ) {
        val nombre: String get() = parte?.name ?: nombreSf ?: "Repuesto $sfId"

        /** Id que se manda en `spareParts`: el mismo que la app manda hoy para esa parte. */
        val idEnvio: String get() = parte?.let { it.sfId ?: it.pn } ?: sfId
    }

    /** Renglones del diálogo de repuestos de Reparación. */
    sealed class Renglon {
        data class Encabezado(val texto: String) : Renglon()
        data class YaDeclarado(val fila: Fila) : Renglon()
        object Ninguno : Renglon()
        /** @param origIdx índice en el catálogo de la app (repairedPartsOptions). */
        data class Parte(val origIdx: Int) : Renglon()
    }

    const val ENCABEZADO_DECLARADOS = "Ya en la terminal"
    const val ENCABEZADO_NUEVOS = "Repuestos nuevos"
    const val ENCABEZADO_SUGERIDOS = "Sugeridos por las fallas"
    const val ENCABEZADO_OTROS = "Otros repuestos"

    enum class Efecto { OK, QUITA_DECLARADO, BLOQUEADO_SIN_SALDO }

    /** Ids de Salesforce: se comparan por los primeros 15 caracteres (15 y 18 son el mismo registro). */
    fun clave(id: String?): String? =
        id?.trim()?.takeIf { it.isNotEmpty() }?.let { if (it.length >= 15) it.take(15) else it }

    /** Parseo tolerante: lista vacía si falta, viene null o mal formado; ignora elementos sin sfId. */
    fun parse(el: JsonElement?): List<Declarado> = runCatching {
        val arr = el?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        arr.mapNotNull { e ->
            if (!e.isJsonObject) return@mapNotNull null
            val o = e.asJsonObject
            val sfId = o.get("sfId")?.takeIf { it.isJsonPrimitive }?.asString?.trim()
                ?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val qty = o.get("qty")?.takeIf { it.isJsonPrimitive }
                ?.let { runCatching { it.asDouble.toInt() }.getOrNull() } ?: 1
            val tecnico = o.get("tecnico")?.takeIf { it.isJsonPrimitive }?.asString?.trim()
                ?.takeIf { it.isNotEmpty() }
            val nombre = o.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.trim()
                ?.takeIf { it.isNotEmpty() }
            Declarado(sfId, qty.coerceAtLeast(1), tecnico, nombre)
        }
    }.getOrDefault(emptyList())

    /**
     * Agrupa por repuesto (mismo Id en varios registros = se suman las cantidades), en el orden
     * en que llegan, y lo cruza con el catálogo de la app.
     */
    fun agrupar(declarados: List<Declarado>, catalogo: List<RecoveredPartItem>): List<Fila> {
        val porClave = LinkedHashMap<String, MutableList<Declarado>>()
        for (d in declarados) {
            val k = clave(d.sfId) ?: continue
            porClave.getOrPut(k) { mutableListOf() }.add(d)
        }
        return porClave.map { (k, ds) ->
            val tecnicos = ds.mapNotNull { it.tecnico?.trim()?.takeIf { t -> t.isNotEmpty() } }.distinct()
            Fila(
                sfId = ds.first().sfId,
                qty = ds.sumOf { it.qty.coerceAtLeast(1) },
                tecnico = tecnicos.takeIf { it.isNotEmpty() }?.joinToString(", "),
                parte = catalogo.firstOrNull { clave(it.sfId) == k },
                nombreSf = ds.firstNotNullOfOrNull { it.nombre },
            )
        }
    }

    /** Segunda línea del renglón ya declarado. */
    fun lineaTecnico(fila: Fila): String =
        fila.tecnico?.trim()?.takeIf { it.isNotEmpty() }?.let { "Consumido por $it" } ?: "Ya declarado"

    /**
     * Arma los renglones: «Ya en la terminal» + declarados arriba de todo, después la opción
     * Ninguno y el catálogo en [orden] (el de RepuestosSugeridos). Sin declarados = igual que hoy.
     *
     * [sugeridas] (índices del catálogo): si hay, se agrupan bajo los encabezados
     * «Sugeridos por las fallas» y «Otros repuestos». Sin sugeridas no hay encabezados.
     */
    fun renglones(filas: List<Fila>, orden: List<Int>, sugeridas: Set<Int> = emptySet()): List<Renglon> {
        val out = mutableListOf<Renglon>()
        if (filas.isNotEmpty()) {
            out += Renglon.Encabezado(ENCABEZADO_DECLARADOS)
            filas.forEach { out += Renglon.YaDeclarado(it) }
            out += Renglon.Encabezado(ENCABEZADO_NUEVOS)
        }
        out += Renglon.Ninguno
        var anterior: Boolean? = null
        orden.forEach { idx ->
            if (sugeridas.isNotEmpty()) {
                val esSug = idx in sugeridas
                if (esSug != anterior) {
                    out += Renglon.Encabezado(if (esSug) ENCABEZADO_SUGERIDOS else ENCABEZADO_OTROS)
                    anterior = esSug
                }
            }
            out += Renglon.Parte(idx)
        }
        return out
    }

    /**
     * Quita del pretildado de sugeridos las partes que ya están declaradas: pretildarlas
     * sumaría una unidad que el técnico no eligió.
     */
    fun pretildarSinDeclarados(pretildar: Set<Int>, catalogo: List<RecoveredPartItem>, filas: List<Fila>): Set<Int> {
        if (filas.isEmpty()) return pretildar
        return pretildar.filter { !yaDeclarada(catalogo.getOrNull(it), filas) }.toSet()
    }

    /** Nombre sin color, marca ni usado/nuevo: sirve para saber si dos fichas son la misma pieza. */
    fun nombreBase(nombre: String): String = nombre.lowercase()
        .replace(Regex("""\(.*?\)"""), " ")
        .replace(Regex("""\b(amarilla|amarillo|blanca|blanco|celeste|negra|negro|mp|usado|usada|usados|nuevo|nueva|n910|n950|n850)\b"""), " ")
        .replace(Regex("""[-\s]+"""), " ")
        .trim()

    /**
     * La parte del catálogo ya está declarada en el caso: mismo Id, o la misma pieza con otra ficha
     * (usada / nueva / otro color). Sin esto, el pretildado por falla la volvía a sumar y se
     * consumía dos veces (caso 00041343, 16-12-2026: dictamen repetido y error de 255 caracteres).
     */
    fun yaDeclarada(parte: RecoveredPartItem?, filas: List<Fila>): Boolean {
        if (parte == null || filas.isEmpty()) return false
        val k = clave(parte.sfId)
        val base = nombreBase(parte.name)
        return filas.any { f ->
            (k != null && clave(f.sfId) == k) || (base.isNotEmpty() && nombreBase(f.nombre) == base)
        }
    }

    /**
     * Partes del catálogo que NO deben ofrecerse abajo porque la terminal ya tiene esa pieza
     * (mismo Id o mismo nombre, con cualquier ficha: usada, nueva, color). No pueden existir dos
     * repuestos del mismo nombre en la lista (dueño, 16-12-2026). Para cambiar una pieza por otra
     * ficha, primero se destilda la ya declarada.
     */
    fun indicesOcultos(catalogo: List<RecoveredPartItem>, filas: List<Fila>): Set<Int> =
        if (filas.isEmpty()) emptySet()
        else catalogo.indices.filter { yaDeclarada(catalogo[it], filas) }.toSet()

    /** Partes nuevas tildadas (origIdx) que repiten una ya declarada y conservada. */
    fun repetidos(
        renglones: List<Renglon>, sel: BooleanArray, catalogo: List<RecoveredPartItem>, conservados: List<Fila>,
    ): List<Int> = renglones.indices.mapNotNull { i ->
        (renglones[i] as? Renglon.Parte)
            ?.takeIf { sel[i] && yaDeclarada(catalogo.getOrNull(it.origIdx), conservados) }?.origIdx
    }

    /** Destilda las partes nuevas que repiten una ya declarada. */
    fun quitarRepetidos(
        renglones: List<Renglon>, sel: BooleanArray, catalogo: List<RecoveredPartItem>, conservados: List<Fila>,
    ) {
        val rep = repetidos(renglones, sel, catalogo, conservados).toSet()
        renglones.indices.forEach { i -> if ((renglones[i] as? Renglon.Parte)?.origIdx in rep) sel[i] = false }
    }

    /**
     * Estado inicial de los tildes. Los ya declarados siempre tildados.
     * @param ninguno el técnico había elegido la opción Ninguno.
     * @param parteTildada si la parte del catálogo (origIdx) arranca tildada.
     */
    fun seleccionInicial(renglones: List<Renglon>, ninguno: Boolean, parteTildada: (Int) -> Boolean): BooleanArray =
        BooleanArray(renglones.size) { i ->
            when (val r = renglones[i]) {
                is Renglon.Encabezado -> false
                is Renglon.YaDeclarado -> true
                Renglon.Ninguno -> ninguno
                is Renglon.Parte -> !ninguno && parteTildada(r.origIdx)
            }
        }

    /**
     * Aplica un toque sobre el renglón [pos] ([checked] es el valor que el ListView le dio al
     * tilde). Actualiza [sel]; la UI después copia [sel] al ListView.
     *
     * - Ya declarado: se puede destildar (sale de la terminal al confirmar) y volver a tildar.
     * - Ninguno: limpia las partes nuevas; los ya declarados quedan.
     * - Parte sin saldo en la mochila ([saldoDe] <= 0): no se puede tildar.
     */
    fun tocar(
        renglones: List<Renglon>,
        sel: BooleanArray,
        pos: Int,
        checked: Boolean,
        saldoDe: (Int) -> Int?,
    ): Efecto {
        when (val r = renglones.getOrNull(pos)) {
            null, is Renglon.Encabezado -> {
                if (r != null) sel[pos] = false
                return Efecto.OK
            }
            is Renglon.YaDeclarado -> {
                sel[pos] = checked
                return if (checked) Efecto.OK else Efecto.QUITA_DECLARADO
            }
            Renglon.Ninguno -> {
                renglones.forEachIndexed { i, x -> if (x is Renglon.Parte) sel[i] = false }
                sel[pos] = checked
                return Efecto.OK
            }
            is Renglon.Parte -> {
                if (checked && (saldoDe(r.origIdx) ?: 1) <= 0) {
                    sel[pos] = false
                    return Efecto.BLOQUEADO_SIN_SALDO
                }
                renglones.forEachIndexed { i, x -> if (x == Renglon.Ninguno) sel[i] = false }
                sel[pos] = checked
                return Efecto.OK
            }
        }
    }

    /** Hay algo elegido para poder confirmar (un ya declarado cuenta). */
    fun hayAlgoElegido(renglones: List<Renglon>, sel: BooleanArray): Boolean =
        renglones.indices.any { sel[it] && renglones[it] !is Renglon.Encabezado }

    /** Ya declarados que siguen tildados: son los que se reenvían. Los destildados salen del caso. */
    fun declaradosConservados(renglones: List<Renglon>, sel: BooleanArray): List<Fila> =
        renglones.indices.mapNotNull { i -> (renglones[i] as? Renglon.YaDeclarado)?.takeIf { sel[i] }?.fila }

    /** Unidades que se van a aplicar: cantidad de cada ya declarado tildado + una por cada parte nueva tildada. */
    fun cantidadAAplicar(renglones: List<Renglon>, sel: BooleanArray): Int =
        renglones.indices.sumOf { i ->
            when (val r = renglones[i]) {
                is Renglon.YaDeclarado -> if (sel[i]) r.fila.qty.coerceAtLeast(1) else 0
                is Renglon.Parte -> if (sel[i]) 1 else 0
                else -> 0
            }
        }

    /** Texto del contador de arriba del diálogo. */
    fun textoCantidad(n: Int): String = when (n) {
        0 -> "No vas a aplicar ningún repuesto"
        1 -> "Vas a aplicar 1 repuesto"
        else -> "Vas a aplicar $n repuestos"
    }

    /** Partes del catálogo tildadas como nuevas (origIdx), en el orden del diálogo. */
    fun partesTildadas(renglones: List<Renglon>, sel: BooleanArray): Set<Int> =
        renglones.indices.mapNotNull { i -> (renglones[i] as? Renglon.Parte)?.takeIf { sel[i] }?.origIdx }.toSet()

    /** La opción Ninguno quedó elegida. */
    fun ningunoElegido(renglones: List<Renglon>, sel: BooleanArray): Boolean =
        renglones.indices.any { renglones[it] == Renglon.Ninguno && sel[it] }

    /**
     * Lista `spareParts` del COMPLETE: los ya declarados (un elemento por unidad, como manda la
     * app hoy) + lo nuevo. Un ya declarado tildado otra vez abajo es una unidad más.
     */
    fun armarEnvio(filas: List<Fila>, nuevos: List<String>): List<String> =
        filas.flatMap { f -> List(f.qty.coerceAtLeast(1)) { f.idEnvio } } + nuevos
}
