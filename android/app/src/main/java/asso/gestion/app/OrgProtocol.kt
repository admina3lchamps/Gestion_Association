package asso.gestion.app

/**
 * Noms sous lesquels l'application se présente au site (page web) et au serveur. Le site (`utils/android.ts`) et le
 * serveur emploient les mêmes : les changer d'un côté demande de les changer de l'autre.
 *
 * | Rôle | Nom |
 * |---|---|
 * | agent utilisateur de la WebView | `OrgAppAndroid/<version>` |
 * | pont JavaScript ajouté à la page | `window.OrgAndroid` |
 * | événements envoyés à la page | `org:resume`, `org:notifications` |
 * | en-tête du jeton de l'appareil | `X-Org-Device` |
 * | donnée du signal push | `org` = `sync` (jamais examinée par l'application) |
 */
object OrgProtocol {

    const val USER_AGENT = "OrgAppAndroid"
    const val BRIDGE = "OrgAndroid"
    const val DEVICE_HEADER = "X-Org-Device"
    const val EVENT_PREFIX = "org:"
    const val EVENT_RESUME = "resume"
    const val EVENT_NOTIFICATIONS = "notifications"

    /** Jeton ajouté à l'agent utilisateur de la WebView : « OrgAppAndroid/1.5.0 ». */
    fun userAgentSuffix(version: String): String = "$USER_AGENT/$version"

    /** Script qui prévient la page d'un événement ([EVENT_RESUME], [EVENT_NOTIFICATIONS]). */
    fun eventScript(event: String): String = "window.dispatchEvent(new Event('$EVENT_PREFIX$event'));"
}
