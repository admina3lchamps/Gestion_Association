import groovy.json.JsonSlurper
import java.io.File
import java.net.URI

plugins {
    id("com.android.application")
}

// ---------------------------------------------------------------------------------------------------------------
// Réglages de construction (scripts/android/build-apk.sh les transmet ; variables du terminal : tableau du README).
// Chaque réglage est une propriété Gradle -PORG_X : APP_URL, VARIANT, START_PATH, SHORT_NAME, ANDROID_APP_ID,
// GOOGLE_SERVICES, ANDROID_PREFS_NAME, ANDROID_CHANNEL_ID, ANDROID_BRANDING_DIR. La clé de signature, elle, ne se lit
// que dans l'environnement (ORG_KEYSTORE_FILE… : voir signingConfigs), jamais comme propriété. Seule l'adresse du site
// (-PORG_APP_URL) est obligatoire : elle est propre à chaque association. Les autres ont une valeur par défaut neutre
// (nom « Asso », identifiant asso.gestion.app, préférences org_notifications, canal org_rappels, ressources du dépôt).
// ---------------------------------------------------------------------------------------------------------------
val defaultShortName = "Asso"
/** Identifiant par défaut ; une association qui distribue sa propre application choisit le sien (-PORG_ANDROID_APP_ID). */
val defaultApplicationId = "asso.gestion.app"
/**
 * Paquet du code Kotlin (classe R, BuildConfig, composants du manifeste). Il n'est PAS l'identifiant de
 * l'application et reste le même pour toutes les associations : le nom des composants (MainActivity, NotificationWorker…)
 * est retenu par les téléphones (icône posée sur l'écran d'accueil, travaux programmés, notifications affichées).
 */
val sourcePackage = "asso.gestion.app"

/** Réglage -PORG_<nom> ; vide ou absent : null (valeur par défaut). */
fun setting(name: String): String? =
    project.findProperty("ORG_$name")?.toString()?.trim()?.takeIf { it.isNotEmpty() }

/** Texte d'une ressource « string » générée : caractères qu'Android interprète dans une ressource. */
fun resText(value: String): String {
    val escaped = value.replace("\\", "\\\\").replace("'", "\\'").replace("\"", "\\\"").replace("\n", " ")
    return if (escaped.startsWith("@") || escaped.startsWith("?")) "\\" + escaped else escaped
}

