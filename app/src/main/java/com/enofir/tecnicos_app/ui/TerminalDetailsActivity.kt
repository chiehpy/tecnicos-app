package com.enofir.tecnicos_app.ui

import android.app.Activity
import android.content.Context
import android.content.DialogInterface
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.Chronometer
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.enofir.tecnicos_app.R
import android.widget.LinearLayout
import android.widget.SeekBar
import com.enofir.tecnicos_app.core.ApiClient
import com.enofir.tecnicos_app.core.EventVerifier
import com.enofir.tecnicos_app.core.HistoryStore
import com.enofir.tecnicos_app.core.PendingGate
import com.enofir.tecnicos_app.core.PrintConfigStore
import com.enofir.tecnicos_app.core.SessionManager
import com.enofir.tecnicos_app.core.CatalogsStore
import com.enofir.tecnicos_app.core.FailureMatrix
import com.enofir.tecnicos_app.core.FallasSinRepuesto
import com.enofir.tecnicos_app.core.RepuestosDeclarados
import com.enofir.tecnicos_app.core.RepuestosDeclarados.Renglon
import com.enofir.tecnicos_app.core.RepuestosSugeridos
import com.enofir.tecnicos_app.model.CatalogsResponse
import com.enofir.tecnicos_app.model.FailureObservationsCatalog
import com.enofir.tecnicos_app.model.HistoryEntry
import com.enofir.tecnicos_app.model.MochilaResponse
import com.enofir.tecnicos_app.model.PrintLabelResponse
import com.enofir.tecnicos_app.model.RecoveredPartItem
import com.enofir.tecnicos_app.model.StatusCatalog
import com.enofir.tecnicos_app.model.TerminalEventResponse
import com.enofir.tecnicos_app.model.TerminalLookupResponse
import com.enofir.tecnicos_app.model.VmCheckResponse
import java.io.OutputStream
import java.net.Socket
import kotlin.concurrent.thread
import com.enofir.tecnicos_app.core.PlacaPrincipal
import com.enofir.tecnicos_app.core.ReaperturaTerminal
import com.enofir.tecnicos_app.utils.ChipState
import com.enofir.tecnicos_app.utils.IrreparableChecker
import com.enofir.tecnicos_app.utils.StatusChip
import org.json.JSONObject
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

class TerminalDetailsActivity : BaseActivity() {

    companion object {
        const val EXTRA_SERIAL = "extra_serial"
        const val EXTRA_ROLE = "extra_role"
        const val EXTRA_PREVIOUS_TECH = "extra_previous_tech"
        private const val ROLE_REVISION_INICIAL = "Revisión inicial"
        private const val ROLE_QA = "QA"
        private const val ROLE_RECOVERY = "Recovery"
        private const val ROLE_VERIFICAR_APPS = "Verificar Apps"
        private const val ROLE_PROGRAMADOR = "Programador (carga de firmwares)"
        private const val ROLE_LIMPIEZA    = "Limpieza"
        private const val ROLE_REPARACION  = "Reparación"

        private const val STATUS_IRREPARABLE = "Irreparable"
        private const val STATUS_REPARACION_TECNICA = "Reparación Técnica"
        private const val STATUS_PENDIENTE_FACTURACION = "Pendiente de facturación"

        // Impresora Zebra
        private const val PRINTER_IP = "192.168.0.10"
        private const val PRINTER_PORT = 9100
        private const val REQ_PHOTO = 9001
    }

    // Failure observations (Revisión inicial)
    private val failureOptions: List<String> get() = FailureObservationsCatalog.OPTIONS
    private val failureSelected: MutableSet<String> = mutableSetOf()

    // Catálogo QA — obtenido desde CatalogsStore (servidor o caché)
    private val qaOptions: List<String> get() = CatalogsStore.qaOptions

    // Catálogo de repuestos recuperados (Recovery) — filtrado por modelo según serial
    private var serial: String = ""
    private val recoveredPartsOptions get() = CatalogsStore.getRecoveredParts(serial)
    private val recoveredPartsSelected: BooleanArray by lazy { BooleanArray(recoveredPartsOptions.size) { false } }

    // Catálogo de repuestos utilizados (Reparación) — separado del de Recovery
    private val repairedPartsOptions get() = CatalogsStore.getRepairedParts(serial)
    // El catálogo puede cambiar de tamaño cuando llega el del MDW por serial: se reajusta al vuelo.
    private var repairedPartsSelectedArr = BooleanArray(0)
    private val repairedPartsSelected: BooleanArray
        get() {
            val n = repairedPartsOptions.size
            if (repairedPartsSelectedArr.size != n) repairedPartsSelectedArr = BooleanArray(n)
            return repairedPartsSelectedArr
        }
    private var repairedPartsNoneSelected = false

    // Mochila del técnico (saldo por repuesto, clave = Id de Repuesto__c de 15 caracteres).
    // null = sin mochila activa, o la consulta falló: la pantalla funciona como antes y el
    // control real lo hace Salesforce al declarar.
    private var mochilaSaldo: Map<String, Int>? = null
    // Repuestos que Salesforce no controla por mochila (ej. film): se muestran y se eligen como antes.
    private var mochilaSinControl: Set<String> = emptySet()

    private fun mochilaKey(id: String?): String? = id?.trim()?.take(15)?.takeIf { it.length == 15 }

    /** Unidades en la mochila de ese repuesto (0 si no figura), o null si no hay mochila que mostrar. */
    private fun mochilaDisponible(part: RecoveredPartItem): Int? {
        val saldo = mochilaSaldo ?: return null
        val key = mochilaKey(part.sfId) ?: return 0
        if (key in mochilaSinControl) return null
        return saldo[key] ?: 0
    }

    /** Pide la mochila al MDW. Silencioso si falla o si el técnico no tiene mochila activa. */
    private fun refreshMochila(onListo: ((consultada: Boolean) -> Unit)? = null) {
        ApiClient.fetchMochila().enqueue(object : Callback<MochilaResponse> {
            override fun onResponse(call: Call<MochilaResponse>, response: Response<MochilaResponse>) {
                if (!response.isSuccessful) { onListo?.invoke(false); return }   // error del MDW/SF: se deja lo ultimo que se sabia
                val body = response.body() ?: run { onListo?.invoke(false); return }
                mochilaSinControl = body.sinControl.orEmpty().mapNotNull { mochilaKey(it) }.toSet()
                mochilaSaldo = if (body.tieneMochila && body.activa) {
                    body.items
                        .mapNotNull { item -> mochilaKey(item.repuestoId)?.let { it to item.cantidad } }
                        .groupBy({ it.first }, { it.second })
                        .mapValues { (_, qtys) -> qtys.sum() }
                } else null
                onListo?.invoke(true)
            }
            override fun onFailure(call: Call<MochilaResponse>, t: Throwable) { onListo?.invoke(false) /* sin red: igual que hoy */ }
        })
    }

    // Substatus UI -> valor real MDW
    private data class SubOpt(val label: String, val mdwValue: String)

    private val reparacionSubstatusOptions: List<SubOpt> = listOf(
        SubOpt("Reparación", "Reparación"),
        SubOpt("Programación", "Carga de firmware + Inyección")
    )

    private var currentStatus: String? = null
    private var csId: String? = null
    private var currentAccountName: String? = null

    /** Pide al MDW los repuestos que corresponden a esta terminal (por dueño). Silencioso: si falla queda el catálogo por modelo. */
    private fun refreshRepuestosPorSerial() {
        val s = serial
        if (s.isBlank()) return
        ApiClient.fetchRepuestosCatalogo(s).enqueue(object : Callback<com.enofir.tecnicos_app.model.RepuestosCatalogoResponse> {
            override fun onResponse(
                call: Call<com.enofir.tecnicos_app.model.RepuestosCatalogoResponse>,
                response: Response<com.enofir.tecnicos_app.model.RepuestosCatalogoResponse>
            ) {
                if (!response.isSuccessful) return
                CatalogsStore.saveRepuestosPorSerial(s, response.body()?.repuestos?.mapNotNull { it.toPart() })
            }
            override fun onFailure(call: Call<com.enofir.tecnicos_app.model.RepuestosCatalogoResponse>, t: Throwable) { /* catálogo por modelo */ }
        })
    }

    // Repuestos ya declarados en el caso (cs.declaredParts del lookup). Vacío = igual que antes.
    private var declaredParts: List<RepuestosDeclarados.Declarado> = emptyList()
    private var currentModelRaw: String = ""
    private var startTimestamp: Long = 0

    // Fallas de Revisión Inicial — cargadas desde el lookup
    private var revisionInicialFailures: List<String> = emptyList()

    // Estado de validacion QA (calculado en el lookup)
    private var qaValidationPassed = false
    private var qaConflictNotified = false

    private fun present(s: String?): Boolean =
        !s.isNullOrBlank() && s.trim() != "-" && s.trim().lowercase() != "null"

    private fun computeModelLabel(modelRaw: String?, imei2Raw: String?): String {
        val m = modelRaw?.trim().orEmpty()
        if (m == "N910") {
            return if (present(imei2Raw)) "N910 Plus" else "N910 A5"
        }
        return if (m.isNotEmpty()) m else "-"
    }

    // ===== technicianName desde JWT (OBLIGATORIO para Recovery/MODIFY) =====

    private fun base64UrlDecodeToString(input: String): String {
        var s = input.replace('-', '+').replace('_', '/')
        val mod = s.length % 4
        if (mod != 0) s += "=".repeat(4 - mod)
        val decoded = Base64.decode(s, Base64.DEFAULT)
        return String(decoded, Charsets.UTF_8)
    }

    private fun getTechnicianNameFromJwt(): String? {
        return try {
            val token = SessionManager(applicationContext).getToken()?.trim().orEmpty()
            if (token.isEmpty()) return null

            val parts = token.split(".")
            if (parts.size < 2) return null

            val payloadJson = base64UrlDecodeToString(parts[1])
            val obj = JSONObject(payloadJson)
            obj.optString("technician_name", null)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        }
    }

    private fun getSelectedFailureValues(): List<String> = failureSelected.toList()

    private fun clearAllFailureSelections() { failureSelected.clear() }

    private fun setOnlyNoneFailureSelected() {
        failureSelected.clear()
        failureSelected.add(FailureObservationsCatalog.NONE)
    }

    private fun setDialogChecksFromModel(dialog: AlertDialog, model: BooleanArray) {
        val lv = dialog.listView ?: return
        for (i in model.indices) lv.setItemChecked(i, model[i])
    }

    private fun renderFailureObsText(tvFailureObs: TextView, btnIrreparable: Button? = null) {
        val vals = getSelectedFailureValues()
        tvFailureObs.text = if (vals.isEmpty()) {
            "Observaciones: (sin seleccionar)"
        } else {
            "Observaciones: ${vals.joinToString(", ")}"
        }

        btnIrreparable?.let { btn ->
            val canBeIrreparable = IrreparableChecker.isIrreparable(vals, currentAccountName)
            btn.isEnabled = canBeIrreparable
            btn.alpha = if (canBeIrreparable) 1.0f else 0.5f
        }
    }

    private fun getSelectedRecoveredParts(): List<String> {
        val out = mutableListOf<String>()
        for (i in recoveredPartsOptions.indices) if (recoveredPartsSelected[i]) out.add(recoveredPartsOptions[i].pn)
        return out
    }

    private fun renderRecoveredPartsText(tvRecoveredParts: TextView) {
        val names = recoveredPartsOptions
            .filterIndexed { i, _ -> recoveredPartsSelected.getOrElse(i) { false } }
            .map { it.name }
        tvRecoveredParts.text = if (names.isEmpty()) {
            "Repuestos: (sin seleccionar)"
        } else {
            "Repuestos: ${names.joinToString(", ")}"
        }
    }

    private fun getSelectedRepairedParts(): List<String> {
        if (repairedPartsNoneSelected) return emptyList()
        return repairedPartsOptions
            .filterIndexed { i, _ -> repairedPartsSelected.getOrElse(i) { false } }
            .map { it.sfId ?: it.pn }
    }

    private fun getPartUsageCount(partId: String): Int =
        getSharedPreferences("part_usage", Context.MODE_PRIVATE).getInt("u_$partId", 0)

    private fun incrementPartUsageCount(partId: String) {
        val prefs = getSharedPreferences("part_usage", Context.MODE_PRIVATE)
        prefs.edit().putInt("u_$partId", prefs.getInt("u_$partId", 0) + 1).apply()
    }

    private fun renderRepairedPartsText(tv: TextView) {
        tv.text = when {
            repairedPartsNoneSelected -> "Repuestos: No se cambiaron repuestos"
            else -> {
                val names = repairedPartsOptions
                    .filterIndexed { i, _ -> repairedPartsSelected.getOrElse(i) { false } }
                    .map { it.name }
                if (names.isEmpty()) "Repuestos: (sin seleccionar)" else "Repuestos: ${names.joinToString(", ")}"
            }
        }
    }

    /**
     * Envía el ZPL a la impresora Zebra por TCP socket.
     */
    private fun sendZplToPrinter(
        zpl: String,
        chip: TextView,
        tvResult: TextView,
        btnPrintLabel: Button
    ) {
        thread {
            var socket: Socket? = null
            var output: OutputStream? = null
            try {
                socket = Socket(PRINTER_IP, PRINTER_PORT)
                output = socket.getOutputStream()
                output.write(zpl.toByteArray(Charsets.UTF_8))
                output.flush()

                runOnUiThread {
                    StatusChip.apply(chip, ChipState.OK, "OK")
                    tvResult.text = "Etiqueta enviada a impresora"
                    btnPrintLabel.isEnabled = true
                }
            } catch (e: Exception) {
                runOnUiThread {
                    StatusChip.apply(chip, ChipState.ERROR, "ERROR")
                    tvResult.text = "Error impresora: ${e.message}"
                    btnPrintLabel.isEnabled = true
                }
            } finally {
                try { output?.close() } catch (_: Exception) {}
                try { socket?.close() } catch (_: Exception) {}
            }
        }
    }

