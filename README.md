# Videos Livianos

App para Android que descarga un video desde su enlace y lo deja listo para mandar por Discord o WhatsApp.

**[Descargar la app](../../releases/latest/download/VideosLivianos.apk)** (Android 10 o más nuevo, 64 bits)

## Cómo se usa

1. En YouTube, TikTok, Instagram o Facebook tocá **Compartir** y elegí **Videos Livianos**. También podés copiar el enlace y pegarlo.
2. Elegí Discord o WhatsApp.
3. Cuando la V se llena, tocá **Compartir**.

También abre videos que ya estén en el celular: tocá el ícono de la claqueta, o compartilos desde la galería. Sirve para lo que no se puede bajar con el enlace, como Reddit o las historias de Instagram.

Para grabar la pantalla, tocá **Grabar pantalla**: elegís si va tu voz y el sonido del celular, y mientras grabás queda una solapa traslúcida al costado con pausa y detener.

Con la tijera podés quedarte con un pedazo, antes de bajar el video o después.

| Destino  | Peso máximo |
|----------|-------------|
| Discord  | 19 MB       |
| WhatsApp | 60 MB       |

Si el video ya entra en ese peso, se guarda sin recomprimir.

## Cómo funciona

- [yt-dlp](https://github.com/yt-dlp/yt-dlp) descarga el video. Cada versión de la app incluye la última oficial, verificada al compilar; la app no baja programas por su cuenta.
- [FFmpeg](https://ffmpeg.org) lo comprime en dos pasadas. Calcula la calidad según la duración: *bits disponibles / segundos*.
- [youtubedl-android](https://github.com/yausername/youtubedl-android) permite usar los dos dentro de la app.
- La tipografía es [Archivo](https://github.com/Omnibus-Type/Archivo), con licencia OFL.

El código está en `app/src/main/java`. GitHub Actions compila el APK con cada cambio.

## Uso responsable

Usala con videos propios, de licencia libre o con permiso de su autor. Respetá las condiciones de cada plataforma.
