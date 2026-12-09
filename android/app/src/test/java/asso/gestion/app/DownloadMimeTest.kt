package asso.gestion.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadMimeTest {

    @Test
    fun reconnaitUnPdfSansTenirCompteDeLaCasseNiDesParametres() {
        assertTrue(DownloadMime.isPdf("application/pdf"))
        assertTrue(DownloadMime.isPdf("Application/PDF"))
        assertTrue(DownloadMime.isPdf("application/pdf; charset=binary"))
    }

    @Test
    fun neProposePasLesAutresTypesAuLecteurPdf() {
        assertFalse(DownloadMime.isPdf("image/jpeg"))
        assertFalse(DownloadMime.isPdf("application/octet-stream"))
        assertFalse(DownloadMime.isPdf("application/pdfx"))
        assertFalse(DownloadMime.isPdf(null))
    }
}
