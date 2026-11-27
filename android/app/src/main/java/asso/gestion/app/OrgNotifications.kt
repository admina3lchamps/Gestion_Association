package asso.gestion.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import org.json.JSONArray
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * Notifications de l'application (nouvelle tâche attribuée, responsable d'un événement, nouveau sondage, tâche à faire
 * dans la semaine, message du bureau).
 *
 * Le serveur prévient l'appareil par un signal « push » ([OrgPush]) ; l'application interroge alors le serveur avec le
 * jeton de l'appareil. En secours (push indisponible), un travail périodique ([NotificationWorker], toutes les
 * 15 minutes environ, souvent retardé par l'économie de batterie) fait la même interrogation. Ce jeton aléatoire est créé ici, conservé dans les
 * préférences privées de l'application, et enregistré auprès du serveur par la page web une fois la personne connectée
 * (Paramètres › Notifications). Chaque notification propose « Me le rappeler demain » et « Ne plus me le rappeler ».
 */
object OrgNotifications {

    // NOMS RETENUS PAR LES TÉLÉPHONES — ne plus les renommer une fois l'application distribuée : une application mise à
    // jour retrouve sous ces noms ce que la version précédente a laissé. Les changer ferait perdre, sans message :
    //  - CHANNEL_ID : le canal de notification et les réglages que la personne lui a donnés (son, silence, blocage) ;
    //  - PREFS (fichier de préférences, partagé avec OrgPush) : le jeton de l'appareil enregistré auprès du serveur
    //    (l'appareil ne recevrait plus rien avant d'être réenregistré), les notifications déjà affichées, la demande
    //    d'autorisation déjà faite, le jeton de push déjà transmis ;
    //  - WORK_… : les travaux programmés (avec KEEP, un nouveau nom laisserait l'ancien travail tourner en double) ;
    //  - EXTRA_… et ACTION_… : portés par les notifications déjà affichées au moment de la mise à jour.
    // Il en va de même du nom des classes NotificationWorker, NotificationActionWorker, PushTokenWorker (enregistré
    // par WorkManager), NotificationActionReceiver et MainActivity (notifications affichées, icône de l'écran d'accueil),
    // donc du paquet asso.gestion.app. Ces noms sont propres à chaque application installée : deux
    // associations sur le même téléphone (identifiants d'application différents) ne se gênent pas.
    const val CHANNEL_ID = BuildConfig.CHANNEL_ID
    const val EXTRA_NOTIFICATION_ID = "org_notification_id"
    const val ACTION_DISMISS = "asso.gestion.app.NOTIFICATION_DISMISS"
    const val ACTION_SNOOZE = "asso.gestion.app.NOTIFICATION_SNOOZE"
    const val KEY_ID = "id"
    const val KEY_ACTION = "action"

    internal const val PREFS = BuildConfig.PREFS_NAME
    private const val KEY_TOKEN = "device_token"
    private const val KEY_SHOWN = "shown"
    private const val KEY_ASKED = "permission_asked"
    private const val WORK_PERIODIC = "org-notifications"
    private const val WORK_NOW = "org-notifications-now"

    /** Paramètres du lien direct ouvert par une notification (« ouvrir=tache&id=12 ») */
    private val SAFE_LINK = Regex("^[A-Za-z0-9=&_-]{0,200}$")

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Jeton de l'appareil (créé au premier appel) : 32 octets aléatoires, connus de cet appareil seulement. */
    fun deviceToken(context: Context): String {
        val prefs = prefs(context)
        prefs.getString(KEY_TOKEN, null)?.let { return it }
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val token = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        prefs.edit().putString(KEY_TOKEN, token).apply()
        return token
    }

    /** Jeton déjà créé, ou null si l'appareil n'a jamais été enregistré. */
    fun existingToken(context: Context): String? = prefs(context).getString(KEY_TOKEN, null)

