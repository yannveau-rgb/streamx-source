import java.util.Properties
import java.security.MessageDigest
import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keystoreProps = Properties().apply {
    val f = file("${System.getProperty("user.home")}/streamx-keys/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// Clé gratuite The Movie Database (lecture seule), facultative : ~/streamx-keys/tmdb.properties avec une ligne « key=... ».
val localProps = Properties().also { p ->
    val f = file("${System.getProperty("user.home")}/streamx-keys/tmdb.properties")
    if (f.exists()) f.inputStream().use { p.load(it) }
}
val tmdbKey: String = localProps.getProperty("key", "").trim()

// Les miroirs privés et l'ancien hôte d'images ne doivent JAMAIS apparaître en clair dans l'APK (il est public sur GitHub).
// - Ancien hôte d'images : seule son empreinte SHA-256 est embarquée ; l'appli compare l'empreinte de l'hôte de chaque image.
// - Miroirs : la liste est chiffrée (AES-GCM) une fois par hôte de la famille, avec une clé dérivée (PBKDF2) du nom de cet hôte.
//   Seul un profil déjà connecté à l'un de ces serveurs peut donc la déchiffrer ; pour les autres, l'APK ne révèle rien.
fun hostOfOrigin(o: String): String = o.trim().substringAfter("://").substringBefore('/').substringBefore(':').lowercase()
fun sha256(s: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(s)
fun sha256Hex(s: String): String =
    MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
fun sealMirrorPool(pool: String, deadHost: String): String {
    val origins = pool.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    if (origins.isEmpty()) return ""
    // Sel et IV déterministes (dérivés du contenu) : même pool = même BuildConfig, donc Gradle ne recompile pas à chaque build.
    // Un IV n'est jamais réutilisé avec deux textes différents : si le pool change, le sel (donc chaque clé) change aussi.
    val salt = sha256("streamx-pool-v1|$pool".toByteArray(Charsets.UTF_8)).copyOf(16)
    val b64 = Base64.getEncoder()
    val plain = origins.joinToString(",").toByteArray(Charsets.UTF_8)
    val hosts = (origins.map { hostOfOrigin(it) } + hostOfOrigin(deadHost)).filter { it.isNotEmpty() }.distinct()
    val blobs = hosts.map { h ->
        val spec = javax.crypto.spec.PBEKeySpec(h.toCharArray(), salt, 10_000, 256)
        val raw = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        val iv = sha256(salt + h.toByteArray(Charsets.UTF_8)).copyOf(12)
        val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        c.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(raw, "AES"), javax.crypto.spec.GCMParameterSpec(128, iv))
        b64.encodeToString(iv + c.doFinal(plain))
    }.sorted()
    return (listOf(b64.encodeToString(salt)) + blobs).joinToString(";")
}
// Nom d'un ancien serveur d'images à remplacer par celui de l'abonnement actif (facultatif, même fichier : « deadImageHost=... »).
val deadImageHost: String = localProps.getProperty("deadImageHost", "").trim()
// Liste privée de serveurs miroirs (facultative, hors Git : ~/streamx-keys/mirrors.properties avec « mirrors=http://...,http://... »).
val mirrorPool: String = Properties().also { p ->
    val f = file("${System.getProperty("user.home")}/streamx-keys/mirrors.properties")
    if (f.exists()) f.inputStream().use { p.load(it) }
}.getProperty("mirrors", "").trim()

android {
    namespace = "eu.streamx.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "eu.streamx.app"
        minSdk = 28
        targetSdk = 35
        versionCode = 73
        versionName = "0.14.2"
        buildConfigField("String", "TMDB_KEY", "\"$tmdbKey\"")
        // Empreinte seulement (jamais le nom) : voir sealMirrorPool plus haut.
        buildConfigField("String", "DEAD_IMAGE_HOST_SHA256", "\"${if (deadImageHost.isBlank()) "" else sha256Hex("streamx-deadhost-v1|" + hostOfOrigin(deadImageHost))}\"")
        buildConfigField("String", "MIRROR_POOL_SEALED", "\"${sealMirrorPool(mirrorPool, deadImageHost)}\"")
        // URL du fichier latest.json servi par GitHub Releases.
        buildConfigField("String", "UPDATE_URL", "\"https://github.com/yannveau-rgb/streamx-releases/releases/latest/download/latest.json\"")
    }
    signingConfigs {
        if (keystoreProps.containsKey("storeFile")) {
            create("streamx") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            // Allègement (R8) : code inutilisé retiré, classes raccourcies ; moins de mémoire et démarrage plus rapide sur les clés TV modestes.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("streamx")?.let { signingConfig = it }
        }
        debug {
            // Même clé que la version publiée : on peut passer de l'une à l'autre sans désinstaller.
            // Mais jamais « debuggable » : sinon `run-as` donnerait accès aux préférences (comptes, historique) d'une télé où elle serait installée.
            // BuildConfig.DEBUG reste vrai (outils réservés à la version de test).
            isDebuggable = false
            signingConfigs.findByName("streamx")?.let { signingConfig = it }
        }
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    // Fichiers de la bibliothèque protobuf inutiles à l'exécution (~120 Ko).
    packaging { resources { excludes += listOf("google/protobuf/*.proto", "core/*.proto.bin", "org/bouncycastle/**/*.properties", "META-INF/services/java.security.Provider", "META-INF/versions/9/OSGI-INF/MANIFEST.MF") } }
}
dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    val composeBom = platform("androidx.compose:compose-bom:2025.06.01")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.tv:tv-material:1.0.0")
    implementation("androidx.core:core-ktx:1.15.0")
    // Rangée « Continuer à regarder » de l'accueil Google TV (Watch Next).
    implementation("androidx.tvprovider:tvprovider:1.1.0")
    implementation("io.coil-kt.coil3:coil-compose:3.1.0")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    implementation("androidx.media3:media3-session:1.8.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.1.0")
    // Onglet Tube : lecture de YouTube sans compte ni publicité (même bibliothèque que NewPipe).
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.zxing:core:3.5.3")
    // Échange de clé J-PAKE du transfert entre télés (R8 ne garde que les quelques classes utilisées).
    implementation("org.bouncycastle:bcprov-jdk18on:1.77")
    testImplementation("junit:junit:4.13.2")
}






