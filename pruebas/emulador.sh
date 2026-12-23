#!/usr/bin/env bash
# Recorre la app como una persona: comparte un enlace, elige Discord y espera el resultado.
set -u
APP=com.nataliagonza.videoslivianos
mkdir -p capturas servidor

foto() { adb exec-out screencap -p > "capturas/$1.png"; }
pantalla() { adb shell uiautomator dump /sdcard/v.xml >/dev/null 2>&1; adb exec-out cat /sdcard/v.xml; }
esperar() {  # $1 = texto buscado, $2 = segundos
  for _ in $(seq "$(($2 / 3))"); do
    X=$(pantalla)
    grep -q "$1" <<<"$X" && return 0
    # El emulador a veces muestra "no responde" en sus propias apps: se espera y se sigue
    if grep -q "isn.t responding" <<<"$X"; then
      c=$(tr '>' '\n' <<<"$X" | grep 'text="Wait"' | grep -oE 'bounds="[^"]+"' | head -1 | grep -oE '[0-9]+' | tr '\n' ' ')
      read -r a b x y <<<"$c"; [ -n "$y" ] && adb shell input tap $(((a + x) / 2)) $(((b + y) / 2))
    fi
    if grep -q "Copiar el error\|Reintentar" <<<"$X"; then break; fi
    sleep 3
  done
  foto "falla"; echo "No apareció: $1"; pantalla | grep -oE '(text|content-desc)="[^"]+"'
  adb logcat -d | grep -iE "AndroidRuntime|$APP" | tail -40
  return 1
}
tocar() {
  local c
  c=$(pantalla | tr '>' '\n' | grep "$1" | grep -oE 'bounds="[^"]+"' | head -1 | grep -oE '[0-9]+' | tr '\n' ' ')
  read -r a b x y <<<"$c"
  adb shell input tap $(((a + x) / 2)) $(((b + y) / 2))
}

# Video de prueba de 60 MB servido desde esta misma máquina
ffmpeg -v error -y -f lavfi -i "testsrc2=s=1280x720:r=60:d=60,noise=alls=25:allf=t" \
  -f lavfi -i "sine=d=60" -c:v libx264 -preset ultrafast -b:v 8M -c:a aac servidor/semaforo.mp4
python3 -m http.server 8000 -d servidor >/dev/null 2>&1 &

adb install -r app/build/outputs/apk/debug/app-debug.apk || exit 1
adb shell pm grant $APP android.permission.POST_NOTIFICATIONS
adb shell am start -W -n $APP/.MainActivity
esperar "Pegar enlace" 60 || exit 1
foto 1-inicio

adb shell "am start -a android.intent.action.SEND -t text/plain -n $APP/.MainActivity --es android.intent.extra.TEXT 'Mira http://10.0.2.2:8000/semaforo.mp4'"
sleep 2; foto 2-buscando
esperar "hasta 19 megas" 180 || exit 1
foto 3-previa
tocar "hasta 19 megas"
sleep 12; foto 4-progreso
esperar 'content-desc="Compartir"' 600 || exit 1
foto 5-listo
tocar 'content-desc="Volver"'; sleep 3; foto 6-historial
adb shell content query --uri content://media/external/video/media --projection _display_name:_size:relative_path

# Recorte antes de guardar: tiene que mostrar el video, dejar elegir y terminar bien
ffmpeg -v error -y -f lavfi -i "testsrc2=s=640x360:r=30:d=12" -f lavfi -i "sine=d=12" \
  -c:v libx264 -preset ultrafast -c:a aac servidor/corto.mp4
adb shell "am start -a android.intent.action.SEND -t text/plain -n $APP/.MainActivity --es android.intent.extra.TEXT 'http://10.0.2.2:8000/corto.mp4'"
esperar 'content-desc="Recortar"' 120 || exit 1
tocar 'content-desc="Recortar"'
esperar "Empezar después" 120 || exit 1
for _ in 1 2 3 4; do tocar "Empezar después"; done
esperar 'text="0:02,0"' 15 || exit 1
foto 8-recorte
tocar "hasta 19 megas"
esperar 'content-desc="Compartir"' 180 || exit 1
foto 9-recortado

# Un video que ya está en el celular: se abre directo para recortar o achicar
ID=$(adb shell content query --uri content://media/external/video/media --projection _id | grep -oE '_id=[0-9]+' | tail -1 | cut -d= -f2)
adb shell "am start -a android.intent.action.SEND -t video/mp4 -n $APP/.MainActivity --eu android.intent.extra.STREAM content://media/external/video/media/$ID"
esperar "Empezar después" 60 || exit 1
foto 10-del-celular
tocar "hasta 60 megas"
esperar 'content-desc="Compartir"' 180 || exit 1

# Historias: en vez de un error, explica qué hacer
adb shell "am start -a android.intent.action.SEND -t text/plain -n $APP/.MainActivity --es android.intent.extra.TEXT 'https://www.instagram.com/stories/prueba/123/'"
esperar "Elegir video" 30 || exit 1
foto 11-historia

# Grabar pantalla: permisos dados de antemano, como si ya los hubiera aceptado la usuaria
adb shell pm grant $APP android.permission.RECORD_AUDIO
adb shell appops set $APP SYSTEM_ALERT_WINDOW allow
adb shell input keyevent KEYCODE_BACK
sleep 2
adb shell am start -W -n $APP/.MainActivity
esperar 'content-desc="Grabar pantalla"' 30 || exit 1
tocar 'content-desc="Grabar pantalla"'
esperar 'content-desc="Grabar"' 30 || exit 1
foto 12-antes-de-grabar
tocar 'content-desc="Grabar"'
# Cartel de Android para grabar: elegir pantalla completa si pregunta, y empezar
sleep 3
if pantalla | grep -qi 'text="Entendido"'; then tocar 'text="ENTENDIDO"'; sleep 3; fi
X=$(pantalla)
if grep -q 'A single app' <<<"$X"; then tocar 'text="A single app"'; sleep 2; tocar 'text="Entire screen"'; sleep 2; fi
for b in 'text="Start"' 'text="Start now"' 'text="START NOW"' 'text="Next"'; do
  if pantalla | grep -q "$b"; then tocar "$b"; break; fi
done
sleep 3
adb shell input keyevent KEYCODE_HOME
sleep 5
foto 13-grabando
adb shell "am start -a detener -n $APP/.MainActivity"
esperar "Empezar después" 60 || exit 1
foto 14-grabado
tocar "hasta 19 megas"
esperar 'content-desc="Compartir"' 120 || exit 1
foto 15-grabacion-guardada

# YouTube suele bloquear a los servidores: se anota el resultado, pero no hace fallar la prueba
adb shell "am start -a android.intent.action.SEND -t text/plain -n $APP/.MainActivity --es android.intent.extra.TEXT 'https://www.youtube.com/watch?v=jNQXAC9IVRw'"
esperar "hasta 19 megas" 120 && echo "YouTube: previsualización OK"
foto 7-youtube
adb logcat -d -s Videos:W | tail -20

# Deja una miniatura de todas las capturas en el registro, para verlas sin bajar nada
i=0; for c in $(ls capturas/[1-9]*.png | sort -V); do i=$((i + 1)); cp "$c" "servidor/c$i.png"; done
ffmpeg -v error -y -i servidor/c%d.png -vf "scale=300:-2,tile=6x$(( (i + 5) / 6 ))" -frames:v 1 -q:v 5 servidor/hoja.jpg
cp servidor/hoja.jpg capturas/hoja.jpg
echo "HOJA-INICIO"; base64 -w 1000 servidor/hoja.jpg; echo "HOJA-FIN"
exit 0
