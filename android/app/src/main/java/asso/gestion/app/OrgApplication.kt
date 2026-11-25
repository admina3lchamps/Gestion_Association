package asso.gestion.app

import android.app.Application

/** Démarrage du processus (ouverture de l'application ou réception d'un signal « push ») : initialise Firebase. */
class OrgApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        OrgPush.init(this)
    }
}
