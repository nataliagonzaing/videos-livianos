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
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import android.provider.MediaStore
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
    private var soloFavoritos = false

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
        when {
            Tablero.estado is Estado.Inicio && soloFavoritos -> filtrar(false)
            Tablero.estado is Estado.Recortar ->
                Tablero.poner(Estado.Listo((Tablero.estado as Estado.Recortar).video))
            Tablero.estado is Estado.Cortar -> volverAElegir((Tablero.estado as Estado.Cortar).previa)
            Tablero.estado is Estado.Inicio || Tablero.estado is Estado.Trabajando ||
                Tablero.estado is Estado.Grabando || Tablero.estado is Estado.Guardando -> moveTaskToBack(true)
            else -> inicio()
        }
    }

    // ---------- Acciones ----------

    private fun recibir(i: Intent) {
        if (i.action == GrabacionService.DETENER) {
            GrabacionService.mandar(this, GrabacionService.DETENER)
            return
        }
        if (i.action != Intent.ACTION_SEND) return
        @Suppress("DEPRECATION")
        val video = i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        if (video != null && i.type?.startsWith("video/") == true) abrirDelCelular(video)
        else i.getStringExtra(Intent.EXTRA_TEXT)?.let(::buscar)
    }

    /** Abre el selector de Android: la app recibe solo el video elegido, sin pedir permiso a la galería. */
    private fun elegirDelCelular() {
        val clasico = Intent(Intent.ACTION_GET_CONTENT).setType("video/*").addCategory(Intent.CATEGORY_OPENABLE)
        val selector = if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES).setType("video/*") else clasico
        try {
            startActivityForResult(selector, ELEGIR)
        } catch (_: Exception) {
            startActivityForResult(clasico, ELEGIR)
        }
    }

    @Deprecated("Alcanza para una sola pantalla")
    override fun onActivityResult(pedido: Int, resultado: Int, datos: Intent?) {
        super.onActivityResult(pedido, resultado, datos)
        if (pedido == ELEGIR && resultado == RESULT_OK) datos?.data?.let(::abrirDelCelular)
        if (pedido == CAPTURA) {
            if (resultado != RESULT_OK || datos == null) return
            GrabacionService.empezar(this, resultado, datos, grabarVoz, grabarSonido, grabarDestino)
            // Vuelve a la pantalla de inicio del celular, para grabar lo que quieras
            moveTaskToBack(true)
        }
    }

    // ---------- Grabar pantalla ----------

    private val opciones get() = getSharedPreferences("grabar", MODE_PRIVATE)
    private var grabarVoz: Boolean
        get() = opciones.getBoolean("voz", true)
        set(v) = opciones.edit().putBoolean("voz", v).apply()
    private var grabarSonido: Boolean
        get() = opciones.getBoolean("sonido", false)
        set(v) = opciones.edit().putBoolean("sonido", v).apply()
    private var grabarDestino: Destino
        get() = Destino.valueOf(opciones.getString("destino", Destino.DISCORD.name)!!)
        set(v) = opciones.edit().putString("destino", v.name).apply()

    private fun abrirGrabar() {
        when {
            GrabacionService.grabadora != null -> Tablero.poner(Estado.Grabando)
            Tablero.estado is Estado.Trabajando -> Toast.makeText(this, "Esperá a que termine", Toast.LENGTH_SHORT).show()
            else -> Tablero.poner(Estado.Grabar)
        }
    }

    /** Pide lo que falte, de a un paso: micrófono, solapa y, al final, la captura de Android. */
    private fun grabar(sinSolapa: Boolean = false) {
        if ((grabarVoz || grabarSonido) && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MICROFONO)
            return
        }
        pedirAvisos()
        if (!sinSolapa && !Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this)
                .setMessage("Para ver la solapa con pausa y detener encima de otras apps, habilitá \"Mostrar sobre otras apps\". Después volvé y tocá Grabar.")
                .setPositiveButton("Habilitar") { _, _ ->
                    try {
                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    } catch (_: Exception) {
                        grabar(true)
                    }
                }
                .setNegativeButton("Sin solapa") { _, _ -> grabar(true) }
                .show()
            return
        }
        if (!opciones.getBoolean("explicado", false)) {
            opciones.edit().putBoolean("explicado", true).apply()
            AlertDialog.Builder(this)
                .setMessage("Si en el próximo cartel elegís \"Una sola app\", la solapa no sale en el video. Con \"Pantalla completa\" se graba todo, también la solapa.")
                .setPositiveButton("Entendido") { _, _ -> grabar(true) }
                .show()
            return
        }
        startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), CAPTURA)
    }

    override fun onRequestPermissionsResult(pedido: Int, permisos: Array<out String>, resultados: IntArray) {
        super.onRequestPermissionsResult(pedido, permisos, resultados)
        if (pedido != MICROFONO) return
        if (resultados.firstOrNull() == PackageManager.PERMISSION_GRANTED) grabar()
        else Toast.makeText(this, "Sin permiso del micrófono, apagá Tu voz y Sonido", Toast.LENGTH_LONG).show()
    }

    /** "Mostrar toques" está en las opciones de desarrollador de Android: la app solo puede llevarte ahí. */
    private fun abrirToques() {
        val desarrollador = Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        if (desarrollador) {
            Toast.makeText(this, "Buscá \"Mostrar toques\" y activalo", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            return
        }
        AlertDialog.Builder(this)
            .setMessage("Primero hay que activar las opciones de desarrollador: en \"Información del teléfono\" tocá 7 veces \"Número de compilación\". Después volvé y tocá de nuevo Mostrar toques.")
            .setPositiveButton("Ir") { _, _ ->
                try { startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) } catch (_: Exception) {}
            }
            .setNegativeButton("Ahora no", null)
            .show()
    }

    private fun abrirDelCelular(uri: Uri) {
        enSegundoPlano("") { motor -> motor.traer(uri).let { Estado.Cortar(it, it.archivo!!) } }
    }

    /** Hace una tarea larga mientras la V late; si se cancela o empieza otra, descarta el resultado. */
    private fun enSegundoPlano(url: String, tarea: (Motor) -> Estado) {
        if (Tablero.estado is Estado.Trabajando) {
            Toast.makeText(this, "Esperá a que termine", Toast.LENGTH_SHORT).show()
            return
        }
        busqueda?.cancelar()
        val motor = Motor(applicationContext)
        busqueda = motor
        Tablero.poner(Estado.Buscando(url))
        val reintento = url.ifEmpty { null }
        thread {
            val resultado = try {
                tarea(motor)
            } catch (_: InterruptedException) {
                null
            } catch (e: Falla) {
                Estado.Error(e.message!!, e.detalle, reintento)
            } catch (e: Exception) {
                Estado.Error("Algo falló", e.stackTraceToString(), reintento)
            }
            runOnUiThread { if (busqueda === motor && resultado != null) Tablero.poner(resultado) }
        }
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
        val host = Uri.parse(url).host.orEmpty().lowercase()
        if (host.endsWith("instagram.com") && "/stories/" in url) {
            Tablero.poner(Estado.Afuera(url, "Instagram", "Instagram no deja bajar historias",
                "Si es tuya, guardala en Instagram. Después volvé y elegí el video"))
            return
        }
        enSegundoPlano(url) { motor ->
            try {
                Estado.Elegir(motor.previsualizar(url))
            } catch (e: Falla) {
                // Se intenta igual, por si algún día Reddit lo vuelve a permitir
                val bloqueado = e.message == Motor.PIDE_SESION
                if (bloqueado && (host.endsWith("reddit.com") || host.endsWith("redd.it")))
                    Estado.Afuera(url, "Reddit", "Reddit no deja bajarlo desde acá",
                        "En Reddit tocá Compartir y Descargar. Después volvé y elegí el video")
                else throw e
            }
        }
    }

    private fun filtrar(favoritos: Boolean) {
        soloFavoritos = favoritos
        dibujar(Tablero.estado)
    }

    private fun pegar() {
        val texto = getSystemService(ClipboardManager::class.java).primaryClip
            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        buscar(texto)
    }

    private fun pedirAvisos() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    /** Baja y comprime. Si ya se había bajado para recortar, usa ese archivo. */
    private fun descargar(previa: Previa, destino: Destino) {
        pedirAvisos()
        val bajado = previa.archivo?.takeIf { it.exists() }
        Tablero.poner(Estado.Trabajando(previa, if (bajado == null) Paso.BAJAR else Paso.COMPRIMIR, 0f))
        DescargaService.empezar(this, previa, destino, bajado?.let { Uri.fromFile(it) })
    }

    /** Baja el video sin guardarlo, para elegir el pedazo mirándolo. */
    private fun bajarParaCortar(previa: Previa) {
        val bajado = previa.archivo?.takeIf { it.exists() }
        if (bajado != null) {
            Tablero.poner(Estado.Cortar(previa, bajado))
            return
        }
        pedirAvisos()
        Tablero.poner(Estado.Trabajando(previa, Paso.BAJAR, 0f))
        DescargaService.empezar(this, previa, null)
    }

    private fun volverAElegir(previa: Previa) {
        previa.recorte = null
        // Un video del celular no tiene previsualización a la que volver
        if (previa.url.isEmpty()) inicio() else Tablero.poner(Estado.Elegir(previa))
    }

    private fun recortar(v: Guardado, recorte: Recorte) {
        val previa = Previa("", v.titulo, 0, historial.imagen(v)).apply { this.recorte = recorte }
        Tablero.poner(Estado.Trabajando(previa, Paso.COMPRIMIR, 0f))
        DescargaService.empezar(this, previa, v.destino, v.uri)
    }

    private fun duracion(uri: Uri): Int {
        val lector = MediaMetadataRetriever()
        return try {
            lector.setDataSource(this, uri)
            lector.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toIntOrNull() ?: 0
        } catch (_: Exception) {
            0
        } finally {
            lector.release()
        }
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
        // Muestra todas las apps: el destino elegido solo define el peso
        startActivity(Intent.createChooser(envio, null))
    }

    /** Solo si el reproductor propio no puede con el video. */
    private fun abrirAfuera(v: Guardado) {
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
            is Estado.Recortar -> pantallaRecortar(e)
            is Estado.Cortar -> pantallaCortar(e)
            is Estado.Afuera -> pantallaAfuera(e)
            is Estado.Grabar -> pantallaGrabar()
            is Estado.Grabando -> pantallaGrabando()
            is Estado.Guardando -> columna().apply {
                addView(resorte())
                addView(VistaV(context).apply { latiendo = true; contentDescription = "Guardando la grabación" },
                    caja(MATCH_PARENT, 200, 0))
                addView(resorte())
            }
            is Estado.Error -> pantallaError(e)
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun pantallaInicio(): View {
        val col = columna()
        col.addView(VistaV(this).apply { contentDescription = getString(R.string.app_name) }, caja(MATCH_PARENT, 140, 12))
        col.addView(LinearLayout(this).apply {
            addView(campo(""), LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(boton(R.drawable.ic_claqueta, "Elegir un video del celular") { elegirDelCelular() }
                .apply { background = panel() },
                LinearLayout.LayoutParams(dp(60), MATCH_PARENT).apply { leftMargin = dp(10) })
        }, caja(MATCH_PARENT, 60, 32))
        col.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(PANEL); setStroke(dp(2), ROSA) }
            isClickable = true
            contentDescription = "Grabar pantalla"
            setOnClickListener { abrirGrabar() }
            addView(icono(R.drawable.ic_grabar, ROSA), LinearLayout.LayoutParams(dp(26), dp(26)))
            addView(texto(if (GrabacionService.grabadora != null) "Grabando…" else "Grabar pantalla", 19f, 820, 112),
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(14) })
        }, caja(MATCH_PARENT, 72, 14))
        val todos = historial.lista()
        val videos = if (soloFavoritos) todos.filter { it.favorito } else todos
        if (todos.isNotEmpty()) col.addView(LinearLayout(this).apply {
            addView(pestana(R.drawable.ic_galeria, "Todos", !soloFavoritos) { filtrar(false) }, peso())
            addView(pestana(R.drawable.ic_estrella_llena, "Favoritos", soloFavoritos) { filtrar(true) }, peso())
        }, caja(MATCH_PARENT, WRAP_CONTENT, 28))
        if (todos.isNotEmpty() && videos.isEmpty()) {
            col.addView(resorte())
            col.addView(icono(R.drawable.ic_estrella, LINEA).apply { contentDescription = "Sin favoritos" },
                caja(MATCH_PARENT, 96, 24))
            col.addView(resorte())
        }
        videos.chunked(2).forEachIndexed { n, par ->
            val fila = LinearLayout(this)
            par.forEachIndexed { i, v -> fila.addView(tarjeta(v), peso().apply { if (i == 1) leftMargin = dp(14) }) }
            if (par.size == 1) fila.addView(View(this), peso().apply { leftMargin = dp(14) })
            col.addView(fila, caja(MATCH_PARENT, WRAP_CONTENT, if (todos.isNotEmpty() && n == 0) 20 else 16))
        }
        return ScrollView(this).apply { isFillViewport = true; addView(col) }
    }

    /** Filtro de la galería: un ícono con una línea rosa debajo cuando está elegido. */
    private fun pestana(recurso: Int, nombre: String, elegida: Boolean, accion: () -> Unit): View =
        columna(0).apply {
            contentDescription = nombre
            isSelected = elegida
            isClickable = true
            setOnClickListener { accion() }
            addView(icono(recurso, if (elegida) ROSA else SUAVE).apply { setPadding(0, dp(12), 0, dp(12)) },
                caja(MATCH_PARENT, 50, 0))
            addView(View(context).apply { setBackgroundColor(if (elegida) ROSA else LINEA) }, caja(MATCH_PARENT, 3, 0))
        }

    private fun estrella(v: Guardado): ImageView {
        fun pintar(e: ImageView) {
            e.setImageResource(if (v.favorito) R.drawable.ic_estrella_llena else R.drawable.ic_estrella)
            e.setColorFilter(if (v.favorito) ROSA else CLARO)
            e.contentDescription = if (v.favorito) "Sacar de favoritos" else "Agregar a favoritos"
        }
        val e = boton(R.drawable.ic_estrella, "") {}
        pintar(e)
        e.setOnClickListener {
            historial.marcar(v, !v.favorito)
            pintar(e)
            if (soloFavoritos && Tablero.estado is Estado.Inicio) dibujar(Tablero.estado)
        }
        return e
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
            addView(estrella(v).apply { setBackgroundColor(FONDO and 0xB0FFFFFF.toInt()) },
                FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END))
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
        addView(if (e.url.isEmpty()) LinearLayout(context).apply {
            gravity = Gravity.END
            addView(boton(R.drawable.ic_cerrar, "Cancelar") { inicio() })
        } else campo(e.url), caja(MATCH_PARENT, 60, 12))
        addView(resorte())
        addView(VistaV(context).apply { latiendo = true; contentDescription = "Buscando el video" },
            caja(MATCH_PARENT, 200, 0))
        addView(resorte())
        addView(View(context), caja(MATCH_PARENT, 72, 0))
    }

    private fun pantallaElegir(p: Previa): View = ScrollView(this).apply {
        isFillViewport = true
        addView(columnaElegir(p))
    }

    private fun columnaElegir(p: Previa): View = columna().apply {
        addView(campo(p.url), caja(MATCH_PARENT, 60, 12))
        addView(FrameLayout(context).apply {
            addView(foto(p.imagen), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            if (p.segundos > 0) addView(texto(reloj(p.segundos), 15f, 700).apply {
                setBackgroundColor(FONDO)
                setPadding(dp(10), dp(4), dp(10), dp(4))
            }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.END))
        }, alBorde(28))
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(texto(p.titulo, 21f, 780, 110).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(boton(R.drawable.ic_tijera, "Recortar") { bajarParaCortar(p) },
                LinearLayout.LayoutParams(dp(56), dp(56)).apply { leftMargin = dp(12) })
        }, caja(MATCH_PARENT, WRAP_CONTENT, 16))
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

    /** Barra de recorte con los dos tiempos y botones para ajustar de a poquito. */
    private fun panelRecorte(duracion: Int, inicial: Recorte, alCambiar: (Recorte, Int) -> Unit): View =
        columna(0).apply {
            val paso = if (duracion < 60_000) 500 else 1000
            fun tiempo(ms: Int) = reloj(ms / 1000) + if (duracion < 60_000) ",${ms % 1000 / 100}" else ""
            fun numero() = texto("", 17f, 750, 108).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                fontFeatureSettings = "tnum"
            }
            val desde = numero()
            val hasta = numero()
            fun escribir(r: Recorte) {
                desde.text = tiempo(r.inicio)
                hasta.text = tiempo(r.fin)
            }
            escribir(inicial)
            val barra = BarraRecorte(context, duracion, inicial) { r, ms ->
                escribir(r)
                alCambiar(r, ms)
            }
            addView(barra, caja(MATCH_PARENT, 56, 0))
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                val chico = { LinearLayout.LayoutParams(dp(44), dp(48)) }
                val ancho = { LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) }
                addView(boton(R.drawable.ic_menos, "Empezar antes") { barra.moverInicio(barra.recorte.inicio - paso) }, chico())
                addView(desde, ancho())
                addView(boton(R.drawable.ic_mas, "Empezar después") { barra.moverInicio(barra.recorte.inicio + paso) }, chico())
                addView(View(context).apply { setBackgroundColor(LINEA) }, LinearLayout.LayoutParams(dp(2), dp(24)))
                addView(boton(R.drawable.ic_menos, "Terminar antes") { barra.moverFin(barra.recorte.fin - paso) }, chico())
                addView(hasta, ancho())
                addView(boton(R.drawable.ic_mas, "Terminar después") { barra.moverFin(barra.recorte.fin + paso) }, chico())
            }, caja(MATCH_PARENT, WRAP_CONTENT, 4))
        }

    /** Recortar un video de la galería: guarda el pedazo como uno nuevo. */
    private fun pantallaRecortar(e: Estado.Recortar): View {
        val v = e.video
        val total = duracion(v.uri)
        return editor(v.uri, historial.imagen(v), total, e.recorte, { Tablero.poner(Estado.Listo(v)) },
            { e.recorte = it }, botonGrande(R.drawable.ic_tijera, "Recortar") {
                val elegido = e.recorte
                if (elegido == null || elegido == Recorte(0, total))
                    Toast.makeText(this, "Mové las puntas", Toast.LENGTH_SHORT).show()
                else recortar(v, elegido)
            })
    }

    /** Recortar un video recién bajado, antes de comprimirlo y guardarlo. */
    private fun pantallaCortar(e: Estado.Cortar): View {
        val uri = Uri.fromFile(e.archivo)
        val total = duracion(uri)
        return editor(uri, e.previa.imagen, total, e.previa.recorte, { volverAElegir(e.previa) },
            // De punta a punta es el video entero: así no se recomprime sin necesidad
            { e.previa.recorte = it.takeIf { r -> r != Recorte(0, total) } },
            LinearLayout(this).apply {
                Destino.values().forEachIndexed { i, d ->
                    addView(LinearLayout(context).apply {
                        gravity = Gravity.CENTER
                        background = panel()
                        isClickable = true
                        contentDescription = "${d.nombre}, hasta ${d.megas} megas"
                        setOnClickListener { descargar(e.previa, d) }
                        addView(iconoDestino(d), LinearLayout.LayoutParams(dp(44), dp(44)))
                        addView(texto("${d.megas} MB", 17f, 750, 108), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                            .apply { leftMargin = dp(12) })
                    }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { if (i == 1) leftMargin = dp(14) })
                }
            })
    }

    private fun editor(uri: Uri, imagen: Bitmap?, total: Int, previo: Recorte?, volver: () -> Unit,
                       alElegir: (Recorte) -> Unit, pie: View): View = columna().apply {
        addView(LinearLayout(context).apply { addView(boton(R.drawable.ic_volver, "Volver") { volver() }) })
        val inicial = previo ?: Recorte(0, total)
        val reproductor = Reproductor(context, uri, imagen) {
            Toast.makeText(context, "No puedo mostrar este video", Toast.LENGTH_SHORT).show()
        }
        reproductor.recortar(inicial, null)
        addView(reproductor, LinearLayout.LayoutParams(resources.displayMetrics.widthPixels, 0, 1f).apply {
            topMargin = dp(8)
            leftMargin = -dp(24)
            rightMargin = -dp(24)
        })
        if (total > 1000) addView(panelRecorte(total, inicial) { nuevo, momento ->
            alElegir(nuevo)
            reproductor.recortar(nuevo, momento)
        }, caja(MATCH_PARENT, WRAP_CONTENT, 12))
        addView(pie, caja(MATCH_PARENT, 84, 16, 24))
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
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(boton(R.drawable.ic_tijera, "Recortar") {
                if (duracion(v.uri) > 1500) Tablero.poner(Estado.Recortar(v))
                else Toast.makeText(context, "Es muy corto", Toast.LENGTH_SHORT).show()
            })
            addView(estrella(v))
        })
        // Usa todo el alto libre, así los videos verticales se ven completos
        addView(Reproductor(context, v.uri, historial.imagen(v)) { abrirAfuera(v) },
            LinearLayout.LayoutParams(resources.displayMetrics.widthPixels, 0, 1f).apply {
                topMargin = dp(8)
                leftMargin = -dp(24)
                rightMargin = -dp(24)
            })
        val bajo = v.peso < v.pesoOriginal * 0.97
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            if (bajo) {
                addView(texto(megas(v.pesoOriginal), 26f, 850, 114, SUAVE))
                addView(icono(R.drawable.ic_flecha, ROSA), LinearLayout.LayoutParams(0, dp(32), 1f))
            }
            addView(texto(megas(v.peso), 56f, 850, 114))
            addView(texto(" MB", 26f, 850, 114))
        }, caja(MATCH_PARENT, WRAP_CONTENT, 16))
        if (bajo) addView(LinearLayout(context).apply {
            setBackgroundColor(LINEA)
            val parte = v.peso.toFloat() / v.pesoOriginal
            addView(View(context).apply { setBackgroundColor(ROSA) }, LinearLayout.LayoutParams(0, MATCH_PARENT, parte))
            addView(View(context), LinearLayout.LayoutParams(0, MATCH_PARENT, 1 - parte))
        }, caja(MATCH_PARENT, 12, 16))
        addView(LinearLayout(context).apply {
            addView(boton(R.drawable.ic_borrar, "Borrar") { borrar(v) }.apply { background = panel() },
                LinearLayout.LayoutParams(dp(84), dp(84)).apply { rightMargin = dp(14) })
            addView(botonGrande(R.drawable.ic_compartir, "Compartir") { compartir(v) },
                LinearLayout.LayoutParams(0, dp(84), 1f))
        }, caja(MATCH_PARENT, WRAP_CONTENT, 16, 24))
    }

    private fun pantallaGrabar(): View = ScrollView(this).apply {
        isFillViewport = true
        addView(columna().apply {
            addView(LinearLayout(context).apply { addView(boton(R.drawable.ic_volver, "Volver") { inicio() }) })
            addView(texto("Grabar pantalla", 32f, 860, 118), caja(MATCH_PARENT, WRAP_CONTENT, 12))
            fun interruptor(recurso: Int, nombre: String, prendido: Boolean, cambiar: () -> Unit) = columna(0).apply {
                gravity = Gravity.CENTER
                isClickable = true
                isSelected = prendido
                contentDescription = "$nombre, ${if (prendido) "encendido" else "apagado"}"
                background = GradientDrawable().apply {
                    setColor(if (prendido) ROSA else PANEL)
                    setStroke(dp(2), if (prendido) ROSA else LINEA)
                }
                setOnClickListener { cambiar(); dibujar(Tablero.estado) }
                val color = if (prendido) FONDO else CLARO
                addView(icono(recurso, color), LinearLayout.LayoutParams(dp(38), dp(38)))
                addView(texto(nombre, 16f, 750, 108, color), caja(WRAP_CONTENT, WRAP_CONTENT, 8))
            }
            addView(LinearLayout(context).apply {
                addView(interruptor(R.drawable.ic_voz, "Tu voz", grabarVoz) { grabarVoz = !grabarVoz },
                    LinearLayout.LayoutParams(0, dp(124), 1f))
                addView(interruptor(R.drawable.ic_sonido, "Sonido", grabarSonido) { grabarSonido = !grabarSonido },
                    LinearLayout.LayoutParams(0, dp(124), 1f).apply { leftMargin = dp(12) })
            }, caja(MATCH_PARENT, WRAP_CONTENT, 24))
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = panel()
                isClickable = true
                contentDescription = "Mostrar toques"
                setOnClickListener { abrirToques() }
                setPadding(dp(16), 0, dp(16), 0)
                addView(icono(R.drawable.ic_toques, SUAVE), LinearLayout.LayoutParams(dp(30), dp(30)))
                addView(texto("Mostrar toques", 16f, 650), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                    .apply { leftMargin = dp(14) })
                addView(texto("Activar", 16f, 750, color = ROSA))
            }, caja(MATCH_PARENT, 64, 12))
            addView(LinearLayout(context).apply {
                Destino.values().forEachIndexed { i, d ->
                    val elegido = grabarDestino == d
                    addView(LinearLayout(context).apply {
                        gravity = Gravity.CENTER
                        isClickable = true
                        isSelected = elegido
                        contentDescription = "${d.nombre}, hasta ${d.megas} megas"
                        background = GradientDrawable().apply { setColor(PANEL); setStroke(dp(2), if (elegido) ROSA else LINEA) }
                        setOnClickListener { grabarDestino = d; dibujar(Tablero.estado) }
                        addView(iconoDestino(d), LinearLayout.LayoutParams(dp(28), dp(28)))
                        addView(texto("${d.megas} MB", 16f, 750), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                            .apply { leftMargin = dp(10) })
                    }, LinearLayout.LayoutParams(0, dp(64), 1f).apply { if (i == 1) leftMargin = dp(12) })
                }
            }, caja(MATCH_PARENT, WRAP_CONTENT, 24))
            addView(resorte())
            addView(botonGrande(R.drawable.ic_grabar, "Grabar") { grabar() }, caja(MATCH_PARENT, 96, 24, 24))
        })
    }

    /** Si abrís la app mientras grabás. */
    private fun pantallaGrabando(): View = columna().apply {
        gravity = Gravity.CENTER_HORIZONTAL
        val g = GrabacionService.grabadora
        if (g == null) {
            post { inicio() }
            return@apply
        }
        addView(resorte())
        val tiempo = texto(GrabacionService.reloj(g.segundos()), 76f, 880, 120).apply { fontFeatureSettings = "tnum" }
        val peso = texto("", 18f, 600, color = SUAVE)
        addView(icono(R.drawable.ic_grabar, ROSA), LinearLayout.LayoutParams(dp(28), dp(28)))
        addView(tiempo, caja(WRAP_CONTENT, WRAP_CONTENT, 12))
        addView(peso, caja(WRAP_CONTENT, WRAP_CONTENT, 4))
        val pausa = boton(R.drawable.ic_pausa, "Pausar") {}
        pausa.setOnClickListener { if (g.pausada) g.seguir() else g.pausar() }
        val tic = object : Runnable {
            override fun run() {
                if (GrabacionService.grabadora !== g) return
                tiempo.text = GrabacionService.reloj(g.segundos())
                peso.text = "%.1f MB de %d MB".format(Locale("es", "AR"), g.bytes / 1e6, GrabacionService.limite / 1_000_000)
                pausa.setImageResource(if (g.pausada) R.drawable.ic_grabar else R.drawable.ic_pausa)
                pausa.contentDescription = if (g.pausada) "Seguir" else "Pausar"
                postDelayed(this, 500)
            }
        }
        post(tic)
        addView(resorte())
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER
            addView(pausa.apply { background = panel() }, LinearLayout.LayoutParams(dp(84), dp(84)))
            addView(boton(R.drawable.ic_detener, "Detener") { GrabacionService.mandar(context, GrabacionService.DETENER) }
                .apply { setBackgroundColor(ROSA); setColorFilter(FONDO) },
                LinearLayout.LayoutParams(dp(84), dp(84)).apply { leftMargin = dp(16) })
        }, caja(MATCH_PARENT, WRAP_CONTENT, 16, 32))
    }

    private fun pantallaAfuera(e: Estado.Afuera): View = columna().apply {
        gravity = Gravity.CENTER_HORIZONTAL
        addView(LinearLayout(context).apply { addView(boton(R.drawable.ic_volver, "Volver") { inicio() }) },
            caja(MATCH_PARENT, WRAP_CONTENT, 0))
        addView(resorte())
        addView(icono(R.drawable.ic_claqueta, ROSA), LinearLayout.LayoutParams(dp(110), dp(110)))
        addView(texto(e.mensaje, 26f, 820, 112).apply { gravity = Gravity.CENTER }, caja(MATCH_PARENT, WRAP_CONTENT, 24))
        addView(texto(e.consejo, 17f, 450, color = SUAVE).apply { gravity = Gravity.CENTER },
            caja(MATCH_PARENT, WRAP_CONTENT, 12))
        addView(resorte())
        addView(botonGrande(R.drawable.ic_abrir, "Abrir ${e.pagina}") {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(e.url)))
            } catch (_: Exception) {
                Toast.makeText(context, "No pude abrirlo", Toast.LENGTH_SHORT).show()
            }
        }, caja(MATCH_PARENT, 84, 16))
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER
            background = panel()
            isClickable = true
            contentDescription = "Elegir video"
            setOnClickListener { elegirDelCelular() }
            addView(icono(R.drawable.ic_claqueta, CLARO), LinearLayout.LayoutParams(dp(28), dp(28)))
            addView(texto("Elegir video", 19f, 750, 108), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                .apply { leftMargin = dp(12) })
        }, caja(MATCH_PARENT, 72, 14, 24))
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

    private fun botonGrande(recurso: Int, nombre: String, accion: () -> Unit): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER
        background = Trapecio(dp(20).toFloat())
        isClickable = true
        contentDescription = nombre
        setOnClickListener { accion() }
        addView(icono(recurso, FONDO), LinearLayout.LayoutParams(dp(34), dp(34)))
        addView(texto(nombre, 22f, 820, 112, FONDO), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
            .apply { leftMargin = dp(14) })
    }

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

    private companion object {
        const val ELEGIR = 2
        const val CAPTURA = 3
        const val MICROFONO = 4
    }
}
