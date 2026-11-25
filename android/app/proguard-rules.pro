# Conserver le pont JavaScript utilisé pour l'export CSV/JSON depuis la WebView
-keepclassmembers class asso.gestion.app.MainActivity$AndroidDownloadBridge {
    @android.webkit.JavascriptInterface <methods>;
}

# Fichier temporaire de la photo prise depuis l'application (transmis à l'appareil photo)
-keep class androidx.core.content.FileProvider { *; }
