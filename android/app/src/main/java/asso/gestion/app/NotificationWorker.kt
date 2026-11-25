package asso.gestion.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

private const val TIMEOUT_MS = 15_000

internal fun openDeviceConnection(path: String, token: String, method: String): HttpURLConnection {
    val connection = URL(BuildConfig.APP_URL.trimEnd('/') + path).openConnection() as HttpURLConnection
    connection.requestMethod = method
    connection.connectTimeout = TIMEOUT_MS
    connection.readTimeout = TIMEOUT_MS
    connection.instanceFollowRedirects = false
    connection.setRequestProperty(OrgProtocol.DEVICE_HEADER, token)
    connection.setRequestProperty("Accept", "application/json")
    return connection
}

/**
 * Interroge le serveur (GET /api/device/notifications, authentifié par le jeton de l'appareil) et affiche les
 * notifications à montrer maintenant. Appareil non enregistré (401) ou notifications refusées : rien à faire.
 * Renvoie faux si le serveur n'a pas pu être joint (à réessayer).
 */
internal fun fetchAndShowNotifications(context: Context): Boolean {
    val token = OrgNotifications.existingToken(context) ?: return true
    if (OrgNotifications.status(context) != "granted") return true
    return try {
        val connection = openDeviceConnection("/api/device/notifications", token, "GET")
        try {
            if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                OrgNotifications.show(context, JSONArray(body))
            }
            true
        } finally {
            connection.disconnect()
        }
    } catch (_: IOException) {
        false
    } catch (_: org.json.JSONException) {
        true
    }
}

/**
 * Interrogation du serveur en arrière-plan : périodique (secours quand le signal « push » n'arrive pas ou n'est pas
 * disponible) et immédiate à l'ouverture de l'application.
 */
class NotificationWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result =
        if (fetchAndShowNotifications(applicationContext)) Result.success() else Result.retry()
}

/** Transmet au serveur l'action choisie sur une notification (POST …/dismiss ou …/snooze). */
class NotificationActionWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        val id = inputData.getLong(OrgNotifications.KEY_ID, -1)
        val action = inputData.getString(OrgNotifications.KEY_ACTION)
        val token = OrgNotifications.existingToken(applicationContext)
        if (id < 0 || token == null || (action != "dismiss" && action != "snooze")) return Result.success()
        return try {
            val connection = openDeviceConnection("/api/device/notifications/$id/$action", token, "POST")
            try {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(0)
                connection.outputStream.close()
                // Réponse lue pour terminer l'échange ; une erreur définitive (401, 404) n'est pas réessayée
                if (connection.responseCode >= 500) Result.retry() else Result.success()
            } finally {
                connection.disconnect()
            }
        } catch (_: IOException) {
            if (runAttemptCount < 5) Result.retry() else Result.failure()
        }
    }
}

/** Boutons « Me le rappeler demain » / « Ne plus me le rappeler » d'une notification, et notification balayée. */
class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(OrgNotifications.EXTRA_NOTIFICATION_ID, -1)
        if (id < 0) return
        when (intent.action) {
            OrgNotifications.ACTION_SNOOZE -> OrgNotifications.enqueueAction(context, id, "snooze")
            OrgNotifications.ACTION_DISMISS -> OrgNotifications.enqueueAction(context, id, "dismiss")
            else -> return
        }
        OrgNotifications.cancel(context, id)
    }
}