/** Constante de BuildConfig : chaîne Java entre guillemets. */
fun javaText(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

// Adresse du site de l'association : aucune valeur par défaut, l'application n'ouvre que ce site
val appUrl = (
    setting("APP_URL") ?: throw GradleException(
        "ORG_APP_URL : l'adresse du site de l'association est obligatoire " +
            "(./scripts/android/build-apk.sh https://association.example, ou -PORG_APP_URL=https://association.example avec Gradle)"
    )
    ).trimEnd('/')
// Variante de l'application (-PORG_VARIANT), chacune avec son identifiant : elles s'installent côte à côte.
//  - prod  : application distribuée aux membres (par défaut) ;
//  - local : APK de test relié à un serveur local en http (scripts/android/test-local.sh), déduite d'une adresse en
//            http:// — http autorisé, page de démarrage au choix (connexion de test), fenêtre inspectable, sans push ;
//  - dev   : application de l'environnement de développement sur Azure (scripts/android/build-apk.sh --dev) — sans
//            push ni interrogation du serveur en arrière-plan (elle réveillerait le dev en permanence).
val variant = setting("VARIANT")?.lowercase() ?: if (appUrl.startsWith("http://")) "local" else "prod"
if (variant !in listOf("prod", "local", "dev")) {
    throw GradleException("ORG_VARIANT : « $variant » inconnue (prod, local ou dev)")
}
if ((variant == "local") != appUrl.startsWith("http://")) {
    throw GradleException("ORG_VARIANT=$variant ne correspond pas à l'adresse $appUrl (http:// pour local, https:// sinon)")
}
val localTest = variant == "local"
// Hôte de l'application, tiré de son adresse : seuls ses liens sont proposés à cette variante (AndroidManifest.xml)
val appHost = runCatching { URI(appUrl).host }.getOrNull()
    ?: throw GradleException("ORG_APP_URL : adresse de l'application incorrecte (« $appUrl »)")
val startPath = setting("START_PATH") ?: "/?source=android"
if (!startPath.startsWith("/")) {
    throw GradleException("ORG_START_PATH : « $startPath » doit commencer par « / » (exemple : /dev-login?as=admin)")
}

// Nom affiché sous l'icône : le sigle de l'association (-PORG_SHORT_NAME), suivi de la variante
val shortName = setting("SHORT_NAME") ?: defaultShortName
if (shortName.length > 30) {
    throw GradleException("ORG_SHORT_NAME : « $shortName » est trop long pour le nom affiché sous l'icône (30 caractères au plus)")
}
val appLabel = if (variant == "prod") shortName else "$shortName $variant"

// Identifiant de l'application (-PORG_ANDROID_APP_ID) : c'est lui qui distingue deux applications sur un téléphone.
// Un autre identifiant = une AUTRE application, installée à côté de la première (nouvelle connexion, nouveaux
// réglages) : ne plus le changer une fois l'application distribuée. Les variantes local et dev y ajoutent « .local »
// et « .dev ».
val baseApplicationId = setting("ANDROID_APP_ID") ?: defaultApplicationId
if (!baseApplicationId.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+"))) {
    throw GradleException(
        "ORG_ANDROID_APP_ID : « $baseApplicationId » n'est pas un identifiant d'application Android " +
            "(au moins deux mots séparés par un point, lettres, chiffres et « _ », chaque mot commençant par une lettre : org.exemple.planning)"
    )
}
val fullApplicationId = baseApplicationId + when (variant) {
    "local" -> ".local"
    "dev" -> ".dev"
    else -> ""
}

/**
 * Projet Firebase des notifications push : google-services.json (console Firebase) indiqué par -PORG_GOOGLE_SERVICES
 * ou placé dans app/. Sans ce fichier, l'APK est construit sans push (interrogation périodique du serveur).
 * Le projet Firebase doit déclarer une application Android portant l'identifiant de l'application (ORG_ANDROID_APP_ID).
 */
@Suppress("UNCHECKED_CAST")
fun firebaseConfig(): Map<String, String> {
    val file = listOfNotNull(
        setting("GOOGLE_SERVICES")?.let { File(it) },
        file("google-services.json")
    ).firstOrNull { it.isFile } ?: return emptyMap()
    if (variant != "prod") return emptyMap()
    val root = JsonSlurper().parse(file) as Map<String, Any?>
    val info = root["project_info"] as Map<String, Any?>
    val client = (root["client"] as List<Map<String, Any?>>).firstOrNull {
        val android = (it["client_info"] as Map<String, Any?>)["android_client_info"] as Map<String, Any?>?
        android?.get("package_name") == baseApplicationId
    } ?: throw GradleException("$file : aucune application Android « $baseApplicationId » dans ce projet Firebase")
    return mapOf(
        "FCM_APP_ID" to (client["client_info"] as Map<String, Any?>)["mobilesdk_app_id"].toString(),
        "FCM_API_KEY" to (client["api_key"] as List<Map<String, Any?>>).first()["current_key"].toString(),
        "FCM_PROJECT_ID" to info["project_id"].toString(),
        "FCM_SENDER_ID" to info["project_number"].toString()
    )
}

val firebase = firebaseConfig()

// Noms retenus par les téléphones (OrgNotifications.kt) : fichier de préférences des notifications
// (-PORG_ANDROID_PREFS_NAME) et identifiant du canal de notification (-PORG_ANDROID_CHANNEL_ID). Ils ne se règlent que
// pour une application déjà distribuée sous d'autres noms, qui les reprend tels quels : les changer ferait perdre aux
// téléphones le jeton de l'appareil et les réglages du canal.
val prefsName = setting("ANDROID_PREFS_NAME") ?: "org_notifications"
val channelId = setting("ANDROID_CHANNEL_ID") ?: "org_rappels"
for ((nom, valeur) in listOf("ORG_ANDROID_PREFS_NAME" to prefsName, "ORG_ANDROID_CHANNEL_ID" to channelId)) {
    if (!valeur.matches(Regex("[A-Za-z0-9_.-]{1,60}"))) throw GradleException("$nom : « $valeur » incorrect (lettres, chiffres, « _ », « . », « - »)")
}
// Dossier de ressources de l'association (-PORG_ANDROID_BRANDING_DIR), hors du dépôt : res/… (icônes, logo, textes)
// et, facultatif, un fragment AndroidManifest.xml. Absent : icônes et textes du dépôt. Chemin absolu exigé : un chemin
// relatif serait contrôlé depuis le dossier d'où Gradle est lancé, puis lu depuis celui du module (android/app/).
val brandingDir = setting("ANDROID_BRANDING_DIR")?.let { File(it) }
if (brandingDir != null && !brandingDir.isAbsolute) throw GradleException("ORG_ANDROID_BRANDING_DIR : chemin absolu attendu (« $brandingDir »)")
if (brandingDir != null && !brandingDir.isDirectory) throw GradleException("ORG_ANDROID_BRANDING_DIR : dossier introuvable ($brandingDir)")

android {
    namespace = sourcePackage
    compileSdk = 37

    defaultConfig {
        applicationId = fullApplicationId
        minSdk = 26
        targetSdk = 35
        versionCode = 14
        versionName = "1.5.3"
        buildConfigField("String", "PREFS_NAME", javaText(prefsName))
        buildConfigField("String", "CHANNEL_ID", javaText(channelId))

        buildConfigField("String", "APP_URL", javaText(appUrl))
        buildConfigField("String", "START_PATH", javaText(startPath))
        buildConfigField("boolean", "LOCAL_TEST", localTest.toString())
        // Interrogation périodique du serveur pour les notifications (OrgNotifications.schedule)
        buildConfigField("boolean", "BACKGROUND_POLL", (variant != "dev").toString())
        manifestPlaceholders["cleartext"] = localTest.toString()
        manifestPlaceholders["appHost"] = appHost
        // Textes qui citent l'association (les autres sont dans res/values/strings.xml)
        resValue("string", "app_name", resText(shortName))
        resValue("string", "app_label", resText(appLabel))
        resValue("string", "offline_message", resText("Vérifiez votre connexion Internet puis réessayez pour accéder au planning $shortName."))
        // Vides : pas de push
        for (key in listOf("FCM_APP_ID", "FCM_API_KEY", "FCM_PROJECT_ID", "FCM_SENDER_ID")) {
            buildConfigField("String", key, "\"${firebase[key].orEmpty().replace("\\", "").replace("\"", "")}\"")
        }
    }

    if (brandingDir != null) {
        // Les ressources d'un type de construction l'emportent sur celles de main (un second dossier dans main
        // ferait échouer la fusion : « Duplicate resources »)
        for (type in listOf("debug", "release")) {
            sourceSets.getByName(type) {
                res.srcDir(File(brandingDir, "res"))
                File(brandingDir, "AndroidManifest.xml").takeIf { it.isFile }?.let { manifest.srcFile(it) }
            }
        }
    }

    signingConfigs {
        // Clé de signature : variables d'environnement ORG_KEYSTORE_FILE, ORG_KEYSTORE_PASSWORD, ORG_KEY_ALIAS et
        // ORG_KEY_PASSWORD, posées par scripts/android/build-apk.sh
        fun signingEnv(name: String): String? = System.getenv("ORG_$name")
        val ksPath = signingEnv("KEYSTORE_FILE")
        if (!ksPath.isNullOrBlank() && File(ksPath).isFile) {
            create("release") {
                storeFile = File(ksPath)
                storePassword = signingEnv("KEYSTORE_PASSWORD")
                keyAlias = signingEnv("KEY_ALIAS")
                keyPassword = signingEnv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // APK distribué directement aux membres : signé avec la clé fournie (ORG_KEYSTORE_*),
            // ou avec la clé locale par défaut pour être immédiatement installable sur smartphone.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        buildConfig = true
        // Textes générés par resValue(…) ci-dessus : à demander depuis AGP 9 (désactivé par défaut)
        resValues = true
    }

    // Kotlin (compilé par le plugin Android) vise la même version de Java
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.webkit:webkit:1.18.0")
    // Interrogation du serveur pour les notifications (au signal push, et périodiquement en secours)
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    // Signal de réveil « push » (Firebase Cloud Messaging)
    implementation(platform("com.google.firebase:firebase-bom:35.2.0"))
    implementation("com.google.firebase:firebase-messaging")
    // Tests des noms du protocole (OrgProtocolTest) : ./gradlew testDebugUnitTest
    testImplementation("junit:junit:4.13.2")
}

// ./gradlew -q :app:reglages -PORG_APP_URL=… [-PORG_…] : affiche les réglages retenus sans rien compiler (scripts/android/tests/reglages.sh)
tasks.register("reglages") {
    group = "help"
    description = "Affiche les réglages de construction retenus (identifiant, nom, adresse, variante)"
    val lines = listOf(
        "identifiant=$fullApplicationId",
        "nom=$appLabel",
        "adresse=$appUrl",
        "hote=$appHost",
        "variante=$variant",
        "depart=$startPath",
        "preferences=$prefsName",
        "canal=$channelId",
        "habillage=${brandingDir ?: "aucun"}",
        "push=${firebase.isNotEmpty()}",
        "signature=${if (android.signingConfigs.findByName("release") != null) "fournie" else "debogage"}",
        "version=${android.defaultConfig.versionName} (${android.defaultConfig.versionCode})"
    )
    doLast { lines.forEach { println(it) } }
}