    /** « granted » (autorisées), « prompt » (jamais demandé, Android 13+) ou « denied » (refusées ou bloquées). */
    fun status(context: Context): String {
        val enabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (granted && enabled) return "granted"
            return if (!granted && !prefs(context).getBoolean(KEY_ASKED, false)) "prompt" else "denied"
        }
        return if (enabled) "granted" else "denied"
    }

    fun markPermissionAsked(context: Context) {
        prefs(context).edit().putBoolean(KEY_ASKED, true).apply()
    }

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            )
            channel.description = context.getString(R.string.notification_channel_description)
            manager.createNotificationChannel(channel)
        }
    }

    private val connected = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /**
     * Interrogation périodique du serveur (conservée si elle est déjà programmée). Variante « dev » : aucune
     * interrogation en arrière-plan (elle réveillerait l'application de développement, mise en veille quand elle n'est
     * pas utilisée) ; les notifications ne sont lues qu'à l'ouverture de l'application ([checkNow]).
     */
    fun schedule(context: Context) {
        if (!BuildConfig.BACKGROUND_POLL) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_PERIODIC)
            return
        }
        val request = PeriodicWorkRequestBuilder<NotificationWorker>(15, TimeUnit.MINUTES)
            .setConstraints(connected)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(WORK_PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** Interrogation immédiate (appareil tout juste enregistré, application ouverte). */
    fun checkNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<NotificationWorker>().setConstraints(connected).build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NOW, ExistingWorkPolicy.REPLACE, request)
    }

    /** Transmet au serveur « Ne plus me le rappeler » (dismiss) ou « Me le rappeler demain » (snooze). */
    fun enqueueAction(context: Context, id: Long, action: String) {
        val request = OneTimeWorkRequestBuilder<NotificationActionWorker>()
            .setConstraints(connected)
            .setInputData(Data.Builder().putLong(KEY_ID, id).putString(KEY_ACTION, action).build())
            .build()
        WorkManager.getInstance(context).enqueue(request)
    }

    fun cancel(context: Context, id: Long) {
        NotificationManagerCompat.from(context).cancel(id.toInt())
    }

    /**
     * Affiche les notifications reçues du serveur qui ne l'ont pas encore été pour ce rappel (identifiant + date de
     * rappel) : une notification déjà affichée n'est pas répétée à chaque interrogation, mais elle l'est de nouveau
     * après « Me le rappeler demain ».
     */
    fun show(context: Context, items: JSONArray) {
        if (status(context) != "granted") return
        ensureChannel(context)
        val prefs = prefs(context)
        val shown = prefs.getStringSet(KEY_SHOWN, emptySet()) ?: emptySet()
        val current = HashSet<String>()
        val manager = NotificationManagerCompat.from(context)
        val baseUrl = BuildConfig.APP_URL.trimEnd('/')
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val id = item.optLong("id", -1)
            if (id < 0) continue
            val key = "$id@${item.optString("remindAt")}"
            current.add(key)
            if (shown.contains(key)) continue

            val link = item.optString("link").takeIf { SAFE_LINK.matches(it) }.orEmpty()
            val open = Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = Uri.parse(if (link.isEmpty()) "$baseUrl/" else "$baseUrl/?$link")
                putExtra(EXTRA_NOTIFICATION_ID, id)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val title = item.optString("title")
            val body = item.optString("body")
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(0xFF2563EB.toInt())
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(PendingIntent.getActivity(context, id.toInt(), open, flags))
                // Notification balayée sans action : considérée comme vue, elle n'est plus rappelée
                .setDeleteIntent(actionIntent(context, id, ACTION_DISMISS, flags))
                .addAction(0, context.getString(R.string.notification_snooze), actionIntent(context, id, ACTION_SNOOZE, flags))
                .addAction(0, context.getString(R.string.notification_dismiss), actionIntent(context, id, ACTION_DISMISS, flags))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            try {
                manager.notify(id.toInt(), notification)
            } catch (_: SecurityException) {
                // Autorisation retirée entre-temps : la notification sera proposée à la prochaine interrogation
                current.remove(key)
            }
        }
        prefs.edit().putStringSet(KEY_SHOWN, current).apply()
    }

    private fun actionIntent(context: Context, id: Long, action: String, flags: Int): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            this.action = action
            putExtra(EXTRA_NOTIFICATION_ID, id)
        }
        // Un code de requête distinct par action, sinon les deux boutons partageraient le même PendingIntent
        val requestCode = id.toInt() * 2 + if (action == ACTION_SNOOZE) 1 else 0
        return PendingIntent.getBroadcast(context, requestCode, intent, flags)
    }
}