    private fun showPrintConfigDialog() {
        val currentLsMm = PrintConfigStore.getLsMm(this)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
        }

        val tvShiftLabel = TextView(this).apply {
            val suffix = if (currentLsMm == PrintConfigStore.DEFAULT_LS_MM) " (predeterminado)" else ""
            text = "Mover imagen: ${PrintConfigStore.formatLsMmForDisplay(currentLsMm)}$suffix"
            textSize = 16f
        }
        layout.addView(tvShiftLabel)

        val maxShift = PrintConfigStore.MAX_SHIFT_MM
        val seekShift = SeekBar(this).apply {
            max = maxShift * 2
            progress = currentLsMm + maxShift
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val value = progress - maxShift
                    val suffix = if (value == PrintConfigStore.DEFAULT_LS_MM) " (predeterminado)" else ""
                    tvShiftLabel.text = "Mover imagen: ${PrintConfigStore.formatLsMmForDisplay(value)}$suffix"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        layout.addView(seekShift)

        val tvNote = TextView(this).apply {
            text = "Izquierda / Derecha: desplaza la etiqueta horizontalmente"
            textSize = 12f
            setPadding(0, 16, 0, 0)
        }
        layout.addView(tvNote)

        AlertDialog.Builder(this)
            .setTitle("Configurar impresión")
            .setView(layout)
            .setPositiveButton("Guardar") { _, _ ->
                val newLsMm = seekShift.progress - maxShift
                PrintConfigStore.setLsMm(this, newLsMm)
            }
            .setNeutralButton("Restablecer") { _, _ ->
                PrintConfigStore.resetToDefaults(this)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showSubstatusDialogForReparacionTecnica(onSelected: (mdwSubstatus: String, uiLabel: String) -> Unit) {
        val labels = reparacionSubstatusOptions.map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Seleccionar subestado")
            .setItems(labels) { _, which ->
                val opt = reparacionSubstatusOptions[which]
                onSelected(opt.mdwValue, opt.label)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showFailureObsDialogForIrreparable(onConfirm: (failureObs: List<String>) -> Unit) {
        // Criterio de irreparabilidad: lo define el MDW por rol (pre-test solo puede
        // declarar lo medible sin abrir; Reparacion, todo el criterio del canon).
        val rol = SessionManager(this).getRole().orEmpty()
        showFailureTreeDialog(
            title = "Seleccionar fallas (obligatorio)",
            positiveLabel = "Continuar",
            showPlacaDanada = true,
            requireSelection = true,
            irreparableOnly = true,
            corresponden = FailureMatrix.irreparable(rol),
            onConfirm = onConfirm
        )
    }

    /**
     * Form 2 del flujo de Revisión inicial COMPLETE — versión de firmware.
     * Diálogo de una opción; el resultado se envía como firmwareBelow230 en el payload
     * del COMPLETE y el Apex lo traduce a un string que anexa a Comentarios__c.
     * - "2.3.0 o mayor" => onAnswered(false) => "Firmware 2.3.0 o superior" (incluye 2.3.0)
     * - "Menor a 2.3.0" => onAnswered(true)  => "Firmware menor a 2.3.0"
     * - "Cancelar"      => NO invoca el callback => se aborta el COMPLETE (no se envía nada al MDW)
     */
    private fun showFirmwareVersionDialog(onAnswered: (firmwareBelow230: Boolean) -> Unit) {
        // índice 0 = "2.3.0 o mayor" (firmwareBelow230 = false), índice 1 = "Menor a 2.3.0" (true)
        val opciones = arrayOf("2.3.0 o mayor", "Menor a 2.3.0")
        AlertDialog.Builder(this)
            .setTitle("¿Qué versión de firmware es?")
            .setItems(opciones) { _, which -> onAnswered(which == 1) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private sealed class FallaDialogItem {
        data class Flat(val label: String) : FallaDialogItem()
        data class Cat(val cat: FailureObservationsCatalog.FallaCategory) : FallaDialogItem()
        data class Locked(val label: String) : FallaDialogItem()
    }

    private fun showFailureTreeDialog(
        title: String,
        positiveLabel: String,
        showPlacaDanada: Boolean,
        requireSelection: Boolean,
        irreparableOnly: Boolean = false,
        /** Fallas que corresponden a este par (rol, destino) segun la matriz del MDW.
         *  Vacio = sin matriz (MDW viejo o celda sin definir) -> se muestra todo, que es
         *  el comportamiento anterior. */
        corresponden: List<String> = emptyList(),
        /** "Sin falla" no aplica cuando el dialogo pide un MOTIVO (rebote, irreparable). */
        incluirSinFalla: Boolean = true,
        onConfirm: (List<String>) -> Unit
    ) {
        val noneLabel = FailureObservationsCatalog.NONE

        // El universo del dialogo: el catalogo completo menos "Sin falla" cuando no aplica.
        val universo = FailureObservationsCatalog.OPTIONS.filter { it != noneLabel }

        // La matriz manda. Los flags showPlacaDanada/irreparableOnly quedan solo como
        // respaldo para cuando el MDW no la sirve: son la version hardcodeada de la
        // misma regla ("el diagnostico de placa solo camino a Irreparable").
        val enCelda = when {
            corresponden.isNotEmpty() -> corresponden
            irreparableOnly -> universo.filter { it.startsWith("Placa dañada") || it.startsWith("Display") || it.startsWith("Carcasa frontal") }
            !showPlacaDanada -> universo.filter { !it.startsWith("Placa dañada") }
            else -> emptyList()
        }

        val arbol = FailureMatrix.construirArbol(enCelda, universo)
        val items: List<FallaDialogItem> =
            (if (irreparableOnly || !incluirSinFalla) emptyList()
             else listOf(FallaDialogItem.Flat(noneLabel))) +
            arbol.map {
                when (it) {
                    is FailureMatrix.Item.Grupo ->
                        FallaDialogItem.Cat(FailureObservationsCatalog.FallaCategory(it.nombre, it.miembros))
                    is FailureMatrix.Item.Falla -> FallaDialogItem.Flat(it.nombre)
                }
            }

        val listView = ListView(this)

        val adapter = object : BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(pos: Int) = items[pos]
            override fun getItemId(pos: Int) = pos.toLong()
            override fun getViewTypeCount() = 2
            override fun getItemViewType(pos: Int) = if (items[pos] is FallaDialogItem.Cat) 1 else 0

            override fun getView(pos: Int, convertView: View?, parent: ViewGroup): View {
                return when (val item = items[pos]) {
                    is FallaDialogItem.Flat -> {
                        val cb = CheckBox(this@TerminalDetailsActivity)
                        cb.text = item.label
                        cb.textSize = 15f
                        cb.setPadding(32, 24, 32, 24)
                        cb.isChecked = item.label in failureSelected
                        cb.isClickable = false
                        cb.isFocusable = false
                        cb
                    }
                    is FallaDialogItem.Cat -> {
                        val selectedCount = item.cat.subOptions.count { it in failureSelected }
                        val cb = CheckBox(this@TerminalDetailsActivity)
                        cb.text = "${item.cat.name}  ▶"
                        cb.textSize = 15f
                        cb.setPadding(32, 24, 32, 24)
                        cb.isChecked = selectedCount > 0
                        cb.isClickable = false
                        cb.isFocusable = false
                        cb
                    }
                    is FallaDialogItem.Locked -> TextView(this@TerminalDetailsActivity) // nunca ocurre aquí
                }
            }
        }

        listView.adapter = adapter
        listView.onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
            when (val item = items[pos]) {
                is FallaDialogItem.Locked -> { /* no-op */ }
                is FallaDialogItem.Flat -> {
                    val label = item.label
                    if (label == noneLabel) {
                        if (noneLabel in failureSelected) failureSelected.remove(noneLabel)
                        else { failureSelected.clear(); failureSelected.add(noneLabel) }
                    } else {
                        if (label in failureSelected) failureSelected.remove(label)
                        else { failureSelected.add(label); failureSelected.remove(noneLabel) }
                    }
                    adapter.notifyDataSetChanged()
                }
                is FallaDialogItem.Cat -> {
                    val cat = item.cat
                    val subArray = cat.subOptions.toTypedArray()
                    val subChecked = BooleanArray(subArray.size) { subArray[it] in failureSelected }
                    AlertDialog.Builder(this)
                        .setTitle(cat.name)
                        .setMultiChoiceItems(subArray, subChecked) { _, which, checked ->
                            val sub = subArray[which]
                            if (checked) { failureSelected.add(sub); failureSelected.remove(noneLabel) }
                            else failureSelected.remove(sub)
                        }
                        .setPositiveButton("Listo") { d, _ ->
                            d.dismiss()
                            adapter.notifyDataSetChanged()
                        }
                        .show()
                }
            }
        }

        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(listView)
            .setPositiveButton(positiveLabel) { d, _ ->
                d.dismiss()
                val vals = failureSelected.toList()
                if (requireSelection && vals.isEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle("Faltan fallas")
                        .setMessage("Seleccioná al menos una falla.")
                        .setPositiveButton("OK", null)
                        .show()
                    return@setPositiveButton
                }
                if (irreparableOnly && !IrreparableChecker.isIrreparable(vals, currentAccountName)) {
                    AlertDialog.Builder(this)
                        .setTitle("Fallas insuficientes")
                        .setMessage(
                            "Las fallas seleccionadas no califican como irreparable.\n\n" +
                            "Se requiere: placa dañada, carcasa frontal o display roto" +
                            if (currentAccountName?.trim().equals("Mercado Libre SA", ignoreCase = true))
                                "." else " combinado con impresora rota, cámara rota o carcasa posterior rota."
                        )
                        .setPositiveButton("OK", null)
                        .show()
                    return@setPositiveButton
                }
                onConfirm(vals)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /**
     * Form 1 del flujo de Reparación COMPLETE — árbol de fallas.
     * - "No se encontraron fallas adicionales" al tope (exclusivo con el resto)
     * - Fallas de Revisión Inicial: pre-chequeadas y bloqueadas (grises)
     * - El resto del árbol lo arma la matriz del MDW; lo que queda afuera de la celda
     *   sigue disponible en `Otras fallas →`
     * Devuelve solo las fallas NUEVAS seleccionadas (no las de RI).
     */
    private fun showRepairFallasDialog(onConfirm: (initialDiagnosis: List<String>) -> Unit) {
        val noAdditional = "No se encontraron fallas adicionales"

        val lockedFallas = revisionInicialFailures.filter { it != FailureObservationsCatalog.NONE }
        val lockedSet = lockedFallas.toSet()

        // El arbol lo arma la matriz, igual que el resto de los dialogos. Este era el unico
        // que no la consultaba: recibia el catalogo entero y lo agrupaba con CATEGORIES, la
        // constante del APK. Por eso ofrecia las de `Placa dañada` (motivo de irreparable) y
        // las de `Falta limpieza:` (motivo de rechazo a Limpieza) como si fueran cosas que un
        // tecnico repara. Lo que la celda deja afuera sigue accesible en `Otras fallas`.
        //
        // Las de Revision inicial salen del universo: van arriba, bloqueadas. Si ademas
        // entraran al arbol el tecnico las veria dos veces, y la copia si seria desmarcable.
        val rol = SessionManager(this).getRole().orEmpty()
        val universo = FailureObservationsCatalog.OPTIONS
            .filter { it != FailureObservationsCatalog.NONE && it !in lockedSet }
        val arbol = FailureMatrix.construirArbol(FailureMatrix.diagnostico(rol), universo)

        val items: List<FallaDialogItem> =
            listOf(FallaDialogItem.Flat(noAdditional)) +
            lockedFallas.map { FallaDialogItem.Locked(it) } +
            arbol.map {
                when (it) {
                    is FailureMatrix.Item.Grupo ->
                        FallaDialogItem.Cat(
                            FailureObservationsCatalog.FallaCategory(it.nombre, it.miembros))
                    is FailureMatrix.Item.Falla -> FallaDialogItem.Flat(it.nombre)
                }
            }

        val newSelected = mutableSetOf<String>()
        var noAdditionalSelected = false

        val listView = ListView(this)

        val adapter = object : BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(pos: Int) = items[pos]
            override fun getItemId(pos: Int) = pos.toLong()
            override fun getViewTypeCount() = 3
            override fun getItemViewType(pos: Int) = when (items[pos]) {
                is FallaDialogItem.Flat -> 0
                is FallaDialogItem.Cat -> 1
                is FallaDialogItem.Locked -> 2
            }

            override fun getView(pos: Int, convertView: View?, parent: ViewGroup): View {
                return when (val item = items[pos]) {
                    is FallaDialogItem.Flat -> {
                        val isNoAdd = item.label == noAdditional
                        val cb = CheckBox(this@TerminalDetailsActivity)
                        cb.text = item.label
                        cb.textSize = 15f
                        cb.setPadding(32, 24, 32, 24)
                        cb.isChecked = if (isNoAdd) noAdditionalSelected else item.label in newSelected
                        cb.isClickable = false
                        cb.isFocusable = false
                        cb
                    }
                    is FallaDialogItem.Cat -> {
                        val selectedCount = item.cat.subOptions.count { it in newSelected }
                        val cb = CheckBox(this@TerminalDetailsActivity)
                        cb.text = "${item.cat.name}  ▶"
                        cb.textSize = 15f
                        cb.setPadding(32, 24, 32, 24)
                        cb.isChecked = selectedCount > 0
                        cb.isClickable = false
                        cb.isFocusable = false
                        cb
                    }
                    is FallaDialogItem.Locked -> {
                        val cb = CheckBox(this@TerminalDetailsActivity)
                        cb.text = item.label
                        cb.textSize = 15f
                        cb.setPadding(32, 24, 32, 24)
                        cb.isChecked = true
                        cb.isClickable = false
                        cb.isFocusable = false
                        cb.alpha = 0.4f
                        cb
                    }
                }
            }
        }

        listView.adapter = adapter
        listView.onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
            when (val item = items[pos]) {
                is FallaDialogItem.Locked -> { /* bloqueado */ }
                is FallaDialogItem.Flat -> {
                    val label = item.label
                    if (label == noAdditional) {
                        noAdditionalSelected = !noAdditionalSelected
                        if (noAdditionalSelected) newSelected.clear()
                    } else {
                        if (label in newSelected) newSelected.remove(label)
                        else { newSelected.add(label); noAdditionalSelected = false }
                    }
                    adapter.notifyDataSetChanged()
                }
                is FallaDialogItem.Cat -> {
                    val cat = item.cat
                    val subArray = cat.subOptions.toTypedArray()
                    val subChecked = BooleanArray(subArray.size) { subArray[it] in newSelected }
                    AlertDialog.Builder(this)
                        .setTitle(cat.name)
                        .setMultiChoiceItems(subArray, subChecked) { _, which, checked ->
                            val sub = subArray[which]
                            if (checked) { newSelected.add(sub); noAdditionalSelected = false }
                            else newSelected.remove(sub)
                        }
                        .setPositiveButton("Listo") { d, _ ->
                            d.dismiss()
                            adapter.notifyDataSetChanged()
                        }
                        .show()
                }
            }
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Fallas encontradas")
            .setView(listView)
            .setPositiveButton("Continuar", null)
            .setNegativeButton("Cancelar", null)
            .create()

        dialog.show()
        // Si la terminal ya trae fallas (de Pre-test, tildadas y bloqueadas), el técnico puede continuar sin
        // marcar "No se encontraron fallas adicionales" (dueño 20-11-2026): las fallas tildadas ya cuentan.
        val hayFallasCargadas = items.any { it is FallaDialogItem.Locked }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (!noAdditionalSelected && newSelected.isEmpty() && !hayFallasCargadas) {
                AlertDialog.Builder(this)
                    .setTitle("Falta seleccionar")
                    .setMessage("Seleccioná al menos una falla o \"$noAdditional\".")
                    .setPositiveButton("OK", null)
                    .show()
                return@setOnClickListener
            }
            dialog.dismiss()
            onConfirm(newSelected.toList())
        }
    }

    /**
     * Form 2 del flujo de Reparación COMPLETE: selección de repuestos utilizados.
     *
     * Si el caso ya tiene repuestos declarados (rebote de QA), van arriba en «Ya en la terminal»,
     * tildados; se reenvían los que sigan tildados: cada envío borra y reinserta los repuestos del caso,
     * así que destildar uno lo quita (verificado en Enofir_CaseSparepartsAPI; la devolución a la mochila
     * del que lo consumió la hace el flow de Salesforce, sin probar). Arriba de todo, el contador de
     * cuántos repuestos se van a aplicar. Los sugeridos por las fallas van remarcados.
     */
    private fun showRepairPartsDialog(
        fallasNuevas: List<String> = emptyList(),
        onConfirm: (selected: List<String>, noneSelected: Boolean) -> Unit
    ) {
        val catalogo = repairedPartsOptions
        val declarados = RepuestosDeclarados.agrupar(declaredParts, catalogo)
        val hayDeclarados = declarados.isNotEmpty()
        // Con repuestos ya en la terminal, la opción 0 sólo dice que no se agrega nada nuevo.
        val noneLabel = if (hayDeclarados) "Ningún repuesto nuevo" else "No se cambiaron repuestos"
        // Orden de hoy (mochila + usage_count) con los sugeridos por falla arriba; sin sugerencias = igual que antes.
        val resultado = RepuestosSugeridos.calcular(
            partes = catalogo,
            claveCatalogo = CatalogsStore.catalogKey(serial),
            fallas = RepuestosSugeridos.fallasParaSugerir(hayDeclarados, revisionInicialFailures, fallasNuevas),
            sugerencias = CatalogsStore.partsSuggestions,
            usageCount = { part -> part.usageCount ?: getPartUsageCount(part.sfId ?: part.pn) },
            saldoDe = { part -> mochilaDisponible(part) },
            tieneSeleccionPrevia = repairedPartsNoneSelected || repairedPartsSelected.any { it },
        )
        val pretildar = RepuestosDeclarados.pretildarSinDeclarados(resultado.pretildar, catalogo, declarados)
        // Lo que la terminal ya tiene puesto no se ofrece abajo (ni como sugerido ni en «Otros»).
        val ocultos = RepuestosDeclarados.indicesOcultos(catalogo, declarados)
        val renglones = RepuestosDeclarados.renglones(
            declarados, resultado.orden.filter { it !in ocultos }, resultado.sugeridas - ocultos
        )
        // Los sugeridos por las fallas se remarcan: fondo ámbar, etiqueta y encabezado propio.
        fun esSugerida(r: Renglon) = r is Renglon.Parte && r.origIdx in resultado.sugeridas
        fun conEtiquetaSugerido(texto: CharSequence): CharSequence {
            val sb = SpannableStringBuilder("SUGERIDO\n")
            sb.setSpan(StyleSpan(Typeface.BOLD), 0, 8, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(RelativeSizeSpan(0.8f), 0, 8, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(Color.parseColor("#E65100")), 0, 8, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            return sb.append(texto)
        }

        fun textoParte(part: RecoveredPartItem): CharSequence {
            val usadoSuffix = if (part.pn.endsWith("UND") || part.pn.endsWith("U")) " - USADO" else ""
            val enMochila = mochilaDisponible(part)
            if (enMochila == null) {
                val stockSuffix = if ((part.stock ?: 0) > 0) " (${part.stock})" else ""
                return "${part.name}$usadoSuffix$stockSuffix"
            }
            // Con mochila activa manda el saldo del técnico: segunda línea destacada,
            // y lo que no tiene queda en gris para que se distinga de un vistazo.
            val sb = SpannableStringBuilder("${part.name}$usadoSuffix")
            val ini = sb.length + 1
            sb.append(if (enMochila > 0) "\nEn tu mochila: $enMochila" else "\nNo está en tu mochila")
            sb.setSpan(RelativeSizeSpan(0.85f), ini, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (enMochila > 0) {
                sb.setSpan(StyleSpan(Typeface.BOLD), ini, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(ForegroundColorSpan(Color.parseColor("#2E7D32")), ini, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                sb.setSpan(ForegroundColorSpan(Color.parseColor("#9E9E9E")), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            // Tercera línea en gris: stock total de Salesforce (TotalStock__c, incluye mochilas).
            val iniStock = sb.length + 1
            sb.append("\nEn stock: ${part.stock ?: 0}")
            sb.setSpan(RelativeSizeSpan(0.8f), iniStock, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(Color.parseColor("#9E9E9E")), iniStock, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            return sb
        }

        fun textoDeclarado(fila: RepuestosDeclarados.Fila): CharSequence {
            val pn = fila.parte?.pn.orEmpty()
            val usadoSuffix = if (pn.endsWith("UND") || pn.endsWith("U")) " - USADO" else ""
            val cantSuffix = if (fila.qty > 1) " x${fila.qty}" else ""
            val sb = SpannableStringBuilder("${fila.nombre}$usadoSuffix$cantSuffix")
            val ini = sb.length + 1
            sb.append("\n").append(RepuestosDeclarados.lineaTecnico(fila)).append(" · destildalo para quitarlo")
            sb.setSpan(RelativeSizeSpan(0.85f), ini, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(StyleSpan(Typeface.BOLD), ini, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(Color.parseColor("#1565C0")), ini, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            // Repuesto fuera del catálogo de la app: no hay stock que mostrar.
            fila.parte?.let { part ->
                val iniStock = sb.length + 1
                sb.append("\nEn stock: ${part.stock ?: 0}")
                sb.setSpan(RelativeSizeSpan(0.8f), iniStock, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(ForegroundColorSpan(Color.parseColor("#9E9E9E")), iniStock, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            return sb
        }

        val allItems: List<CharSequence> = renglones.map { r ->
            when (r) {
                is Renglon.Encabezado -> r.texto
                is Renglon.YaDeclarado -> textoDeclarado(r.fila)
                Renglon.Ninguno -> noneLabel
                is Renglon.Parte -> textoParte(catalogo[r.origIdx]).let { if (esSugerida(r)) conEtiquetaSugerido(it) else it }
            }
        }

        val dialogSelected = RepuestosDeclarados.seleccionInicial(renglones, repairedPartsNoneSelected) { origIdx ->
            // Lo ya declarado nunca arranca tildado otra vez abajo (ni por el pretildado ni por una selección previa).
            (repairedPartsSelected.getOrElse(origIdx) { false } || origIdx in pretildar) &&
                !RepuestosDeclarados.yaDeclarada(catalogo.getOrNull(origIdx), declarados)
        }

        // Lista propia (no setMultiChoiceItems) para que el tilde quede a la derecha:
        // simple_list_item_multiple_choice pone el checkMark al final del renglón.
        val density = resources.displayMetrics.density
        val thumbPx = (44 * density).toInt()
        val gapPx = (12 * density).toInt()
        val padVPx = (10 * density).toInt()
        val padHPx = (20 * density).toInt()
        val tipoEncabezado = 0
        val tipoDeclarado = 1
        val tipoNormal = 2
        val tipoSugerido = 3
        val partsAdapter = object : android.widget.ArrayAdapter<CharSequence>(
            this, android.R.layout.simple_list_item_multiple_choice, allItems
        ) {
            override fun getViewTypeCount(): Int = 4
            override fun getItemViewType(position: Int): Int = when {
                renglones[position] is Renglon.Encabezado -> tipoEncabezado
                renglones[position] is Renglon.YaDeclarado -> tipoDeclarado
                esSugerida(renglones[position]) -> tipoSugerido
                else -> tipoNormal
            }
            override fun areAllItemsEnabled(): Boolean = false
            override fun isEnabled(position: Int): Boolean = renglones[position] !is Renglon.Encabezado

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tipo = getItemViewType(position)
                if (tipo == tipoEncabezado) {
                    val h = (convertView as? TextView) ?: TextView(parent.context).apply {
                        layoutParams = android.widget.AbsListView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        textSize = 13f
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(Color.parseColor("#616161"))
                        setPadding(padHPx, (14 * density).toInt(), padHPx, (6 * density).toInt())
                    }
                    h.text = allItems[position]
                    return h
                }
                // Renglón propio: el layout de Android (simple_list_item_multiple_choice) tiene
                // alto fijo de una línea y con nombre + mochila + stock se cortaba. Éste crece
                // con el texto y no arrastra medidas de renglones reciclados.
                val v = (convertView as? android.widget.CheckedTextView)
                    ?: android.widget.CheckedTextView(parent.context).apply {
                        layoutParams = android.widget.AbsListView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        minHeight = (56 * density).toInt()
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        textSize = 16f
                        setPadding(padHPx, padVPx, padHPx, padVPx)
                        val a = parent.context.obtainStyledAttributes(
                            intArrayOf(android.R.attr.textColorPrimary, android.R.attr.listChoiceIndicatorMultiple)) // ordenados por id
                        checkMarkDrawable = a.getDrawable(1)
                        a.getColorStateList(0)?.let { setTextColor(it) }
                        a.recycle()
                        if (tipo == tipoDeclarado) {
                            // Ya en la terminal: fondo azul muy claro (se puede destildar para quitarlo).
                            setBackgroundColor(Color.parseColor("#E8F0FB"))
                        } else if (tipo == tipoSugerido) {
                            // Sugerido por las fallas: fondo ámbar.
                            setBackgroundColor(Color.parseColor("#FFF3CD"))
                        }
                    }
                v.text = allItems[position]
                // Sin foto en el equipo (o renglón "Ninguno"): sin miniatura.
                val r = renglones[position]
                val sfId = when (r) {
                    is Renglon.YaDeclarado -> r.fila.parte?.sfId ?: r.fila.sfId
                    is Renglon.Parte -> catalogo[r.origIdx].sfId
                    else -> null
                }
                val bmp = sfId?.let { com.enofir.tecnicos_app.core.FotosRepuestos.get(context, it) }
                val d = bmp?.let { android.graphics.drawable.BitmapDrawable(resources, it).apply { setBounds(0, 0, thumbPx, thumbPx) } }
                if (d != null && r is Renglon.Parte && (mochilaDisponible(catalogo[r.origIdx]) ?: 1) <= 0) d.alpha = 110
                v.setCompoundDrawablesRelative(d, null, null, null)
                v.compoundDrawablePadding = if (d != null) gapPx else 0
                return v
            }
        }
        // Título propio: arriba de todo dice cuántos repuestos se van a aplicar (se actualiza al tildar).
        val txtCantidad = TextView(this).apply {
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#2E7D32"))
        }
        val tituloView = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(padHPx, (16 * density).toInt(), padHPx, (6 * density).toInt())
            addView(TextView(this@TerminalDetailsActivity).apply {
                text = "Repuestos utilizados"
                textSize = 20f
                setTextColor(Color.parseColor("#212121"))
            })
            addView(txtCantidad)
        }
        val partsDialog = AlertDialog.Builder(this)
            .setCustomTitle(tituloView)
            .setAdapter(partsAdapter, null)
            .setPositiveButton("Aceptar", null)
            .setNegativeButton("Cancelar", null)
            .create()

        partsDialog.show()

        val partsList = partsDialog.listView
        partsList.choiceMode = ListView.CHOICE_MODE_MULTIPLE
        dialogSelected.forEachIndexed { i, sel -> partsList.setItemChecked(i, sel) }
        fun actualizarCantidad() {
            val n = RepuestosDeclarados.cantidadAAplicar(renglones, dialogSelected)
            txtCantidad.text = RepuestosDeclarados.textoCantidad(n)
        }
        actualizarCantidad()
        partsList.setOnItemClickListener { _, _, which, _ ->
            val efecto = RepuestosDeclarados.tocar(renglones, dialogSelected, which, partsList.isItemChecked(which)) { origIdx ->
                mochilaDisponible(catalogo[origIdx])
            }
            dialogSelected.forEachIndexed { i, sel -> if (partsList.isItemChecked(i) != sel) partsList.setItemChecked(i, sel) }
            when (efecto) {
                RepuestosDeclarados.Efecto.QUITA_DECLARADO -> Toast.makeText(
                    this, "Se quita de la terminal al aceptar", Toast.LENGTH_SHORT
                ).show()
                // Sin saldo en la mochila: no se puede elegir (Salesforce lo rechazaría igual).
                RepuestosDeclarados.Efecto.BLOQUEADO_SIN_SALDO -> {
                    val r = renglones[which] as Renglon.Parte
                    Toast.makeText(
                        this,
                        "No tenés \"${catalogo[r.origIdx].name}\" en tu mochila. Pedilo al pañol.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                RepuestosDeclarados.Efecto.OK -> Unit
            }
            actualizarCantidad()
        }

        partsDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (!RepuestosDeclarados.hayAlgoElegido(renglones, dialogSelected)) {
                AlertDialog.Builder(this)
                    .setTitle("Falta seleccionar")
                    .setMessage("Seleccioná al menos un repuesto o \"$noneLabel\".")
                    .setPositiveButton("OK", null)
                    .show()
                return@setOnClickListener
            }
            fun confirmar() {
                repairedPartsNoneSelected = RepuestosDeclarados.ningunoElegido(renglones, dialogSelected)
                val tildadas = RepuestosDeclarados.partesTildadas(renglones, dialogSelected)
                // Todo el catálogo, también lo oculto: una selección vieja no puede quedar tildada sin verse.
                catalogo.indices.forEach { origIdx -> repairedPartsSelected[origIdx] = origIdx in tildadas }
                partsDialog.dismiss()
                // Ya declarados que siguen tildados (una entrada por unidad) + lo nuevo: lo que no se reenvía,
                // Salesforce lo borra (así el técnico revierte un repuesto cargado por error).
                val conservados = RepuestosDeclarados.declaradosConservados(renglones, dialogSelected)
                val selected = RepuestosDeclarados.armarEnvio(conservados, getSelectedRepairedParts())
                onConfirm(selected, repairedPartsNoneSelected && conservados.isEmpty())
            }
            // Un repuesto nuevo que repite uno ya en la terminal se descontaría dos veces de las mochilas:
            // se avisa antes de confirmar (por defecto se quitan los repetidos).
            val conservados = RepuestosDeclarados.declaradosConservados(renglones, dialogSelected)
            val repetidos = RepuestosDeclarados.repetidos(renglones, dialogSelected, catalogo, conservados)
            if (repetidos.isEmpty()) {
                confirmar()
            } else {
                val lista = repetidos.joinToString("\n") { "• " + catalogo[it].name }
                AlertDialog.Builder(this)
                    .setTitle("Repuestos repetidos")
                    .setMessage("Ya están en la terminal y los marcaste otra vez:\n$lista\n\nSi los sumás, se descuentan dos veces de las mochilas.")
                    .setPositiveButton("Quitar repetidos") { _, _ ->
                        RepuestosDeclarados.quitarRepetidos(renglones, dialogSelected, catalogo, conservados)
                        confirmar()
                    }
                    .setNegativeButton("Es otra unidad") { _, _ -> confirmar() }
                    .setNeutralButton("Volver", null)
                    .show()
            }
        }
    }

    /**
     * Reparación, al completar: un diálogo por cada falla declarada que exige un repuesto que no se eligió
     * (dueño, 20-11-2026: avisa, no bloquea). «Descartar falla» la quita y sigue con la próxima;
     * «Registrar repuesto» vuelve a la lista de repuestos y no completa. Sin pendientes, completa directo.
     */
    private fun confirmarFallasSinRepuesto(
        pendientes: List<FallasSinRepuesto.Pendiente>,
        onDescartar: (FallasSinRepuesto.Pendiente) -> Unit,
        onRegistrarRepuesto: () -> Unit,
        onListo: () -> Unit,
    ) {
        val p = pendientes.firstOrNull() ?: return onListo()
        AlertDialog.Builder(this)
            .setTitle(FallasSinRepuesto.TITULO)
            .setMessage(FallasSinRepuesto.mensaje(p))
            .setCancelable(false)
            .setPositiveButton(FallasSinRepuesto.BOTON_REGISTRAR) { _, _ -> onRegistrarRepuesto() }
            .setNegativeButton(FallasSinRepuesto.BOTON_DESCARTAR) { _, _ ->
                onDescartar(p)
                confirmarFallasSinRepuesto(pendientes.drop(1), onDescartar, onRegistrarRepuesto, onListo)
            }
            .show()
    }

    private fun showQaRejectDialog(onConfirm: (qaObsStringForMdw: String, qaObsStringForUi: String) -> Unit) {
        // Opciones base + extras por modelo
        val isN950 = currentModelRaw.trim().startsWith("N950", ignoreCase = true)
        val effectiveOptions = if (isN950)
            qaOptions + listOf("Botón de inicio defectuoso")
        else
            qaOptions

        val qaSelected = BooleanArray(effectiveOptions.size) { false }

        val items: Array<CharSequence> = effectiveOptions.toTypedArray()

        val dialog = AlertDialog.Builder(this)
            .setTitle("Observaciones QA (obligatorio)")
            .setMultiChoiceItems(items, qaSelected) { dialogInterface: DialogInterface, which: Int, checked: Boolean ->
                qaSelected[which] = checked
                val alert = dialogInterface as? AlertDialog
                if (alert != null) setDialogChecksFromModel(alert, qaSelected)
            }
            .setPositiveButton("Continuar") { d, _ ->
                d.dismiss()

                val selectedVals = mutableListOf<String>()
                for (i in qaSelected.indices) {
                    if (qaSelected[i]) selectedVals.add(effectiveOptions[i])
                }

                if (selectedVals.isEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle("Faltan observaciones")
                        .setMessage("Seleccioná al menos una observación QA.")
                        .setPositiveButton("OK", null)
                        .show()
                    return@setPositiveButton
                }

                val ui = selectedVals.joinToString(", ")
                val mdw = selectedVals.joinToString(";")
                onConfirm(mdw, ui)
            }
            .setNegativeButton("Cancelar", null)
            .create()

        dialog.show()
        setDialogChecksFromModel(dialog, qaSelected)
    }

    /**
     * Rebote: **primero el destino, después el motivo**.
     *
     * El orden está invertido respecto de como era antes, y no es un capricho: las
     * razones válidas dependen del PAR (rol origen, destino) —a Limpieza no se le manda
     * "carcasa rota" ni al Programador "film dañado"— así que no se pueden filtrar antes
     * de saber a dónde va la terminal.
     *
     * Si el MDW no sirve la matriz, la lista de motivos sale sin filtrar y el flujo queda
     * equivalente al anterior.
     */
    private fun showRejectWithFailuresDialog(
        onConfirm: (failures: List<String>, destStatus: String, destSubstatus: String?) -> Unit
    ) {
        val session = SessionManager(this)
        val rol = session.getRole().orEmpty()
        val safeStatuses = StatusCatalog.OPTIONS.filter { it != STATUS_IRREPARABLE }

        AlertDialog.Builder(this)
            .setTitle("Enviar terminal a...")
            .setItems(safeStatuses.toTypedArray()) { _, which ->
                val destStatus = safeStatuses[which]
                if (destStatus == STATUS_REPARACION_TECNICA) {
                    // El subestado define a QUÉ ROL va: "Reparación" al técnico de
                    // Reparación, "Carga de firmware + Inyección" al Programador.
                    showSubstatusDialogForReparacionTecnica { mdwSubstatus, _ ->
                        pedirMotivoDelRebote(rol, destStatus, mdwSubstatus, onConfirm)
                    }
                } else {
                    pedirMotivoDelRebote(rol, destStatus, null, onConfirm)
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /** Segundo paso del rebote: el motivo, ya filtrado por el destino elegido. */
    private fun pedirMotivoDelRebote(
        rol: String,
        destStatus: String,
        destSubstatus: String?,
        onConfirm: (failures: List<String>, destStatus: String, destSubstatus: String?) -> Unit,
    ) {
        val session = SessionManager(this)
        val corresponden = FailureMatrix.rebote(
            rol, destStatus, destSubstatus,
            progLlaves = session.isProgrammerLlaves(),
            progFirmware = session.isProgrammerFirmware(),
        )
        val rolDestino = FailureMatrix.rolDestino(destStatus, destSubstatus)
        val titulo = if (rolDestino != null) "Motivo — enviar a $rolDestino" else "Motivo del rechazo"

        // Se reusa el mismo arbol que el resto de los dialogos: agrupa por los grupos del
        // MDW y manda el resto a "Otras fallas".
        showFailureTreeDialog(
            title = titulo,
            positiveLabel = "Confirmar",
            showPlacaDanada = true,          // lo decide la matriz, no este flag
            requireSelection = true,
            corresponden = corresponden,
            incluirSinFalla = false,         // un rebote siempre lleva motivo
        ) { seleccionadas ->
            onConfirm(seleccionadas, destStatus, destSubstatus)
        }
    }

    // --- Verificación E2E (Feature 3): reintento bloqueante ---
    private var pendingRetryAction: (() -> Unit)? = null
    private var retryPrevEnabled: Map<Int, Boolean>? = null
    private val retryBlockedButtonIds = intArrayOf(R.id.btnComplete, R.id.btnChangeState, R.id.btnFaltaRepuesto)

    private fun showRetry(chip: TextView, tvResult: TextView, message: String, retry: () -> Unit) {
        StatusChip.apply(chip, ChipState.ERROR, "ERROR")
        tvResult.text = message
        pendingRetryAction = retry
        // Bloqueante: hasta reintentar con éxito, solo "Reintentar" queda disponible.
        // Guardamos el estado previo real (solo la 1ra vez) para restaurarlo al resolver.
        if (retryPrevEnabled == null) {
            retryPrevEnabled = retryBlockedButtonIds.associateWith { findViewById<Button>(it)?.isEnabled ?: false }
        }
        retryBlockedButtonIds.forEach { findViewById<Button>(it)?.isEnabled = false }
        findViewById<Button>(R.id.btnRetry)?.apply {
            visibility = View.VISIBLE
            isEnabled = true
        }
        // Pantalla bloqueante con la salida del gate: reintentar, o declarar que no se
        // pudo resolver (queda registrado en el MDW y recién ahí se desbloquea).
        PendingGate.showAfterFailure(
            activity = this,
            serial = serial,
            message = message,
            onRetry = { findViewById<Button>(R.id.btnRetry)?.performClick() },
            onDespachada = {
                hideRetry()
                tvResult.text = "Sin confirmar — registrado. Podés continuar."
            },
        )
    }

    private fun hideRetry() {
        pendingRetryAction = null
        findViewById<Button>(R.id.btnRetry)?.visibility = View.GONE
        // Restaurar el estado previo de los botones bloqueados
        retryPrevEnabled?.forEach { (id, wasEnabled) -> findViewById<Button>(id)?.isEnabled = wasEnabled }
        retryPrevEnabled = null
    }

    private fun executeRejectQa(
        serial: String,
        qaObsStringForMdw: String,
        chip: TextView,
        tvResult: TextView,
        btnChangeState: Button,
        onSuccess: () -> Unit
    ) {
        btnChangeState.isEnabled = false
        StatusChip.apply(chip, ChipState.PROCESSING, "PROCESANDO")
        tvResult.text = "Enviando REJECT (QA)..."

        EventVerifier.run(
            serial = serial,
            expectedStatus = null,   // REJECT → el estado resultante lo reporta el MDW (updates.Status)
            callFactory = { ApiClient.reject(serial, ROLE_QA, qaObsStringForMdw) },
        ) { result ->
            when (result) {
                is EventVerifier.Result.Success -> {
                    hideRetry()
                    StatusChip.apply(chip, ChipState.OK, "OK")
                    tvResult.text = result.response.message ?: "REJECT OK"
                    onSuccess()
                }
                is EventVerifier.Result.Failed -> {
                    showRetry(
                        chip, tvResult,
                        "REJECT no confirmado tras ${result.attempts} intento(s): ${result.lastMessage}",
                    ) { executeRejectQa(serial, qaObsStringForMdw, chip, tvResult, btnChangeState, onSuccess) }
                }
            }
        }
    }

    /**
     * MODIFY wrapper (named args para evitar mismatch)
     * technicianNameRequired=true => si no se puede obtener del JWT, no envía.
     */
    private fun executeChangeStatus(
        serial: String,
        newStatus: String,
        chip: TextView,
        tvResult: TextView,
        tvStatusValue: TextView,
        btnChangeState: Button,
        finishOnSuccess: Boolean = false,
        substatus: String? = null,
        failureObservations: List<String>? = null,
        initialDiagnosis: List<String>? = null,
        recoveredParts: String? = null,
        technicianNameRequired: Boolean = false,
        saveHistory: Boolean = true,
        comments: String? = null,
        mainBoardSerial: String? = null,
        onOk: (() -> Unit)? = null
    ) {
        btnChangeState.isEnabled = false
        StatusChip.apply(chip, ChipState.PROCESSING, "PROCESANDO")
        tvResult.text = "Cambiando estado..."

        val techName = getTechnicianNameFromJwt()
        val activeRole = intent.getStringExtra(EXTRA_ROLE)?.trim().orEmpty().takeIf { it.isNotEmpty() }

        if (technicianNameRequired && techName.isNullOrBlank()) {
            StatusChip.apply(chip, ChipState.ERROR, "ERROR")
            tvResult.text = "No se pudo obtener technicianName. Re-logueá e intentá de nuevo."
            btnChangeState.isEnabled = true
            return
        }

        EventVerifier.run(
            serial = serial,
            expectedStatus = newStatus,   // MODIFY: la app conoce el destino
            callFactory = {
                ApiClient.modify(
                    serial = serial,
                    targetStatus = newStatus,
                    targetSubstatus = substatus,
                    technicianName = techName,
                    recoveredParts = recoveredParts,
                    failureObservations = failureObservations,
                    initialDiagnosis = initialDiagnosis,
                    role = activeRole,
                    comments = comments,
                    mainBoardSerial = mainBoardSerial
                )
            },
        ) { result ->
            when (result) {
                is EventVerifier.Result.Success -> {
                    hideRetry()
                    val body = result.response
                    StatusChip.apply(chip, ChipState.OK, "OK")
                    tvResult.text = body.message ?: "Estado cambiado correctamente."
                    tvStatusValue.text = newStatus
                    currentStatus = newStatus

                    // Guardar en historial
                    val actionDesc = buildString {
                        append("→ $newStatus")
                        if (!failureObservations.isNullOrEmpty()) {
                            append(" (${failureObservations.joinToString(", ")})")
                        }
                        if (!recoveredParts.isNullOrBlank()) {
                            append(" [${recoveredParts}]")
                        }
                    }
                    if (saveHistory) {
                        HistoryStore.add(
                            this@TerminalDetailsActivity,
                            HistoryEntry(
                                ts = System.currentTimeMillis(),
                                serial = serial,
                                role = intent.getStringExtra(EXTRA_ROLE)?.trim().orEmpty(),
                                action = "MODIFY",
                                ok = true,
                                message = actionDesc,
                                startTs = startTimestamp
                            )
                        )
                    }

                    if (finishOnSuccess) {
                        setResult(Activity.RESULT_OK)
                        finish()
                    } else {
                        if (onOk == null) btnChangeState.isEnabled = true
                        onOk?.invoke()
                    }
                }
                is EventVerifier.Result.Failed -> {
                    showRetry(
                        chip, tvResult,
                        "No se pudo confirmar el cambio tras ${result.attempts} intento(s): ${result.lastMessage}",
                    ) {
                        executeChangeStatus(
                            serial, newStatus, chip, tvResult, tvStatusValue, btnChangeState,
                            finishOnSuccess, substatus, failureObservations, initialDiagnosis,
                            recoveredParts, technicianNameRequired, saveHistory, comments, mainBoardSerial, onOk
                        )
                    }
                }
            }
        }
    }

    private var loadingDialog: android.app.ProgressDialog? = null
    // ===== Serie de la placa principal (15-12-2026) =====
    // Al cerrar Reparación: «¿Se abrió la terminal?». NO → sigue igual. SÍ → serie de la placa (QR o a mano).
    // «Atrás» vuelve un paso (de la serie a la pregunta, de la pregunta a los repuestos): elegir SÍ es revertible.
    // El QR se lee con el lector del laboratorio (escribe como teclado y manda Enter) o con la cámara
    // («Escanear QR», el mismo lector de la serie de batería de TechFlow CL).
    private var seriePlacaEscrita = ""
    // Veces que QA rechazó el caso (del lookup). Con > 0, al cerrar Reparación se pregunta si abrió la terminal.
    private var qaRejectCountDelCaso = 0
    private var onPlacaEscaneada: ((String) -> Unit)? = null
    private val placaScanLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val code = res.data?.getStringExtra(com.enofir.tecnicos_app.sdk.ScanActivity.EXTRA_RESULT)?.trim()
        if (res.resultCode == android.app.Activity.RESULT_OK && !code.isNullOrEmpty()) onPlacaEscaneada?.invoke(code)
    }

    private fun pedirSeriePlaca(
        onAtras: () -> Unit,
        mensaje: String = "Escaneá el QR de la placa (lector o cámara) o escribí la serie a mano.",
        onListo: (String) -> Unit,
    ) {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val input = android.widget.EditText(this).apply {
            hint = "Serie de la placa principal"
            isSingleLine = true
            filters = arrayOf(android.text.InputFilter.AllCaps(), android.text.InputFilter.LengthFilter(80))
            setText(seriePlacaEscrita)
            setSelection(text.length)
        }
        val caja = android.widget.FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        val dlg = AlertDialog.Builder(this)
            .setTitle("Serie de la placa principal")
            .setMessage(mensaje)
            .setView(caja)
            .setCancelable(false)
            .setPositiveButton("Confirmar", null)
            .setNeutralButton("Escanear QR", null)
            // «Atrás» no guarda lo escrito sin confirmar (podría no ser una serie válida).
            .setNegativeButton("Atrás") { _, _ -> onAtras() }
            .create()
        var hecho = false
        fun confirmar() {
            if (hecho) return
            val v = input.text.toString().trim().uppercase()
            if (v.isEmpty()) {
                input.error = "Escaneá el QR o escribí la serie"
                return
            }
            // 15-12-2026: un técnico escaneó el QR del WiFi y quedó grabado como serie.
            if (!PlacaPrincipal.serieValida(v)) {
                input.error = "Eso no es una serie de placa (sólo letras, números y guiones). Escaneá el QR de la placa."
                return
            }
            hecho = true
            seriePlacaEscrita = v
            dlg.dismiss()
            onListo(v)
        }
        // El lector termina con Enter: confirma igual que el botón.
        input.setOnEditorActionListener { _, _, _ -> confirmar(); true }
        input.setOnKeyListener { _, keyCode, ev ->
            if (keyCode == android.view.KeyEvent.KEYCODE_ENTER && ev.action == android.view.KeyEvent.ACTION_UP) { confirmar(); true } else false
        }
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { confirmar() }
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                onPlacaEscaneada = { code ->
                    input.setText(code.trim().uppercase())
                    input.setSelection(input.text.length)
                    input.error = null
                }
                placaScanLauncher.launch(
                    android.content.Intent(this, com.enofir.tecnicos_app.sdk.QrScanActivity::class.java)
                )
            }
            input.requestFocus()
        }
        dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dlg.show()
    }

    private var completeDone = false
    private var previousTechnicianValue: String? = null

    private fun showLoadingOverlay() {
        @Suppress("DEPRECATION")
        loadingDialog = android.app.ProgressDialog(this).apply {
            setMessage("Validando en Salesforce...")
            isIndeterminate = true
            setCancelable(false)
            show()
        }
    }

    private fun hideLoadingOverlay() {
        loadingDialog?.dismiss()
        loadingDialog = null
    }

    private fun showSuccessAndFinish(caseId: String?) {
        completeDone = true
        val msg = if (!caseId.isNullOrBlank()) "Cargado en SF · $caseId" else "Cargado correctamente en SF"
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show()
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            setResult(Activity.RESULT_OK)
            finish()
        }, 1500)
    }

    private fun showErrorAlert(msg: String, onRetry: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("Error de conexión")
            .setMessage("No se pudo validar con Salesforce.\n\n$msg")
            .setPositiveButton("Reintentar") { _, _ -> onRetry() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (completeDone) {
            super.onBackPressed()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Abandonar terminal")
            .setMessage("¿Querés salir sin completar? Se liberará la asignación.")
            .setPositiveButton("Abandonar") { _, _ ->
                sendRelease()
            }
            .setNegativeButton("Continuar trabajando", null)
            .show()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PHOTO && resultCode == android.app.Activity.RESULT_OK) {
            android.widget.Toast.makeText(this, "Foto subida al caso", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun sendRelease() {
        val role = intent.getStringExtra(EXTRA_ROLE)?.trim().orEmpty()
        val prevValue = previousTechnicianValue
        ApiClient.release(serial, role, prevValue).enqueue(object : Callback<TerminalEventResponse> {
            override fun onResponse(call: Call<TerminalEventResponse>, response: Response<TerminalEventResponse>) {
                finish()
            }
            override fun onFailure(call: Call<TerminalEventResponse>, t: Throwable) {
                finish()
            }
        })
    }

    private fun executeComplete(
        serial: String,
        role: String,
        chip: TextView,
        tvResult: TextView,
        btnComplete: Button,
        observations: List<String>? = null,
        appOk: Boolean? = null,
        firmwareOk: Boolean? = null,
        llaveOk: Boolean? = null,
        spareParts: List<String>? = null,
        caseId: String? = null,
        repairTime: String? = null,
        initialDiagnosis: List<String>? = null,
        firmwareBelow230: Boolean? = null,
        discardedFailures: List<String>? = null,
        mainBoardSerial: String? = null,
        abrioTerminal: Boolean? = null
    ) {
        btnComplete.isEnabled = false
        StatusChip.apply(chip, ChipState.PROCESSING, "PROCESANDO")
        tvResult.text = "Enviando COMPLETE..."

        val isVerificarAppsRole = role == ROLE_VERIFICAR_APPS
        val appOkValue = if (isVerificarAppsRole) true else appOk
        val techName = getTechnicianNameFromJwt()

        fun doComplete() {
            showLoadingOverlay()
            EventVerifier.run(
                serial = serial,
                expectedStatus = null,   // COMPLETE: el estado resultante lo decide el Apex (lo reporta el MDW)
                callFactory = {
                    ApiClient.complete(serial, role, observations, appOk = appOkValue, firmwareOk = firmwareOk, llaveOk = llaveOk, spareParts = spareParts, caseId = caseId, repairTime = repairTime, initialDiagnosis = initialDiagnosis, technicianName = techName, firmwareBelow230 = firmwareBelow230, discardedFailures = discardedFailures, mainBoardSerial = mainBoardSerial, abrioTerminal = abrioTerminal)
                },
            ) { result ->
                hideLoadingOverlay()
                when (result) {
                    is EventVerifier.Result.Success -> {
                        hideRetry()
                        val body = result.response
                        StatusChip.apply(chip, ChipState.OK, "OK")
                        spareParts?.forEach { partId -> incrementPartUsageCount(partId) }
                        if (!spareParts.isNullOrEmpty()) refreshMochila()
                        val endTs = System.currentTimeMillis()
                        HistoryStore.add(
                            this@TerminalDetailsActivity,
                            HistoryEntry(
                                ts = endTs, serial = serial, role = role,
                                action = if (isVerificarAppsRole) "APPS_OK" else "COMPLETE",
                                ok = true, message = body.message, startTs = startTimestamp
                            )
                        )
                        showSuccessAndFinish(body.salesforceId)
                    }
                    is EventVerifier.Result.Failed -> {
                        StatusChip.apply(chip, ChipState.ERROR, "ERROR")
                        // Rechazo de Salesforce al registrar repuestos (p. ej. "La mochila de X no tiene ..."):
                        // el mensaje ya esta en español y explica la causa, se muestra tal cual.
                        val rechazoMsg = result.lastResponse
                            ?.takeIf { it.errorCode == "SF_PARTS_ERROR" }
                            ?.message?.takeIf { it.isNotBlank() }
                        if (!spareParts.isNullOrEmpty()) refreshMochila()
                        if (rechazoMsg != null) {
                            // Rechazo de negocio: reenviar lo mismo vuelve a fallar y el MDW no abre
                            // pendiente. Se libera la pantalla para que el tecnico cambie los
                            // repuestos (o los pida al pañol) y complete de nuevo.
                            hideRetry()
                            tvResult.text = rechazoMsg
                            btnComplete.isEnabled = true
                            if (!isFinishing && !isDestroyed) {
                                AlertDialog.Builder(this@TerminalDetailsActivity)
                                    .setTitle("No se registraron los repuestos")
                                    .setMessage("$rechazoMsg\n\nLa terminal no avanzó. Revisá los repuestos elegidos y volvé a completar.")
                                    .setPositiveButton("Entendido", null)
                                    .show()
                            }
                        } else {
                            showRetry(
                                chip, tvResult,
                                "COMPLETE no confirmado tras ${result.attempts} intento(s): ${result.lastMessage}",
                            ) { doComplete() }
                        }
                    }
                }
            }
        }
        doComplete()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_terminal_details)

        startTimestamp = System.currentTimeMillis()
        android.util.Log.d("HistoryDebug", "onCreate: startTimestamp=$startTimestamp")

        // Refrescar catálogos al abrir cada terminal (silencioso si falla)
        ApiClient.fetchCatalogs().enqueue(object : Callback<CatalogsResponse> {
            override fun onResponse(call: Call<CatalogsResponse>, response: Response<CatalogsResponse>) {
                if (response.isSuccessful) {
                    response.body()?.let { CatalogsStore.save(it, this@TerminalDetailsActivity) }
                }
            }
            override fun onFailure(call: Call<CatalogsResponse>, t: Throwable) { /* usa caché o defaults */ }
        })

        val chronometer = findViewById<Chronometer>(R.id.chronometer)
        val chronometerVisible = SessionManager(this).getChronometerVisible()
        if (chronometerVisible) {
            chronometer.visibility = View.VISIBLE
            chronometer.base = SystemClock.elapsedRealtime()
            chronometer.start()
        } else {
            chronometer.visibility = View.GONE
        }

        val chip = findViewById<TextView>(R.id.statusChip)
        val tvSerial = findViewById<TextView>(R.id.tvSerialValue)
        val tvImei = findViewById<TextView>(R.id.tvImeiValue)
        val tvImei2 = findViewById<TextView>(R.id.tvImei2Value)
        val tvModel = findViewById<TextView>(R.id.tvModelValue)
        val tvResult = findViewById<TextView>(R.id.tvResult)

        val imei2Row = findViewById<View>(R.id.imei2Row)
        val tvStatusValue = findViewById<TextView>(R.id.tvStatusValue)

        val tvObservedFailuresValue = findViewById<TextView>(R.id.tvObservedFailuresValue)

        val qaObsRow = findViewById<View>(R.id.qaObsRow)
        val tvQaObservationsValue = findViewById<TextView>(R.id.tvQaObservationsValue)

        val qaRejectCountRow = findViewById<View>(R.id.qaRejectCountRow)
        val tvQaRejectCountValue = findViewById<TextView>(R.id.tvQaRejectCountValue)
        val qaConflictRow = findViewById<View>(R.id.qaConflictRow)
        val tvQaConflictItems = findViewById<TextView>(R.id.tvQaConflictItems)

        // Nuevos campos de técnicos
        val finalDiagnosisRow = findViewById<View>(R.id.finalDiagnosisRow)
        val tvFinalDiagnosisValue = findViewById<TextView>(R.id.tvFinalDiagnosisValue)
        val receivedByRow = findViewById<View>(R.id.receivedByRow)
        val tvReceivedByValue = findViewById<TextView>(R.id.tvReceivedByValue)
        val pretestByRow = findViewById<View>(R.id.pretestByRow)
        val tvPretestByValue = findViewById<TextView>(R.id.tvPretestByValue)
        val cleanedByRow = findViewById<View>(R.id.cleanedByRow)
        val tvCleanedByValue = findViewById<TextView>(R.id.tvCleanedByValue)
        val repairTechnicianRow = findViewById<View>(R.id.repairTechnicianRow)
        val tvRepairTechnicianValue = findViewById<TextView>(R.id.tvRepairTechnicianValue)
        val programmedByRow = findViewById<View>(R.id.programmedByRow)
        val tvProgrammedByValue = findViewById<TextView>(R.id.tvProgrammedByValue)
        val batteryTestedByRow = findViewById<View>(R.id.batteryTestedByRow)
        val tvBatteryTestedByValue = findViewById<TextView>(R.id.tvBatteryTestedByValue)
        val qaPerformedByRow = findViewById<View>(R.id.qaPerformedByRow)
        val tvQaPerformedByValue = findViewById<TextView>(R.id.tvQaPerformedByValue)
        val dismantledByRow = findViewById<View>(R.id.dismantledByRow)
        val tvDismantledByValue = findViewById<TextView>(R.id.tvDismantledByValue)

        val btnComplete = findViewById<Button>(R.id.btnComplete)
        val btnChangeState = findViewById<Button>(R.id.btnChangeState)
        val btnFaltaRepuesto = findViewById<Button>(R.id.btnFaltaRepuesto)
        val btnEscanearPlaca = findViewById<Button>(R.id.btnEscanearPlaca)
        val btnPrintLabel = findViewById<Button>(R.id.btnPrintLabel)
        val btnPrintConfig = findViewById<Button>(R.id.btnPrintConfig)
        val btnTakePhoto = findViewById<Button>(R.id.btnTakePhoto)

        val failureObsContainer = findViewById<View>(R.id.failureObsContainer)
        val btnFailureObs = findViewById<Button>(R.id.btnFailureObs)
        val tvFailureObs = findViewById<TextView>(R.id.tvFailureObs)

        serial = intent.getStringExtra(EXTRA_SERIAL)?.trim().orEmpty()
        refreshRepuestosPorSerial()
        val role = intent.getStringExtra(EXTRA_ROLE)?.trim().orEmpty()
        previousTechnicianValue = intent.getStringExtra(EXTRA_PREVIOUS_TECH)
        val isRevisionInicial = role == ROLE_REVISION_INICIAL
        val isQa = role == ROLE_QA
        val isRecovery = role == ROLE_RECOVERY
        val isVerificarApps = role == ROLE_VERIFICAR_APPS
        val isProgramador = role == ROLE_PROGRAMADOR
        val isLimpieza    = role == ROLE_LIMPIEZA
        val isReparacion  = role == ROLE_REPARACION
        if (isReparacion) { refreshMochila(); com.enofir.tecnicos_app.core.FotosRepuestos.refresh(this) }
        // Rol Film (17-12-2026): ve cuántos films le quedan en SU mochila.
        val isFilm = role == "Film"
        if (isFilm) {
            val tvMochilaFilm = findViewById<TextView>(R.id.tvMochilaFilm)
            tvMochilaFilm.visibility = View.VISIBLE
            tvMochilaFilm.text = "Consultando tu mochila..."
            refreshMochila { consultada ->
                tvMochilaFilm.text = com.enofir.tecnicos_app.core.FilmEnMochila.texto(consultada, mochilaSaldo)
            }
        }

        // Serie de la placa principal (15-12-2026, pedido de los técnicos): se escanea con la terminal
        // abierta, desde este botón, y viaja con el cierre. Voluntaria en Reparación y en Recovery.
        if (isReparacion || isRecovery) {
            fun pintarBotonPlaca() {
                btnEscanearPlaca.text = if (seriePlacaEscrita.isBlank()) "ESCANEAR PLACA"
                    else "PLACA: $seriePlacaEscrita (tocar para cambiar)"
            }
            btnEscanearPlaca.visibility = View.VISIBLE
            pintarBotonPlaca()
            btnEscanearPlaca.setOnClickListener {
                pedirSeriePlaca(onAtras = {}) { pintarBotonPlaca() }
            }
        }

        // Recovery views
        val recoveryContainer = findViewById<View>(R.id.recoveryContainer)
        val btnSelectRecoveredParts = findViewById<Button>(R.id.btnSelectRecoveredParts)
        val tvRecoveredParts = findViewById<TextView>(R.id.tvRecoveredParts)

        tvSerial.text = serial

        // Defaults UI
        tvImei.text = "-"
        tvImei2.text = "-"
        tvModel.text = "-"
        imei2Row.visibility = View.GONE
        tvStatusValue.text = "-"
        tvObservedFailuresValue.text = "-"

        qaObsRow.visibility = View.GONE
        tvQaObservationsValue.text = "-"

        qaRejectCountRow.visibility = View.GONE
        tvQaRejectCountValue.text = "-"

        // Ocultar nuevos campos inicialmente
        finalDiagnosisRow.visibility = View.GONE
        receivedByRow.visibility = View.GONE
        pretestByRow.visibility = View.GONE
        cleanedByRow.visibility = View.GONE
        repairTechnicianRow.visibility = View.GONE
        programmedByRow.visibility = View.GONE
        batteryTestedByRow.visibility = View.GONE
        qaPerformedByRow.visibility = View.GONE
        dismantledByRow.visibility = View.GONE

        btnChangeState.isEnabled = false
        btnChangeState.text = "Cambiar estado"

        StatusChip.apply(chip, ChipState.OK, "LISTO")
        tvResult.text = ""

        // Foto: disponible para todos los roles
        btnTakePhoto.setOnClickListener {
            val intent = android.content.Intent(this, PhotoCaptureActivity::class.java)
            intent.putExtra(PhotoCaptureActivity.EXTRA_SERIAL, serial)
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_PHOTO)
        }

        // Reintento de verificación E2E (Feature 3): re-ejecuta la última acción no confirmada
        findViewById<Button>(R.id.btnRetry).setOnClickListener {
            val action = pendingRetryAction
            hideRetry()
            action?.invoke()
        }

        if (isRevisionInicial) {
            failureObsContainer.visibility = View.GONE
            btnComplete.text = "Enviar a reparación técnica"
            btnChangeState.text = "Irreparable"
            btnChangeState.isEnabled = true
            btnChangeState.alpha = 1.0f
        } else if (isQa) {
            failureObsContainer.visibility = View.GONE
            recoveryContainer.visibility = View.GONE
            btnComplete.text = "APROBAR TERMINAL"
            btnComplete.isEnabled = false
            btnChangeState.text = "RECHAZAR TERMINAL"
            // Botones de impresión se muestran solo para N910 (ver lookup)

            // Imprimir etiqueta ZPL
            btnPrintLabel.setOnClickListener {
                btnPrintLabel.isEnabled = false
                StatusChip.apply(chip, ChipState.PROCESSING, "PROCESANDO")
                tvResult.text = "Obteniendo etiqueta..."

                val lsMm = PrintConfigStore.getLsMmForApi(this)

                ApiClient.printLabel(serial, lsMm = lsMm).enqueue(object : Callback<PrintLabelResponse> {

                    override fun onResponse(call: Call<PrintLabelResponse>, response: Response<PrintLabelResponse>) {
                        val body = response.body()

                        if (!response.isSuccessful || body == null) {
                            StatusChip.apply(chip, ChipState.ERROR, "ERROR")
                            val raw = response.errorBody()?.string()?.trim().orEmpty()
                            val msg = if (raw.isNotEmpty()) raw else "Error en respuesta"
                            tvResult.text = "HTTP ${response.code()} - $msg"
                            btnPrintLabel.isEnabled = true
                            return
                        }

                        if (!body.ok || body.zpl.isNullOrEmpty()) {
                            StatusChip.apply(chip, ChipState.ERROR, "ERROR")
                            tvResult.text = body.message ?: "No se pudo generar etiqueta"
                            btnPrintLabel.isEnabled = true
                            return
                        }

                        tvResult.text = "Enviando a impresora..."
                        sendZplToPrinter(body.zpl, chip, tvResult, btnPrintLabel)
                    }

                    override fun onFailure(call: Call<PrintLabelResponse>, t: Throwable) {
                        StatusChip.apply(chip, ChipState.ERROR, "ERROR")
                        tvResult.text = "Falla de conexión: ${t.message}"
                        btnPrintLabel.isEnabled = true
                    }
                })
            }

            // Configurar impresión
            btnPrintConfig.setOnClickListener {
                showPrintConfigDialog()
            }
        } else if (isRecovery) {
            failureObsContainer.visibility = View.GONE
            recoveryContainer.visibility = View.VISIBLE
            btnComplete.text = "PROCESAR TERMINAL"
            btnChangeState.text = "REVERTIR ESTADO"

            // Solo selecciona y muestra. (Camino A: se envía en MODIFY al completar)
            btnSelectRecoveredParts.setOnClickListener {
                val sortedIndices = recoveredPartsOptions.indices
                    .sortedByDescending { i ->
                        val part = recoveredPartsOptions[i]
                        part.usageCount ?: getPartUsageCount(part.sfId ?: part.pn)
                    }
                val sortedItems: Array<CharSequence> = sortedIndices.map { recoveredPartsOptions[it].name }.toTypedArray()
                val sortedSelected = BooleanArray(sortedIndices.size) { pos -> recoveredPartsSelected.getOrElse(sortedIndices[pos]) { false } }

                val dialog = AlertDialog.Builder(this)
                    .setTitle("Seleccionar repuestos recuperados")
                    .setMultiChoiceItems(sortedItems, sortedSelected) { _, which, checked ->
                        sortedSelected[which] = checked
                    }
                    .setPositiveButton("Aceptar") { d, _ ->
                        d.dismiss()
                        sortedIndices.forEachIndexed { sortPos, origIdx ->
                            recoveredPartsSelected[origIdx] = sortedSelected[sortPos]
                        }
                        renderRecoveredPartsText(tvRecoveredParts)
                    }
                    .setNegativeButton("Cancelar") { d, _ -> d.dismiss() }
                    .create()

                dialog.show()
            }
        } else if (isVerificarApps) {
            failureObsContainer.visibility = View.GONE
            recoveryContainer.visibility = View.GONE
            btnComplete.text = "APPS OK"
            btnChangeState.text = "SIN APPS"
        } else if (isProgramador) {
            failureObsContainer.visibility = View.GONE
            recoveryContainer.visibility = View.GONE
            btnComplete.text = "PROGRAMAR TERMINAL"
            btnChangeState.text = "RECHAZAR TERMINAL"
            btnChangeState.isEnabled = true
            btnChangeState.alpha = 1.0f
        } else if (isLimpieza) {
            failureObsContainer.visibility = View.GONE
            recoveryContainer.visibility = View.GONE
            btnComplete.text = "LIMPIEZA COMPLETADA"
            btnChangeState.text = "RECHAZAR TERMINAL"
            btnChangeState.isEnabled = true
            btnChangeState.alpha = 1.0f
        } else if (isReparacion) {
            failureObsContainer.visibility = View.GONE
            recoveryContainer.visibility = View.GONE
            btnComplete.text = "REPARAR TERMINAL"
            btnChangeState.text = "CAMBIAR ESTADO"
            btnFaltaRepuesto.visibility = View.VISIBLE

            btnFaltaRepuesto.setOnClickListener {
                // Catálogo de repuestos según modelo (mismo que Reparación)
                val parts = repairedPartsOptions
                val sortedIndices = parts.indices.sortedByDescending { i ->
                    parts[i].usageCount ?: getPartUsageCount(parts[i].sfId ?: parts[i].pn)
                }
                val sortedItems = sortedIndices.map { parts[it].name }.toTypedArray<CharSequence>()
                val selected = BooleanArray(sortedItems.size) { false }

                val dialog = AlertDialog.Builder(this)
                    .setTitle("Repuestos faltantes")
                    .setMultiChoiceItems(sortedItems, selected) { _, which, checked ->
                        selected[which] = checked
                    }
                    .setPositiveButton("Confirmar") { d, _ ->
                        d.dismiss()
                        val chosenNames = sortedIndices
                            .filterIndexed { pos, _ -> selected[pos] }
                            .map { parts[it].name }

                        if (chosenNames.isEmpty()) {
                            AlertDialog.Builder(this)
                                .setTitle("Falta seleccionar")
                                .setMessage("Seleccioná al menos un repuesto.")
                                .setPositiveButton("OK", null)
                                .show()
                            return@setPositiveButton
                        }

                        val commentsText = "Esperando repuesto: ${chosenNames.joinToString(", ")}"

                        AlertDialog.Builder(this)
                            .setTitle("Confirmar")
                            .setMessage("Se cambiará el subestado a \"Esperando repuesto\".\n\n$commentsText")
                            .setPositiveButton("Aceptar") { _, _ ->
                                // Ruteo por la verificación E2E (mismo camino que el resto de los MODIFY)
                                executeChangeStatus(
                                    serial = serial,
                                    newStatus = currentStatus ?: "Reparación Técnica",
                                    chip = chip,
                                    tvResult = tvResult,
                                    tvStatusValue = tvStatusValue,
                                    btnChangeState = btnChangeState,
                                    finishOnSuccess = true,
                                    substatus = "Esperando repuesto",
                                    comments = commentsText
                                )
                            }
                            .setNegativeButton("Cancelar", null)
                            .show()
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            }
        } else if (isFilm) {
            failureObsContainer.visibility = View.GONE
            recoveryContainer.visibility = View.GONE
            btnComplete.text = "APLICAR FILM"
            btnChangeState.text = "CAMBIAR ESTADO"
        } else {
            failureObsContainer.visibility = View.GONE
            recoveryContainer.visibility = View.GONE
            btnComplete.text = "FINALIZAR PROCESO"
            btnChangeState.text = "CAMBIAR ESTADO"
        }

        // ===== LOOKUP =====
        if (serial.isNotEmpty()) {
            tvResult.text = "Cargando info..."
            ApiClient.lookup(serial).enqueue(object : Callback<TerminalLookupResponse> {

                override fun onResponse(call: Call<TerminalLookupResponse>, response: Response<TerminalLookupResponse>) {
                    val body = response.body()

                    if (!response.isSuccessful || body == null) {
                        tvResult.text = "No se pudo cargar info (HTTP ${response.code()})"
                        return
                    }

                    if (!body.ok || body.data == null) {
                        val msg = body.message?.trim().orEmpty()
                        val code = body.errorCode?.trim().orEmpty()
                        tvResult.text = when {
                            msg.isNotEmpty() && code.isNotEmpty() -> "$msg ($code)"
                            msg.isNotEmpty() -> msg
                            code.isNotEmpty() -> "Lookup error ($code)"
                            else -> "Lookup error"
                        }
                        return
                    }

                    val data = body.data
                    val asset = data.asset
                    val cs = data.cs

                    val imei = asset?.imei?.trim().takeIf { present(it) }
                        ?: data.imei?.trim().takeIf { present(it) }
                    tvImei.text = imei ?: "-"

                    val imei2 = asset?.imei2?.trim().takeIf { present(it) }
                        ?: data.imei2?.trim().takeIf { present(it) }

                    if (imei2 != null) {
                        imei2Row.visibility = View.VISIBLE
                        tvImei2.text = imei2
                    } else {
                        imei2Row.visibility = View.GONE
                    }

                    val modelRaw = asset?.productName?.trim().takeIf { present(it) } ?: "-"
                    tvModel.text = computeModelLabel(modelRaw, imei2)
                    currentModelRaw = modelRaw

                    // Guardar accountName para IrreparableChecker
                    currentAccountName = cs?.accountName?.trim()

                    // Mostrar botones de impresión solo para QA si el serial está en la VM
                    if (isQa) {
                        ApiClient.vmCheck(serial).enqueue(object : Callback<VmCheckResponse> {
                            override fun onResponse(call: Call<VmCheckResponse>, response: Response<VmCheckResponse>) {
                                if (response.isSuccessful && response.body()?.exists == true) {
                                    btnPrintLabel.visibility = View.VISIBLE
                                    btnPrintConfig.visibility = View.VISIBLE
                                }
                            }
                            override fun onFailure(call: Call<VmCheckResponse>, t: Throwable) {
                                // Sin conexión o error: dejar botones ocultos
                            }
                        })
                    }

                    val status = cs?.status?.trim().takeIf { present(it) }
                    tvStatusValue.text = status ?: "-"
                    currentStatus = status

                    val observedFailures = cs?.failureObservations?.trim().takeIf { present(it) }
                    tvObservedFailuresValue.text = observedFailures ?: "-"
                    revisionInicialFailures = observedFailures
                        ?.split(",", ";", "+")
                        ?.map { it.trim() }
                        ?.filter { it.isNotEmpty() }
                        ?: emptyList()

                    val qaObsRaw = cs?.qaObservations?.trim()
                    if (present(qaObsRaw)) {
                        qaObsRow.visibility = View.VISIBLE
                        tvQaObservationsValue.text = qaObsRaw!!.replace(";", ", ")
                    } else {
                        qaObsRow.visibility = View.GONE
                        tvQaObservationsValue.text = "-"
                    }

                    val qaRejectCount = cs?.qaRejectCount
                    qaRejectCountDelCaso = qaRejectCount ?: 0
                    if (qaRejectCount != null && qaRejectCount > 0) {
                        qaRejectCountRow.visibility = View.VISIBLE
                        tvQaRejectCountValue.text = qaRejectCount.toString()
                    } else {
                        qaRejectCountRow.visibility = View.GONE
                        tvQaRejectCountValue.text = "-"
                    }

                    // Mostrar campos de técnicos si tienen valor
                    cs?.finalDiagnosis?.trim()?.takeIf { present(it) }?.let {
                        finalDiagnosisRow.visibility = View.VISIBLE
                        tvFinalDiagnosisValue.text = it
                    }
                    cs?.receivedBy?.trim()?.takeIf { present(it) }?.let {
                        receivedByRow.visibility = View.VISIBLE
                        tvReceivedByValue.text = it
                    }
                    cs?.pretestReviewedBy?.trim()?.takeIf { present(it) }?.let {
                        pretestByRow.visibility = View.VISIBLE
                        tvPretestByValue.text = it
                    }
                    cs?.cleanedBy?.trim()?.takeIf { present(it) }?.let {
                        cleanedByRow.visibility = View.VISIBLE
                        tvCleanedByValue.text = it
                    }
                    cs?.repairTechnician?.trim()?.takeIf { present(it) }?.let {
                        repairTechnicianRow.visibility = View.VISIBLE
                        tvRepairTechnicianValue.text = it
                    }
                    cs?.programmedBy?.trim()?.takeIf { present(it) }?.let {
                        programmedByRow.visibility = View.VISIBLE
                        tvProgrammedByValue.text = it
                    }
                    cs?.batteryTestedBy?.trim()?.takeIf { present(it) }?.let {
                        batteryTestedByRow.visibility = View.VISIBLE
                        tvBatteryTestedByValue.text = it
                    }
                    cs?.qaPerformedBy?.trim()?.takeIf { present(it) }?.let {
                        qaPerformedByRow.visibility = View.VISIBLE
                        tvQaPerformedByValue.text = it
                    }
                    cs?.dismantledBy?.trim()?.takeIf { present(it) }?.let {
                        dismantledByRow.visibility = View.VISIBLE
                        tvDismantledByValue.text = it
                    }

                    if (isQa) {
                        // N910 → solo firmware, llave y limpieza (sin apps)
                        // N950 y otros → los 4 campos
                        val isN910 = currentModelRaw.trim().equals("N910", ignoreCase = true)

                        val missing = mutableListOf<String>()
                        if (!isN910 && cs?.appOk != true)    missing.add("Faltan apps")
                        if (cs?.firmwareOk != true)          missing.add("Falta firmware")
                        if (cs?.llaveOk != true)             missing.add("Falta llave")
                        if (!present(cs?.cleanedBy))         missing.add("Falta limpieza")

                        if (missing.isEmpty()) {
                            qaValidationPassed = true
                            btnComplete.isEnabled = true
                            qaConflictRow.visibility = View.GONE
                        } else {
                            qaValidationPassed = false
                            btnComplete.isEnabled = false
                            StatusChip.apply(chip, ChipState.ERROR, "CONFLICTO")
                            qaConflictRow.visibility = View.VISIBLE
                            tvQaConflictItems.text = missing.joinToString("\n") { "- $it" }
                            tvResult.text = "No se puede aprobar: faltan campos requeridos."

                            if (!qaConflictNotified) {
                                qaConflictNotified = true
                                ApiClient.qaNotify(serial, missing).enqueue(object : Callback<TerminalEventResponse> {
                                    override fun onResponse(call: Call<TerminalEventResponse>, response: Response<TerminalEventResponse>) {}
                                    override fun onFailure(call: Call<TerminalEventResponse>, t: Throwable) {}
                                })
                            }
                        }
                    }

                    csId = cs?.id
                    declaredParts = RepuestosDeclarados.parse(cs?.declaredParts)
                    if (!isQa || qaValidationPassed) tvResult.text = ""
                    if (isQa) btnChangeState.isEnabled = true  // RECHAZAR siempre habilitado al cargar
                    else if (status != null && !isVerificarApps) btnChangeState.isEnabled = true
                    if (isVerificarApps) btnChangeState.isEnabled = true
                }

                override fun onFailure(call: Call<TerminalLookupResponse>, t: Throwable) {
                    tvResult.text = "No se pudo cargar info: ${t.message}"
                }
            })
        }
        // ===== FIN LOOKUP =====

        // ===== CAMBIAR ESTADO =====
        btnChangeState.setOnClickListener {
            // SIN APPS: envía COMPLETE con role "Verificar Apps"
            if (isVerificarApps) {
                btnChangeState.isEnabled = false
                btnComplete.isEnabled = false
                StatusChip.apply(chip, ChipState.PROCESSING, "PROCESANDO")
                tvResult.text = "Enviando SIN APPS..."

                ApiClient.complete(serial, role, null, appOk = false, technicianName = getTechnicianNameFromJwt()).enqueue(object : Callback<TerminalEventResponse> {
                    override fun onResponse(call: Call<TerminalEventResponse>, response: Response<TerminalEventResponse>) {
                        val body = response.body()
                        if (!response.isSuccessful || body == null) {
                            StatusChip.apply(chip, ChipState.ERROR, "ERROR")
                            val raw = response.errorBody()?.string()?.trim().orEmpty()
                            tvResult.text = "HTTP ${response.code()} - ${if (raw.isNotEmpty()) raw else "Error en respuesta"}"
                            btnChangeState.isEnabled = true
                            btnComplete.isEnabled = true
                            return
                        }
                        if (body.ok) {
                            StatusChip.apply(chip, ChipState.OK, "OK")
                            tvResult.text = "Datos enviados correctamente. ${body.message}"
                            HistoryStore.add(
                                this@TerminalDetailsActivity,
                                HistoryEntry(
                                    ts = System.currentTimeMillis(),
                                    serial = serial,
                                    role = role,
                                    action = "SIN_APPS",
                                    ok = true,
                                    message = body.message,
                                    startTs = startTimestamp
                                )
                            )
                            setResult(Activity.RESULT_OK)
                            finish()
                        } else {
                            StatusChip.apply(chip, ChipState.ERROR, "ERROR")
                            tvResult.text = body.message ?: "Error"
                            btnChangeState.isEnabled = true
                            btnComplete.isEnabled = true
                        }
                    }
                    override fun onFailure(call: Call<TerminalEventResponse>, t: Throwable) {
                        StatusChip.apply(chip, ChipState.ERROR, "ERROR")
                        tvResult.text = "Falla de conexión: ${t.message}"
                        btnChangeState.isEnabled = true
                        btnComplete.isEnabled = true
                    }
                })
                return@setOnClickListener
            }

            // Programador / Limpieza: rechazo con catálogo de fallas → initialDiagnosis
            if (isProgramador || isLimpieza) {
                showRejectWithFailuresDialog { failures, destStatus, destSubstatus ->
                    val rejectionStr = "Rechazado por: ${failures.joinToString(", ")}"
                    AlertDialog.Builder(this)
                        .setTitle("Confirmar rechazo")
                        .setMessage(
                            "$rejectionStr\n\nEnviar a: $destStatus" +
                            if (destSubstatus != null) " ($destSubstatus)" else ""
                        )
                        .setPositiveButton("Confirmar") { _, _ ->
                            executeChangeStatus(
                                serial = serial,
                                newStatus = destStatus,
                                chip = chip,
                                tvResult = tvResult,
                                tvStatusValue = tvStatusValue,
                                btnChangeState = btnChangeState,
                                finishOnSuccess = true,
                                substatus = destSubstatus,
                                initialDiagnosis = listOf(rejectionStr)
                            )
                        }
                        .setNegativeButton("Cancelar", null)
                        .show()
                }
                return@setOnClickListener
            }

            val fromStatus = currentStatus
            if (fromStatus == null) {
                tvResult.text = "No se puede cambiar: estado actual desconocido."
                return@setOnClickListener
            }

            if (isRevisionInicial) {
                showFailureTreeDialog(
                    title = "Seleccionar fallas (obligatorio)",
                    positiveLabel = "Continuar",
                    showPlacaDanada = true,
                    requireSelection = true,
                    irreparableOnly = true
                ) { selectedFallas ->
                    AlertDialog.Builder(this)
                        .setTitle("Confirmar cambio a Irreparable")
                        .setMessage(
                            "Razón: ${selectedFallas.joinToString(", ")}\n\n" +
                                    "¿Estás seguro que querés marcar este terminal como Irreparable?"
                        )
                        .setPositiveButton("Aceptar") { _, _ ->
                            executeChangeStatus(
                                serial = serial,
                                newStatus = STATUS_IRREPARABLE,
                                chip = chip,
                                tvResult = tvResult,
                                tvStatusValue = tvStatusValue,
                                btnChangeState = btnChangeState,
                                finishOnSuccess = true,
                                substatus = null,
                                failureObservations = selectedFallas
                            )
                        }
                        .setNegativeButton("Cancelar", null)
                        .show()
                }
            } else {
                val statusOptions = StatusCatalog.OPTIONS
                if (statusOptions.isEmpty()) {
                    tvResult.text = "No hay estados disponibles para cambiar."
                    return@setOnClickListener
                }

                val items: Array<CharSequence> = statusOptions.toTypedArray()

                AlertDialog.Builder(this)
                    .setTitle("Seleccionar nuevo estado")
                    .setItems(items) { _, which ->
                        val newStatus = statusOptions[which]

                        fun runModifyThenMaybeReject(resolvedSubstatus: String?, resolvedFailures: List<String>?) {
                            val confirmMsg = buildString {
                                append("¿Estás seguro que vas a cambiar este terminal de estado \"$fromStatus\" a \"$newStatus\"?")
                                if (resolvedSubstatus != null) append("\n\nSubestado: $resolvedSubstatus")
                                if (!resolvedFailures.isNullOrEmpty()) append("\n\nFallas: ${resolvedFailures.joinToString(", ")}")
                            }

                            fun doModifyThenMaybeReject(qaObsForMdw: String?, qaObsForUi: String?) {
                                val isIrreparable = newStatus == STATUS_IRREPARABLE
                                // Revisión Inicial → FailureObservations__c; otros roles → InitialDiagnosis__c
                                val irreparableUsesFailureObs = isIrreparable && role == ROLE_REVISION_INICIAL
                                executeChangeStatus(
                                    serial = serial,
                                    newStatus = newStatus,
                                    chip = chip,
                                    tvResult = tvResult,
                                    tvStatusValue = tvStatusValue,
                                    btnChangeState = btnChangeState,
                                    finishOnSuccess = false,
                                    substatus = resolvedSubstatus,
                                    failureObservations = if (irreparableUsesFailureObs) resolvedFailures else if (isIrreparable) null else resolvedFailures,
                                    initialDiagnosis = if (isIrreparable && !irreparableUsesFailureObs) resolvedFailures else null,
                                    saveHistory = !isQa,
                                    // La serie escaneada con ESCANEAR PLACA también viaja al cambiar de estado (Irreparable, etc.).
                                    mainBoardSerial = seriePlacaEscrita.takeIf { PlacaPrincipal.serieValida(it) },
                                    onOk = {
                                        if (isQa && qaObsForMdw != null) {
                                            executeRejectQa(
                                                serial = serial,
                                                qaObsStringForMdw = qaObsForMdw,
                                                chip = chip,
                                                tvResult = tvResult,
                                                btnChangeState = btnChangeState,
                                                onSuccess = {
                                                    val destAbrev = when (newStatus) {
                                                        StatusCatalog.REVISION_INICIAL -> "R.I."
                                                        StatusCatalog.REPARACION_TECNICA -> "Rep."
                                                        StatusCatalog.LIMPIEZA -> "Lim."
                                                        StatusCatalog.TESTEO -> "Testeo"
                                                        StatusCatalog.IRREPARABLE -> "Irrep."
                                                        else -> newStatus
                                                    }
                                                    HistoryStore.add(
                                                        this@TerminalDetailsActivity,
                                                        HistoryEntry(
                                                            ts = System.currentTimeMillis(),
                                                            serial = serial,
                                                            role = role,
                                                            action = "REJECT",
                                                            ok = true,
                                                            message = buildString {
                                                                append("Rechazada: $destAbrev")
                                                                if (resolvedSubstatus != null) append(" | Sub: $resolvedSubstatus")
                                                                if (!resolvedFailures.isNullOrEmpty()) append(" | Fallas: ${resolvedFailures.joinToString(", ")}")
                                                                if (qaObsForUi != null) append(" | ObsQA: $qaObsForUi")
                                                            },
                                                            startTs = startTimestamp
                                                        )
                                                    )
                                                    setResult(Activity.RESULT_OK)
                                                    finish()
                                                }
                                            )
                                        } else {
                                            setResult(Activity.RESULT_OK)
                                            finish()
                                        }
                                    }
                                )
                            }

                            if (isQa) {
                                showQaRejectDialog { qaObsForMdw, qaObsForUi ->
                                    AlertDialog.Builder(this)
                                        .setTitle("Confirmar cambio de estado")
                                        .setMessage(confirmMsg)
                                        .setPositiveButton("Aceptar") { _, _ -> doModifyThenMaybeReject(qaObsForMdw, qaObsForUi) }
                                        .setNegativeButton("Cancelar", null)
                                        .show()
                                }
                            } else {
                                AlertDialog.Builder(this)
                                    .setTitle("Confirmar cambio de estado")
                                    .setMessage(confirmMsg)
                                    .setPositiveButton("Aceptar") { _, _ -> doModifyThenMaybeReject(null, null) }
                                    .setNegativeButton("Cancelar", null)
                                    .show()
                            }
                        }

                        if (newStatus == STATUS_REPARACION_TECNICA) {
                            showSubstatusDialogForReparacionTecnica { mdwSubstatus, _ ->
                                runModifyThenMaybeReject(resolvedSubstatus = mdwSubstatus, resolvedFailures = null)
                            }
                            return@setItems
                        }

                        if (newStatus == STATUS_IRREPARABLE) {
                            showFailureObsDialogForIrreparable { failures ->
                                runModifyThenMaybeReject(resolvedSubstatus = null, resolvedFailures = failures)
                            }
                            return@setItems
                        }

                        runModifyThenMaybeReject(resolvedSubstatus = null, resolvedFailures = null)
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            }
        }
        // ===== FIN CAMBIAR ESTADO =====

        // ===== COMPLETE =====
        btnComplete.setOnClickListener {
            if (serial.isEmpty() || role.isEmpty()) {
                StatusChip.apply(chip, ChipState.ERROR, "ERROR")
                tvResult.text = "Faltan datos (serial/role)."
                return@setOnClickListener
            }

            // Reparación: Form 1 (fallas) → Form 2 (repuestos) → COMPLETE
            if (isReparacion) {
                if (csId.isNullOrBlank()) {
                    StatusChip.apply(chip, ChipState.ERROR, "ERROR")
                    tvResult.text = "No se pudo obtener el ID del caso de SF. Reiniciá la pantalla."
                    return@setOnClickListener
                }

                // Form 1: fallas encontradas
                showRepairFallasDialog { nuevasFallas ->
                    // Form 2: repuestos utilizados -> confirmar fallas sin su repuesto -> COMPLETE.
                    // Las decisiones de «Descartar falla» se conservan si el técnico vuelve a los repuestos,
                    // salvo que ahora haya elegido la pieza: entonces la falla vuelve a ser válida.
                    val descartadas = mutableListOf<FallasSinRepuesto.Pendiente>()
                    fun pedirRepuestos() {
                        showRepairPartsDialog(nuevasFallas) { selected, _ ->
                            val sinPieza = FallasSinRepuesto.detectar(
                                CatalogsStore.failureParts, revisionInicialFailures, nuevasFallas, selected,
                            )
                            descartadas.retainAll { d -> sinPieza.any { it.falla == d.falla } }
                            val pendientes = sinPieza.filter { p -> descartadas.none { it.falla == p.falla } }
                            confirmarFallasSinRepuesto(
                                pendientes,
                                onDescartar = { descartadas.add(it) },
                                onRegistrarRepuesto = { pedirRepuestos() },
                            ) {
                                // Serie de la placa principal: voluntaria (técnicos, 15-12-2026). Se escanea con
                                // el botón ESCANEAR PLACA mientras la terminal está abierta; al cerrar no se pregunta.
                                run {
                                    val seriePlaca = seriePlacaEscrita.takeIf { PlacaPrincipal.serieValida(it) }
                                    val envio = FallasSinRepuesto.aplicar(nuevasFallas, descartadas)
                                    val nowTs = System.currentTimeMillis()
                                    val totalSeconds = ((nowTs - startTimestamp) / 1000).toInt()
                                    val repairTime = "%02d:%02d:%02d".format(totalSeconds / 3600, (totalSeconds % 3600) / 60, totalSeconds % 60)

                                    fun cerrarReparacion(abrio: Boolean?) {
                                        executeComplete(
                                            serial, role, chip, tvResult, btnComplete,
                                            spareParts = selected.ifEmpty { null },
                                            caseId = csId,
                                            repairTime = repairTime,
                                            initialDiagnosis = envio.initialDiagnosis.ifEmpty { null },
                                            discardedFailures = envio.discardedFailures.ifEmpty { null },
                                            mainBoardSerial = seriePlaca,
                                            abrioTerminal = abrio
                                        )
                                    }

                                    // Terminal que volvió de un rechazo de QA: ¿la abriste? Si sí, firmware, llave y
                                    // apps vuelven a no OK (21-12-2026). Con la placa ya escaneada se da por abierta.
                                    when (ReaperturaTerminal.decidir(qaRejectCountDelCaso, seriePlaca != null)) {
                                        ReaperturaTerminal.Decision.NO_APLICA -> cerrarReparacion(null)
                                        ReaperturaTerminal.Decision.ABRIO -> cerrarReparacion(true)
                                        ReaperturaTerminal.Decision.PREGUNTAR -> AlertDialog.Builder(this)
                                            .setTitle("¿Abriste la terminal?")
                                            .setMessage("QA la rechazó. Si la abriste, tiene que volver a pasar por firmware, llaves y apps antes de QA.")
                                            .setCancelable(false)
                                            .setPositiveButton("Sí, la abrí") { _, _ -> cerrarReparacion(true) }
                                            .setNegativeButton("No la abrí") { _, _ -> cerrarReparacion(false) }
                                            .setNeutralButton("Volver", null)
                                            .show()
                                    }
                                }
                            }
                        }
                    }
                    pedirRepuestos()
                }
                return@setOnClickListener
            }

            // Recovery (Camino A): MODIFY + recoveredParts + technicianName (OBLIGATORIO)
            if (isRecovery) {
                val selectedParts = getSelectedRecoveredParts()
                val recoveredPartsStr = if (selectedParts.isEmpty()) "" else {
                    selectedParts.joinToString("; ").let {
                        if (it.length > 500) it.take(500) else it
                    }
                }

                // Irreparable: la serie de la placa principal se carga con ESCANEAR PLACA (opcional).
                fun procesarRecovery(seriePlaca: String?) {
                    executeChangeStatus(
                        serial = serial,
                        newStatus = STATUS_PENDIENTE_FACTURACION,
                        chip = chip,
                        tvResult = tvResult,
                        tvStatusValue = tvStatusValue,
                        btnChangeState = btnChangeState,
                        finishOnSuccess = true,
                        substatus = null,
                        failureObservations = null,
                        recoveredParts = recoveredPartsStr,
                        technicianNameRequired = true,
                        mainBoardSerial = seriePlaca
                    )
                }
                // Opcional (dueño, 16-12-2026): ya no se pide. Si el técnico la cargó con el botón, viaja.
                procesarRecovery(seriePlacaEscrita.takeIf { PlacaPrincipal.serieValida(it) })
                return@setOnClickListener
            }

            // Programador (carga de firmwares)
            if (isProgramador) {
                val session = SessionManager(this)
                val doFirmware = session.isProgrammerFirmware()
                val doLlaves = session.isProgrammerLlaves()
                if (!doFirmware && !doLlaves) {
                    AlertDialog.Builder(this)
                        .setTitle("Configuración incompleta")
                        .setMessage("No tenés ningún tipo de programación configurado en Ajustes.")
                        .setPositiveButton("OK", null)
                        .show()
                    return@setOnClickListener
                }
                executeComplete(
                    serial, role, chip, tvResult, btnComplete,
                    firmwareOk = if (doFirmware) true else null,
                    llaveOk    = if (doLlaves)   true else null
                )
                return@setOnClickListener
            }

            if (isRevisionInicial) {
                showFailureTreeDialog(
                    title = "Fallas encontradas (obligatorio)",
                    positiveLabel = "Enviar a reparación",
                    showPlacaDanada = false,
                    requireSelection = true,
                    // Pre-test reporta fallas de LLEGADA: la matriz las acota.
                    corresponden = FailureMatrix.diagnostico(ROLE_REVISION_INICIAL)
                ) { observations ->
                    // Form 2: versión de firmware → COMPLETE (el booleano va como firmwareBelow230 → Comentarios__c en SF)
                    val proceedWithFirmware = {
                        showFirmwareVersionDialog { firmwareBelow230 ->
                            executeComplete(
                                serial, role, chip, tvResult, btnComplete,
                                observations,
                                firmwareBelow230 = firmwareBelow230
                            )
                        }
                    }
                    if (IrreparableChecker.isIrreparable(observations, currentAccountName)) {
                        AlertDialog.Builder(this)
                            .setTitle("Advertencia: Terminal potencialmente irreparable")
                            .setMessage(
                                "Las fallas seleccionadas indican que este terminal podría ser irreparable:\n\n" +
                                        "${observations.joinToString(", ")}\n\n" +
                                        "¿Estás seguro que querés enviarlo a reparación técnica en lugar de marcarlo como Irreparable?"
                            )
                            .setPositiveButton("Sí, enviar a reparación") { _, _ -> proceedWithFirmware() }
                            .setNegativeButton("Cancelar", null)
                            .show()
                    } else {
                        proceedWithFirmware()
                    }
                }
                return@setOnClickListener
            }

            if (isQa) {
                if (!qaValidationPassed) {
                    StatusChip.apply(chip, ChipState.ERROR, "CONFLICTO")
                    tvResult.text = "No se puede aprobar: faltan campos requeridos."
                    return@setOnClickListener
                }
                executeComplete(serial, role, chip, tvResult, btnComplete)
                return@setOnClickListener
            }

            val observations = null
            executeComplete(serial, role, chip, tvResult, btnComplete, observations)
        }
        // ===== FIN COMPLETE =====
    }
}
