# Slide2PDF (Android)

Convierte presentaciones **.pptx** a **PDF vectorial** directamente en tu celular Android:

- **100% offline**: no tiene permiso de `INTERNET` en el manifiesto. Tus archivos nunca salen del teléfono.
- **Cero anuncios, cero suscripciones, cero cuentas**.
- **PDF vectorial real**: el texto queda seleccionable y nítido (no capturas borrosas), conservando colores de tema, degradados, formas, imágenes, tablas, grupos y diseños maestros.
- **Abrir desde cualquier app**: toca cualquier `.pptx` en WhatsApp, Telegram, Gmail o Archivos y ábrelo directo con Slide2PDF.
- **3 modos de exportación**:
  1. *Original* (tamaño exacto de la diapositiva, ideal para leer en celular/tablet).
  2. *A4 Horizontal* (ajustado con márgenes para imprimir).
  3. *Apuntes (2 por hoja A4)* (2 diapositivas por página vertical).

---

## Cómo generar tu APK gratis en GitHub (sin instalar Android Studio)

1. Crea un repositorio nuevo en GitHub (puede ser **privado** o **público**).
2. Descomprime este archivo `.zip` y sube todo el contenido a la raíz del repositorio (asegúrate de incluir la carpeta oculta `.github/workflows/build-apk.yml`).
   - Desde terminal con Git:
     ```bash
     git init
     git add .
     git commit -m "Initial commit: Slide2PDF"
     git branch -M main
     git remote add origin https://github.com/TU_USUARIO/Slide2PDF.git
     git push -u origin main
     ```
3. Abre tu repositorio en GitHub y entra a la pestaña **Actions**.
4. Verás ejecutándose el workflow **Build Slide2PDF APK** (tarda ~2 minutos la primera vez).
5. Cuando termine en verde, entra al run y baja a **Artifacts** -> descarga **Slide2PDF-APK** -> descomprime y instala `Slide2PDF.apk` en tu Android.
   - *(Opcional)* Si creas un tag como `v1.0.0` (`git tag v1.0.0 && git push --tags`), GitHub creará automáticamente un **Release** con el enlace directo de descarga del `.apk` para bajarlo desde el navegador de tu celular.

---

## Notas técnicas

- **Min SDK**: Android 7.0 (API 24) | **Target SDK**: Android 15 (API 35).
- **Motor**: Parser OOXML nativo en Kotlin (`ZipInputStream` + `XmlPullParser`) + renderizador sobre `android.graphics.Canvas` y `android.graphics.pdf.PdfDocument`.
- **Formato soportado**: `.pptx` (Office Open XML). Los archivos antiguos `.ppt` binarios (97-2003) no están soportados.
