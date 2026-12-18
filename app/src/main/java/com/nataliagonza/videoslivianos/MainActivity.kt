package com.nataliagonza.videoslivianos

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private lateinit var raiz: FrameLayout
    private lateinit var historial: Historial
    private var busqueda: Motor? = null

    // Partes de la pantalla de progreso, para actualizarlas sin volver a dibujar todo
    private var progreso: Progreso? = null
    private class Progreso(val v: VistaV, val numero: TextView, val pasos: LinearLayout, var paso: Paso?)

    override fun onCreate(guardado: Bundle?) {
        super.onCreate(guardado)
        historial = Historial(applicationContext)
        raiz = FrameLayout(this)
        setContentView(raiz)
        if (guardado == null) recibir(intent)
    }

    override fun onNewIntent(nuevo: Intent) {
        super.onNewIntent(nuevo)
        recibir(nuevo)
    }

    override fun onStart() {
        super.onStart()
        historial.depurar()
        Tablero.oyente = ::dibujar
        dibujar(Tablero.estado)
    }

    override fun onStop() {
        Tablero.oyente = null
        super.onStop()
    }

    @Deprecated("Alcanza para una sola pantalla")
    override fun onBackPressed() {
        when (Tablero.estado) {
            is Estado.Inicio, is Estado.Trabajando -> moveTaskToBack(true)
            else -> inicio()
        }
    }

    // ---------- Acciones ----------

    private fun recibir(i: Intent) {
        if (i.action == Intent.ACTION_SEND) i.getStringExtra(Intent.EXTRA_TEXT)?.let(::buscar)
    }

    private fun inicio() {
        busqueda?.cancelar()
        busqueda = null
        Tablero.poner(Estado.Inicio)
    }

    private fun buscar(texto: String) {
        if (Tablero.estado is Estado.Trabajando) return
        // TikTok y otras comparten texto más enlace: me quedo con el enlace
        val url = Regex("https?://\\S+").find(texto)?.value
        if (url == null) {
            Toast.makeText(this, "Copiá un enlace", Toast.LENGTH_SHORT).show()
            return
        }
        busqueda?.cancelar()
        val motor = Motor(applicationContext)
        busqueda = motor
        Tablero.poner(Estado.Buscando(url))
        thread {
            val resultado = try {
                Estado.Elegir(motor.previsualizar(url))
            } catch (_: InterruptedException) {
                null
            } catch (e: Falla) {
                Estado.Error(e.message!!, e.detalle, url)
            } catch (e: Exception) {
                Estado.Error("Algo falló", e.stackTraceToString(), url)
            }
            runOnUiThread { if (busqueda === motor && resultado != null) Tablero.poner(resultado) }
        }
    }

    private fun pegar() {
        val texto = getSystemService(ClipboardManager::class.java).primaryClip
            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        buscar(texto)
    }

    private fun descargar(previa: Previa, destino: Destino) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        Tablero.poner(Estado.Trabajando(previa, Paso.BAJAR, 0f))
        DescargaService.empezar(this, previa, destino)
    }

    private fun instalada(d: Destino) = d.paquetes.firstOrNull {
        try {
            packageManager.getPackageInfo(it, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    private fun compartir(v: Guardado) {
        val envio = Intent(Intent.ACTION_SEND).setType("video/mp4")
            .putExtra(Intent.EXTRA_STREAM, v.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        envio.clipData = ClipData.newRawUri("", v.uri)
        try {
            startActivity(Intent(envio).setPackage(instalada(v.destino) ?: throw IllegalStateException()))
        } catch (_: Exception) {
            startActivity(Intent.createChooser(envio, null))
        }
    }

    private fun reproducir(v: Guardado) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(v.uri, "video/mp4")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) {
            Toast.makeText(this, "Está en tu galería", Toast.LENGTH_SHORT).show()
        }
    }

    private fun borrar(v: Guardado) {
        AlertDialog.Builder(this).setMessage("¿Borrar el video?")
            .setPositiveButton("Borrar") { _, _ ->
                historial.borrar(v)
                inicio()
            }
            .setNegativeButton("No", null).show()
    }

    // ---------- Pantallas ----------

    private fun dibujar(e: Estado) {
        val actual = progreso
        if (e is Estado.Trabajando && actual != null) {
            actualizar(actual, e)
            return
        }
        progreso = null
        raiz.removeAllViews()
        raiz.addView(when (e) {
            is Estado.Inicio -> pantallaInicio()
            is Estado.Buscando -> pantallaBuscando(e)
            is Estado.Elegir -> pantallaElegir(e.previa)
            is Estado.Trabajando -> pantallaProgreso(e)
            is Estado.Listo -> pantallaListo(e.video)
            is Estado.Error -> pantallaError(e)
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun pantallaInicio(): View {
        val col = columna()
        col.addView(VistaV(this).apply { contentDescription = getString(R.string.app_name) }, caja(MATCH_PARENT, 140, 12))
        col.addView(campo(""), caja(MATCH_PARENT, 60, 32))
        val videos = historial.lista()
        videos.chunked(2).forEachIndexed { n, par ->
            val fila = LinearLayout(this)
            par.forEachIndexed { i, v -> fila.addView(tarjeta(v), peso().apply { if (i == 1) leftMargin = dp(14) }) }
            if (par.size == 1) fila.addView(View(this), peso().apply { leftMargin = dp(14) })
            col.addView(fila, caja(MATCH_PARENT, WRAP_CONTENT, if (n == 0) 44 else 20))
        }
        return ScrollView(this).apply { isFillViewport = true; addView(col) }
    }

    private fun tarjeta(v: Guardado): View = columna(0).apply {
        isClickable = true
        contentDescription = "${v.titulo}, ${megas(v.peso)} megas, ${v.destino.nombre}"
        setOnClickListener { Tablero.poner(Estado.Listo(v)) }
        addView(FrameLayout(context).apply {
            addView(foto(historial.imagen(v)), FrameLayout.LayoutParams(MATCH_PARENT, dp(94)))
            addView(FrameLayout(context).apply {
                setBackgroundColor(FONDO)
                addView(iconoDestino(v.destino), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            }, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.BOTTOM or Gravity.START))
        })
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(texto("${megas(v.peso)} MB", 15f, 700).apply { maxLines = 1 },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(boton(R.drawable.ic_compartir, "Compartir ${v.titulo}") { compartir(v) },
                LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(boton(R.drawable.ic_borrar, "Borrar ${v.titulo}") { borrar(v) },
                LinearLayout.LayoutParams(dp(48), dp(48)))
        })
    }

    private fun pantallaBuscando(e: Estado.Buscando): View = columna().apply {
        addView(campo(e.url), caja(MATCH_PARENT, 60, 12))
        addView(resorte())
        addView(VistaV(context).apply { latiendo = true; contentDescription = "Buscando el video" },
            caja(MATCH_PARENT, 200, 0))
        addView(resorte())
        addView(View(context), caja(MATCH_PARENT, 72, 0))
    }

    private fun pantallaElegir(p: Previa): View = columna().apply {
        addView(campo(p.url), caja(MATCH_PARENT, 60, 12))
        addView(FrameLayout(context).apply {
            addView(foto(p.imagen), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            if (p.segundos > 0) addView(texto(reloj(p.segundos), 15f, 700).apply {
                setBackgroundColor(FONDO)
                setPadding(dp(10), dp(4), dp(10), dp(4))
            }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.END))
        }, alBorde(28))
        addView(texto(p.titulo, 21f, 780, 110).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END },
            caja(MATCH_PARENT, WRAP_CONTENT, 16))
        addView(resorte())
        addView(LinearLayout(context).apply {
            Destino.values().forEachIndexed { i, d ->
                addView(columna(0).apply {
                    gravity = Gravity.CENTER
                    background = panel()
                    isClickable = true
                    contentDescription = "${d.nombre}, hasta ${d.megas} megas"
                    setOnClickListener { descargar(p, d) }
                    addView(iconoDestino(d), LinearLayout.LayoutParams(dp(60), dp(60)))
                    addView(texto(d.nombre, 18f, 800, 112), caja(WRAP_CONTENT, WRAP_CONTENT, 12))
                    addView(texto("${d.megas} MB", 16f, 400, color = SUAVE), caja(WRAP_CONTENT, WRAP_CONTENT, 4))
                }, LinearLayout.LayoutParams(0, dp(176), 1f).apply { if (i == 1) leftMargin = dp(14) })
            }
        }, caja(MATCH_PARENT, WRAP_CONTENT, 16, 24))
    }

    private fun pantallaProgreso(e: Estado.Trabajando): View {
        val v = VistaV(this).apply { poner(0f, false) }
        val numero = texto("0%", 76f, 880, 120).apply { gravity = Gravity.CENTER; fontFeatureSettings = "tnum" }
        val pasos = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val col = columna().apply {
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(foto(e.previa.imagen), LinearLayout.LayoutParams(dp(100), dp(56)))
                addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                addView(boton(R.drawable.ic_cerrar, "Cancelar") { DescargaService.cancelar() })
            })
            addView(v, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(32) })
            addView(numero, caja(MATCH_PARENT, WRAP_CONTENT, 24))
            addView(pasos, caja(MATCH_PARENT, 56, 40, 24))
        }
        progreso = Progreso(v, numero, pasos, null).also { actualizar(it, e) }
        return col
    }

    private fun actualizar(p: Progreso, e: Estado.Trabajando) {
        p.v.poner(e.avance)
        p.numero.text = "${(e.avance * 100).toInt()}%"
        if (p.paso == e.paso) return
        p.paso = e.paso
        p.pasos.removeAllViews()
        listOf(R.drawable.ic_bajar to "Descargar", R.drawable.ic_comprimir to "Comprimir",
            R.drawable.ic_listo to "Guardar").forEachIndexed { i, (icono, nombre) ->
            val hecho = i < e.paso.ordinal
            val ahora = i == e.paso.ordinal
            if (i > 0) p.pasos.addView(View(this).apply { setBackgroundColor(if (i <= e.paso.ordinal) ROSA else LINEA) },
                LinearLayout.LayoutParams(0, dp(4), 1f).apply { leftMargin = dp(8); rightMargin = dp(8) })
            p.pasos.addView(icono(icono, if (ahora) FONDO else if (hecho) ROSA else SUAVE).apply {
                contentDescription = nombre
                setPadding(dp(14), dp(14), dp(14), dp(14))
                if (ahora) setBackgroundColor(ROSA)
            }, LinearLayout.LayoutParams(dp(56), dp(56)))
        }
    }

    private fun pantallaListo(v: Guardado): View = columna().apply {
        addView(LinearLayout(context).apply {
            addView(boton(R.drawable.ic_volver, "Volver") { inicio() })
        })
        addView(FrameLayout(context).apply {
            contentDescription = "Reproducir ${v.titulo}"
            setOnClickListener { reproducir(v) }
            addView(foto(historial.imagen(v)), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_reproducir)
                setPadding(dp(18), dp(18), dp(18), dp(18))
                background = Trapecio(dp(9).toFloat())
            }, FrameLayout.LayoutParams(dp(72), dp(72), Gravity.CENTER))
        }, alBorde(16))
        val bajo = v.peso < v.pesoOriginal * 0.97
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            if (bajo) {
                addView(texto(megas(v.pesoOriginal), 26f, 850, 114, SUAVE))
                addView(icono(R.drawable.ic_flecha, ROSA), LinearLayout.LayoutParams(0, dp(32), 1f))
            }
            addView(texto(megas(v.peso), 56f, 850, 114))
            addView(texto(" MB", 26f, 850, 114))
        }, caja(MATCH_PARENT, WRAP_CONTENT, 36))
        if (bajo) addView(LinearLayout(context).apply {
            setBackgroundColor(LINEA)
            val parte = v.peso.toFloat() / v.pesoOriginal
            addView(View(context).apply { setBackgroundColor(ROSA) }, LinearLayout.LayoutParams(0, MATCH_PARENT, parte))
            addView(View(context), LinearLayout.LayoutParams(0, MATCH_PARENT, 1 - parte))
        }, caja(MATCH_PARENT, 12, 16))
        addView(resorte())
        addView(LinearLayout(context).apply {
            addView(boton(R.drawable.ic_borrar, "Borrar") { borrar(v) }.apply { background = panel() },
                LinearLayout.LayoutParams(dp(84), dp(84)).apply { rightMargin = dp(14) })
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER
                background = Trapecio(dp(20).toFloat())
                isClickable = true
                contentDescription = "Compartir"
                setOnClickListener { compartir(v) }
                addView(icono(R.drawable.ic_compartir, FONDO), LinearLayout.LayoutParams(dp(34), dp(34)))
                addView(texto("Compartir", 22f, 820, 112, FONDO), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                    .apply { leftMargin = dp(14) })
            }, LinearLayout.LayoutParams(0, dp(84), 1f))
        }, caja(MATCH_PARENT, WRAP_CONTENT, 16, 24))
    }

    private fun pantallaError(e: Estado.Error): View = columna().apply {
        gravity = Gravity.CENTER_HORIZONTAL
        addView(LinearLayout(context).apply { addView(boton(R.drawable.ic_volver, "Volver") { inicio() }) })
        addView(resorte())
        addView(icono(R.drawable.ic_cerrar, ROSA), LinearLayout.LayoutParams(dp(120), dp(120)))
        addView(texto(e.mensaje, 26f, 820, 112).apply { gravity = Gravity.CENTER }, caja(MATCH_PARENT, WRAP_CONTENT, 24))
        addView(resorte())
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER
            if (e.url != null) addView(boton(R.drawable.ic_reintentar, "Reintentar") { buscar(e.url) }.apply {
                setBackgroundColor(ROSA)
                setColorFilter(FONDO)
            }, LinearLayout.LayoutParams(dp(84), dp(84)))
            if (e.detalle.isNotBlank()) addView(boton(R.drawable.ic_copiar, "Copiar el error") {
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Error", "${e.mensaje}\n${e.url}\n${e.detalle}"))
                Toast.makeText(context, "Error copiado", Toast.LENGTH_SHORT).show()
            }, LinearLayout.LayoutParams(dp(84), dp(84)).apply { leftMargin = dp(14) })
        }, caja(MATCH_PARENT, WRAP_CONTENT, 16, 24))
    }

    // ---------- Piezas ----------

    private fun campo(valor: String): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = panel()
        setPadding(dp(2), dp(2), dp(2), dp(2))
        addView(icono(R.drawable.ic_enlace, SUAVE), LinearLayout.LayoutParams(dp(26), dp(26)).apply { leftMargin = dp(12) })
        val entrada = EditText(context).apply {
            setText(valor)
            hint = "Enlace"
            setHintTextColor(SUAVE)
            estilo(this, 16f, 400, 100, CLARO)
            background = null
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, _, _ -> buscar(text.toString()); true }
            // El cursor aparece recién al tocar el campo
            isFocusable = valor.isEmpty()
            isFocusableInTouchMode = valor.isEmpty()
        }
        addView(entrada, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        if (valor.isEmpty()) addView(boton(R.drawable.ic_pegar, "Pegar enlace") {
            if (entrada.text.isBlank()) pegar() else buscar(entrada.text.toString())
        }.apply { setBackgroundColor(ROSA); setColorFilter(FONDO) })
        else addView(boton(R.drawable.ic_cerrar, "Borrar enlace") { inicio() })
    }

    /** El ícono real de la app si está instalada; si no, uno propio. */
    private fun iconoDestino(d: Destino): ImageView {
        val real: Drawable? = instalada(d)?.let { packageManager.getApplicationIcon(it) }
        return if (real != null) ImageView(this).apply { setImageDrawable(real) } else icono(d.icono, ROSA)
    }

    private fun icono(recurso: Int, color: Int) = ImageView(this).apply {
        setImageResource(recurso)
        setColorFilter(color)
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    private fun boton(recurso: Int, nombre: String, accion: () -> Unit) = icono(recurso, CLARO).apply {
        contentDescription = nombre
        minimumWidth = dp(56)
        minimumHeight = dp(56)
        scaleType = ImageView.ScaleType.CENTER
        isClickable = true
        isFocusable = true
        setOnClickListener { accion() }
    }

    private fun foto(imagen: Bitmap?) = ImageView(this).apply {
        setBackgroundColor(PANEL)
        scaleType = ImageView.ScaleType.CENTER_CROP
        imagen?.let { setImageBitmap(it) }
    }

    private fun texto(contenido: String, medida: Float, grosor: Int, ancho: Int = 100, color: Int = CLARO) =
        TextView(this).apply { text = contenido; estilo(this, medida, grosor, ancho, color) }

    private fun estilo(t: TextView, medida: Float, grosor: Int, ancho: Int, color: Int) {
        t.textSize = medida
        t.setTextColor(color)
        t.typeface = resources.getFont(R.font.archivo)
        t.fontVariationSettings = "'wght' $grosor, 'wdth' $ancho"
    }

    private fun panel() = GradientDrawable().apply { setColor(PANEL); setStroke(dp(2), LINEA) }

    private fun columna(margen: Int = 24) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        clipToPadding = false
        setPadding(dp(margen), dp(margen / 2), dp(margen), 0)
    }

    private fun resorte() = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, 0, 1f) }

    private fun peso() = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)

    private fun caja(ancho: Int, alto: Int, arriba: Int, abajo: Int = 0) = LinearLayout.LayoutParams(
        if (ancho > 0) dp(ancho) else ancho, if (alto > 0) dp(alto) else alto)
        .apply { topMargin = dp(arriba); bottomMargin = dp(abajo) }

    /** Imagen 16:9 que ocupa todo el ancho, por encima del margen de la columna. */
    private fun alBorde(arriba: Int): LinearLayout.LayoutParams {
        val ancho = resources.displayMetrics.widthPixels
        return LinearLayout.LayoutParams(ancho, ancho * 9 / 16).apply {
            topMargin = dp(arriba)
            leftMargin = -dp(24)
            rightMargin = -dp(24)
        }
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    private fun reloj(s: Int) = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
        else "%d:%02d".format(s / 60, s % 60)

    private fun megas(bytes: Long): String {
        val m = bytes / 1e6
        return if (m >= 10) "%.0f".format(m) else "%.1f".format(Locale("es", "AR"), m)
    }
}
