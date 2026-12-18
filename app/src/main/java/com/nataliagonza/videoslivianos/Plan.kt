package com.nataliagonza.videoslivianos

/** Calidad elegida para que el video entre en el límite (kbps de video, kbps de audio, resolución). */
data class Plan(val video: Int, val audio: Int, val alto: Int) {

    /** Achica el lado más corto (sirve para videos verticales) y limita a 30 cuadros por segundo. */
    fun filtro() = "scale='if(gt(iw,ih),-2,trunc(min(iw,$alto)/2)*2)':" +
        "'if(gt(iw,ih),trunc(min(ih,$alto)/2)*2,-2)',fps='min(30,source_fps)'"

    companion object {
        private const val VIDEO_MAXIMO = 2500

        /** bitrate = bits disponibles / segundos. Se usa el 96% para dejar margen. */
        fun calcular(limite: Long, segundos: Double): Plan? {
            val total = (limite * 8 / segundos / 1000 * 0.96).coerceAtMost(100_000.0).toInt()
            val audio = when {
                total >= 900 -> 128
                total >= 450 -> 96
                total >= 300 -> 64
                else -> 48
            }
            val video = (total - audio).coerceAtMost(VIDEO_MAXIMO)
            val alto = when {
                video >= 1100 -> 720
                video >= 500 -> 480
                video >= 220 -> 360
                video >= 100 -> 240
                else -> return null
            }
            return Plan(video, audio, alto)
        }
    }
}
