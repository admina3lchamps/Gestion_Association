package asso.gestion.app

internal object DownloadMime {
    fun isPdf(mimeType: String?): Boolean =
        mimeType?.substringBefore(';')?.trim()?.equals("application/pdf", ignoreCase = true) == true
}
