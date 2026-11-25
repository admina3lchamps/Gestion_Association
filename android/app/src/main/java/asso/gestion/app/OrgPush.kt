package asso.gestion.app

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection

/**
 * Notifications « push » (Firebase Cloud Messaging) : le serveur de l'association envoie à l'appareil un signal de réveil
 * sans contenu dès qu'une notification est à afficher ; l'application vient alors la chercher auprès du serveur
 * ([fetchAndShowNotifications]), même fermée ou téléphone en veille.
 *
 * Le projet Firebase est lu à la compilation (google-services.json, cf. scripts/android/build-apk.sh). Sans lui, ou
 * sans les services Google Play sur le téléphone, seule l'interrogation périodique ([NotificationWorker]) reste active.
 */
object OrgPush {

    private const val TAG = "OrgPush"
    // Noms retenus par les téléphones (voir OrgNotifications) : ne pas les renommer
    private const val PREFS = OrgNotifications.PREFS
    private const val KEY_SYNCED = "push_token_synced"
    private const val WORK_TOKEN = "org-push-token"
    const val KEY_PUSH_TOKEN = "push_token"

    val enabled: Boolean
        get() = BuildConfig.FCM_APP_ID.isNotEmpty()

    fun init(context: Context) {
        if (!enabled) return
        try {
            if (FirebaseApp.getApps(context).isEmpty()) {
                FirebaseApp.initializeApp(
                    context,
                    FirebaseOptions.Builder()
                        .setApplicationId(BuildConfig.FCM_APP_ID)
                        .setApiKey(BuildConfig.FCM_API_KEY)
                        .setProjectId(BuildConfig.FCM_PROJECT_ID)
                        .setGcmSenderId(BuildConfig.FCM_SENDER_ID)
                        .build()
                )
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Firebase non initialisé : notifications par interrogation périodique", e)
        }
    }

    /**
     * Transmet au serveur le jeton de push de l'appareil, une fois celui-ci enregistré par la personne connectée.
     * [force] : même si ce jeton a déjà été transmis (appareil tout juste enregistré ou réenregistré).
     */
    fun syncToken(context: Context, force: Boolean = false) {
        val appContext = context.applicationContext
        if (!enabled || OrgNotifications.existingToken(appContext) == null) return
        try {
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                val token = if (task.isSuccessful) task.result else null
                if (token.isNullOrEmpty()) {
                    Log.w(TAG, "Jeton de push indisponible (services Google Play absents ?)", task.exception)
                } else if (force || syncedToken(appContext) != token) {
                    val request = OneTimeWorkRequestBuilder<PushTokenWorker>()
                        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                        .setInputData(Data.Builder().putString(KEY_PUSH_TOKEN, token).build())
                        .build()
                    WorkManager.getInstance(appContext).enqueueUniqueWork(WORK_TOKEN, ExistingWorkPolicy.REPLACE, request)
                }
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Jeton de push non demandé", e)
        }
    }

    private fun syncedToken(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SYNCED, null)

    internal fun markSynced(context: Context, token: String?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_SYNCED, token).apply()
    }
}

/** Envoie le jeton de push au serveur (PUT /api/device/push-token, authentifié par le jeton de l'appareil). */
class PushTokenWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        val pushToken = inputData.getString(OrgPush.KEY_PUSH_TOKEN) ?: return Result.success()
        val deviceToken = OrgNotifications.existingToken(applicationContext) ?: return Result.success()
        return try {
            val connection = openDeviceConnection("/api/device/push-token", deviceToken, "PUT")
            try {
                val body = JSONObject().put("token", pushToken).toString().toByteArray(Charsets.UTF_8)
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
                val code = connection.responseCode
                when {
                    code == HttpURLConnection.HTTP_OK -> {
                        OrgPush.markSynced(applicationContext, pushToken)
                        Result.success()
                    }
                    // Appareil pas (ou plus) enregistré auprès du serveur : nouvel envoi à son enregistrement
                    code < 500 -> {
                        OrgPush.markSynced(applicationContext, null)
                        Result.success()
                    }
                    else -> Result.retry()
                }
            } finally {
                connection.disconnect()
            }
        } catch (_: IOException) {
            if (runAttemptCount < 5) Result.retry() else Result.failure()
        }
    }
}

/** Réception des signaux de réveil du serveur et des changements de jeton de push. */
class OrgMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        OrgPush.syncToken(applicationContext, force = true)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        // Le signal ne contient rien d'utile (donnée « org » = « sync ») : les notifications sont lues auprès du
        // serveur de l'association. Son contenu n'est volontairement pas examiné : seul ce serveur peut écrire à
        // l'appareil (projet Firebase de l'application), et une lecture de trop est sans effet.
        // Serveur injoignable à cet instant : nouvelle tentative dès que le réseau est disponible.
        if (!fetchAndShowNotifications(applicationContext)) {
            OrgNotifications.checkNow(applicationContext)
        }
    }
}
