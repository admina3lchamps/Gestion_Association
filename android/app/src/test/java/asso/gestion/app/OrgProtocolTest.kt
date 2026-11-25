package asso.gestion.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Noms annoncés au site et au serveur ([OrgProtocol]) : l'application doit être reconnue par le site, dont
 * l'expression ci-dessous est celle de `utils/android.ts` (elle y lit aussi la version affichée dans « À propos »).
 */
class OrgProtocolTest {

    private val site = Regex("""OrgAppAndroid/([\d.]*)""", RegexOption.IGNORE_CASE)
    private val webView = "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 Chrome/130.0 Mobile Safari/537.36"

    @Test
    fun agentUtilisateurReconnuParLeSiteAvecLaVersion() {
        val agent = webView + " " + OrgProtocol.userAgentSuffix("1.5.0")

        assertEquals("$webView OrgAppAndroid/1.5.0", agent)
        assertEquals("1.5.0", site.find(agent)?.groupValues?.get(1))
    }

    @Test
    fun pontEnTeteEtEvenementsSousLeursSeulsNoms() {
        assertEquals("OrgAndroid", OrgProtocol.BRIDGE)
        assertEquals("X-Org-Device", OrgProtocol.DEVICE_HEADER)
        // Un seul événement par appel : la page ne doit l'entendre qu'une fois
        assertEquals(
            "window.dispatchEvent(new Event('org:resume'));",
            OrgProtocol.eventScript(OrgProtocol.EVENT_RESUME)
        )
        assertEquals(
            "window.dispatchEvent(new Event('org:notifications'));",
            OrgProtocol.eventScript(OrgProtocol.EVENT_NOTIFICATIONS)
        )
    }
}
