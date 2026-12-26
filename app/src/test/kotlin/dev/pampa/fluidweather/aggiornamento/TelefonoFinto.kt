package dev.pampa.fluidweather.aggiornamento

import android.Manifest
import android.app.Application
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.lang.reflect.InvocationTargetException
import java.security.Key
import java.security.KeyStoreSpi
import java.security.MessageDigest
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.time.Duration
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipInputStream
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowSensor
import org.robolectric.shadows.SensorEventBuilder

/**
 * Un telefono di Robolectric su cui l'app si puo' chiudere e riaprire: il processo della prova e' uno solo, quindi a ogni
 * [uccidi] si buttano gli oggetti che l'app tiene per tutta la vita del processo (i DataStore, la cassaforte, il database).
 *
 * L'orologio e' quello di `SystemClock`: chi lo usa mette `instrumentedPackages = ["dev.pampa.fluidweather"]` nella
 * configurazione della prova, e allora `System.currentTimeMillis()` nelle classi dell'app da' quell'ora.
 *
 * Lo stesso file sta nella worktree della 2.1.3: niente classi dell'app per nome proprio.
 */
internal class TelefonoFinto(adesso: Long) {
  val base: Application = RuntimeEnvironment.getApplication()
  val dati: File = base.dataDir
  private val gestoreDeiCrash = Thread.getDefaultUncaughtExceptionHandler()
  private val fusoDiPrima = TimeZone.getDefault()
  private val linguaDiPrima = Locale.getDefault()
  private var grafo: Any? = null

  init {
    check(adesso >= ora()) { "l'orologio di Robolectric non torna indietro: un telefono piu' vecchio vuole una prova a parte" }
    dimentica()
    // La configurazione puo' portarsi dietro qualcosa scritto dai provider del manifest: si parte da un telefono vuoto.
    dati.listFiles()?.forEach { it.deleteRecursively() }
    TimeZone.setDefault(TimeZone.getTimeZone("Europe/Rome"))
    Locale.setDefault(Locale.ITALY)
    vaiA(adesso)
    KeystoreFinto.installa()
    ReteFinta.accendi({ ora() }) { MeteoFinto.risposta(it, ora()) }
    val sensori = base.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    if (sensori.getDefaultSensor(Sensor.TYPE_PRESSURE) == null) shadowOf(sensori).addSensor(ShadowSensor.newInstance(Sensor.TYPE_PRESSURE))
    Settings.Global.putInt(base.contentResolver, Settings.Global.BOOT_COUNT, 41)
    lavori()
  }

  fun ora(): Long = SystemClock.uptimeMillis()

  /** Avanti e basta, come il tempo. */
  fun vaiA(istante: Long) {
    if (istante > ora()) SystemClock.setCurrentTimeMillis(istante)
  }

  private fun lavori() = WorkManagerTestInitHelper.initializeTestWorkManager(
    base, Configuration.Builder().setExecutor(SynchronousExecutor()).setMinimumLoggingLevel(android.util.Log.ERROR).build(),
  )

  // --- Dove si trova ---

  fun concedi(vararg permessi: String) = shadowOf(base).grantPermissions(*permessi)
  fun concediLaPosizioneDuranteLUso() = concedi(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

  fun sta(latitudine: Double, longitudine: Double, quota: Double?, citta: String = "Bologna", regione: String = "Emilia-Romagna") {
    val gestore = base.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    for (nome in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
      shadowOf(gestore).setProviderEnabled(nome, true)
      shadowOf(gestore).simulateLocation(
        Location(nome).apply {
          latitude = latitudine
          longitude = longitudine
          accuracy = 12f
          quota?.let { altitude = it; verticalAccuracyMeters = 4f }
          time = ora()
          elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        },
      )
    }
    GeocoderFinto.qui = Address(Locale.ITALY).apply { countryCode = "IT"; adminArea = regione; subAdminArea = "Città Metropolitana di $citta"; locality = citta; latitude = latitudine; longitude = longitudine }
  }

  fun leggeIlSensore(hpa: Double) {
    val sensori = base.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    val evento: SensorEvent = SensorEventBuilder.newBuilder()
      .setSensor(checkNotNull(sensori.getDefaultSensor(Sensor.TYPE_PRESSURE))).setValues(floatArrayOf(hpa.toFloat()))
      .setTimestamp(SystemClock.elapsedRealtimeNanos()).build()
    shadowOf(sensori).sendSensorEventToListeners(evento)
  }

  // --- L'app ---

  /** Il processo nasce: l'`Application` vera, sopra i file che trova. [grafo] dice come arrivare al suo grafo, per chiuderlo. */
  fun <A : Application> avvia(classe: Class<A>, grafo: (A) -> Any): A {
    val contesto = base.baseContext
    val pacchetto = campo(contesto.javaClass, "mPackageInfo").get(contesto)!!
    val app = Instrumentation.newApplication(classe, contesto)
    @Suppress("UNCHECKED_CAST") (app as A)
    campo(pacchetto.javaClass, "mApplication").set(pacchetto, app)
    val attivita = RuntimeEnvironment.getActivityThread()
    campo(attivita.javaClass, "mInitialApplication").set(attivita, app)
    @Suppress("DEPRECATION")
    RuntimeEnvironment.application = app
    app.onCreate()
    this.grafo = grafo(app)
    return app
  }

  /** Lascia passare [reale] millisecondi veri, col filo principale che lavora: le coroutine dell'app stanno su altri fili. */
  fun respira(reale: Long = 50) {
    val fino = vero() + reale * 1_000_000
    do {
      shadowOf(Looper.getMainLooper()).idle()
      Thread.sleep(2)
    } while (vero() < fino)
  }

  /** Aspetta che [succede] dica di si', al piu' [secondi] veri. */
  fun aspettaChe(cosa: String, secondi: Int = 60, succede: () -> Boolean) {
    val fino = vero() + secondi * 1_000_000_000L
    while (!succede()) {
      if (vero() > fino) throw AssertionError("non succede: $cosa")
      respira(10)
    }
  }

  /** Fa girare [lavoro] fuori dal filo principale, che intanto risponde (la posizione, i broadcast). */
  fun <T> fai(secondi: Int = 120, lavoro: suspend () -> T): T {
    val fatto = CoroutineScope(Dispatchers.Default + SupervisorJob()).async { lavoro() }
    val fino = vero() + secondi * 1_000_000_000L
    while (!fatto.isCompleted) {
      if (vero() > fino) { fatto.cancel(); throw AssertionError("non finisce in $secondi s") }
      shadowOf(Looper.getMainLooper()).idle()
      Thread.sleep(1)
    }
    return runBlocking { fatto.await() }
  }

  fun annuncia(azione: String) {
    base.sendBroadcast(Intent(azione).setPackage(base.packageName))
    respira(200)
  }

  /** Il processo finisce. Il database si chiude per bene, quindi il suo `-wal` torna nel file. */
  fun uccidi() {
    chiudiIlGrafo()
    dimentica()
  }

  /** Il processo muore cosi' com'e': sul disco resta quello che c'era in quell'istante, `-wal` compreso. */
  fun uccidiDiColpo() {
    val copia = File(dati.parentFile, "copia-${vero()}")
    dati.copyRecursively(copia, overwrite = true)
    uccidi()
    dati.listFiles()?.forEach { it.deleteRecursively() }
    copia.copyRecursively(dati, overwrite = true)
    copia.deleteRecursively()
  }

  private fun chiudiIlGrafo() {
    val g = grafo ?: return
    grafo = null
    val ambito = campo(g.javaClass, "applicationScope").get(g) as CoroutineScope
    ferma(ambito)
    val database = campo(g.javaClass, "database").get(g)!!
    generateSequence<Class<*>>(database.javaClass) { it.superclass }.first { it.name == "androidx.room.RoomDatabase" }.getMethod("close").invoke(database)
    runCatching { WorkManager.getInstance(base).cancelAllWork() }
  }

  fun spegni() {
    uccidi()
    ReteFinta.spegni()
    KeystoreFinto.togli()
    val contesto = base.baseContext
    val pacchetto = campo(contesto.javaClass, "mPackageInfo").get(contesto)!!
    campo(pacchetto.javaClass, "mApplication").set(pacchetto, base)
    @Suppress("DEPRECATION")
    RuntimeEnvironment.application = base
    Thread.setDefaultUncaughtExceptionHandler(gestoreDeiCrash)
    TimeZone.setDefault(fusoDiPrima)
    Locale.setDefault(linguaDiPrima)
  }

  // --- I file ---

  /** Mette i file di un archivio al loro posto, prima che l'app nasca. */
  fun metti(zip: InputStream) = ZipInputStream(zip).use { z ->
    generateSequence { z.nextEntry }.forEach { voce ->
      val file = File(dati, voce.name)
      require(file.canonicalPath.startsWith(dati.canonicalPath)) { voce.name }
      if (voce.isDirectory) file.mkdirs() else {
        file.parentFile!!.mkdirs()
        file.outputStream().use { z.copyTo(it) }
        if (voce.time > 0) file.setLastModified(voce.time)
      }
    }
  }

  companion object {
    private val accesa = TimeSource.Monotonic.markNow()

    /** Nanosecondi veri: qui dentro `System.nanoTime()` e' l'orologio del telefono, che sta fermo finche' nessuno lo sposta. */
    fun vero(): Long = accesa.elapsedNow().inWholeNanoseconds

    fun campo(classe: Class<*>, nome: String) = generateSequence<Class<*>>(classe) { it.superclass }
      .firstNotNullOf { c -> c.declaredFields.firstOrNull { it.name == nome } }.apply { isAccessible = true }

    private fun ferma(ambito: CoroutineScope) {
      val lavoro = ambito.coroutineContext[Job] ?: return
      runBlocking { withTimeoutOrNull(10_000) { lavoro.cancelAndJoin() } }
    }

    /** I file di Kotlin dove l'app e l'engine dichiarano un DataStore di processo. Chi non c'e' in una versione si salta. */
    private val CHI_HA_UN_DATASTORE = listOf(
      "RoutineWindowStoreKt", "BarometerBaselineKt", "TutorialStoreKt", "SamplingSettingsStoreKt", "CalibrationStoreKt", "ProviderKeysStoreKt",
      "LearningKt", "NotificationStoresKt", "UnitsStoreKt", "AppearanceSettingsStoreKt", "RainTruthStoresKt", "LastFixStoreKt",
    ).map { "dev.pampa.fluidweather.core.data.$it" } + listOf(
      "dev.pampa.fluidweather.feature.settings.ReleaseSettingsStoreKt",
      "dev.antigravity.fluidengine.storage.EngineStoreKt",
      "dev.antigravity.fluidengine.ai.keys.AiKeyStoreKt",
      "dev.antigravity.fluidengine.ai.keys.AiSettingsStoreKt",
      "dev.antigravity.fluidengine.ai.mcp.McpStoresKt",
      "androidx.glance.appwidget.GlanceAppWidgetManager",
      "androidx.glance.appwidget.GlanceAppWidgetManagerKt",
      "androidx.glance.appwidget.LayoutConfigurationKt",
      "androidx.glance.appwidget.LayoutConfiguration",
    )

    /** Butta quello che l'app tiene per la vita del processo. Ritorna quanti DataStore erano aperti. */
    fun dimentica(): Int {
      var aperti = 0
      for (nome in CHI_HA_UN_DATASTORE) {
        val classe = runCatching { Class.forName(nome) }.getOrNull() ?: continue
        for (campo in classe.declaredFields.filter { java.lang.reflect.Modifier.isStatic(it.modifiers) }) {
          val delegato = runCatching { campo.apply { isAccessible = true }.get(null) }.getOrNull() ?: continue
          if (!delegato.javaClass.name.endsWith("DataStoreSingletonDelegate")) continue
          val istanza = campo(delegato.javaClass, "INSTANCE")
          if (istanza.get(delegato) != null) aperti++
          val ambito = campo(delegato.javaClass, "scope")
          ferma(ambito.get(delegato) as CoroutineScope)
          ambito.set(delegato, CoroutineScope(Dispatchers.IO + SupervisorJob()))
          istanza.set(delegato, null)
        }
      }
      // Dalla 4.0.1 il file del tema e quelli di Aria l'engine li apre da se', uno per processo.
      runCatching { Class.forName("dev.antigravity.fluidengine.storage.EngineStoreKt") }.getOrNull()?.let { classe ->
        val tema = campo(classe, "engineStore")
        if (tema.get(null) != null) aperti++
        tema.set(null, null)
      }
      runCatching { Class.forName("dev.antigravity.fluidengine.ai.keys.AiDataStores") }.getOrNull()?.let { classe ->
        val aperte = campo(classe, "named").get(null) as HashMap<*, *>
        synchronized(aperte) { aperti += aperte.size; aperte.clear() }
      }
      runCatching { campo(Class.forName("androidx.glance.appwidget.GlanceAppWidgetManager"), "dataStoreSingleton").set(null, null) }
      // La cassaforte dell'engine nuovo: una per nome, per processo.
      runCatching { Class.forName("dev.antigravity.fluidengine.vault.FluidVault") }.getOrNull()?.let { classe ->
        @Suppress("UNCHECKED_CAST")
        val casse = campo(classe, "vaults").get(null) as HashMap<String, Any>
        synchronized(casse) {
          casse.values.forEach { ferma(campo(classe, "scope").get(it) as CoroutineScope) }
          casse.clear()
        }
      }
      // L'account di Pampa: il cliente si chiude con la sua funzione, la copia locale non ne ha una.
      runCatching { Class.forName("dev.antigravity.fluidengine.account.PampaAccount") }.getOrNull()?.let { classe ->
        val config = Class.forName("dev.antigravity.fluidengine.account.AccountClientConfig")
        val account = campo(classe, "INSTANCE").get(null)
        val configure = classe.getMethod("configure", config)
        val vuota = config.getDeclaredConstructor().newInstance()
        synchronized(account) {
          try {
            configure.invoke(account, vuota)
          } catch (errore: InvocationTargetException) {
            // Fra due prove Robolectric ha gia' tolto il ricevitore insieme all'applicazione di prima.
            val causa = errore.cause
            if (causa !is IllegalArgumentException || causa.message?.startsWith("Receiver not registered:") != true) throw errore
            campo(classe, "stopWatchingStore").set(null, null)
            configure.invoke(account, vuota)
          }
        }
        campo(Class.forName("dev.antigravity.fluidengine.account.DataStoreAccountCache"), "instance").set(null, null)
      }
      // I DataStore aperti a mano (le preferenze di Aria, quelle dell'assistente di prima) non hanno un ambito da fermare: il
      // loro padrone e' gia' fermo, e qui si toglie il segno «questo file e' aperto».
      for (nome in listOf("androidx.datastore.core.okio.OkioStorage", "androidx.datastore.core.FileStorage")) {
        val aperti = runCatching { campo(Class.forName(nome), "activeFiles").get(null) as MutableSet<*> }.getOrNull() ?: continue
        aperti.clear()
      }
      return aperti
    }
  }
}

/** Il geocoder risponde sempre con [qui], a chiunque lo chieda: quello di Robolectric lo ricorda solo per l'oggetto a cui lo si dice. */
@Implements(Geocoder::class)
internal class GeocoderFinto {
  @Implementation fun getFromLocation(latitude: Double, longitude: Double, maxResults: Int): List<Address> = listOfNotNull(qui)

  companion object {
    @Volatile var qui: Address? = null
    @JvmStatic @Implementation fun isPresent(): Boolean = true
  }
}

/**
 * Il Keystore di Android, che sul computer non c'e'. Le chiavi si ricavano dal nome: un archivio cifrato in un processo si
 * riapre in un altro, come succede davvero fra due versioni della stessa app.
 */
internal object KeystoreFinto {
  val nomi: MutableSet<String> = Collections.synchronizedSet(linkedSetOf())
  private const val NOME = "AndroidKeyStore"

  fun installa() {
    nomi.clear()
    Security.removeProvider(NOME)
    Security.addProvider(Fornitore())
  }

  fun togli() = Security.removeProvider(NOME)

  fun chiave(nome: String): SecretKey = SecretKeySpec(MessageDigest.getInstance("SHA-256").digest("finta:$nome".toByteArray()), "AES")

  @Suppress("DEPRECATION")
  private class Fornitore : Provider(NOME, 1.0, "Keystore finto per la prova dell'aggiornamento") {
    init {
      put("KeyStore.$NOME", Archivio::class.java.name)
      put("KeyGenerator.AES", Generatore::class.java.name)
    }
  }

  class Archivio : KeyStoreSpi() {
    override fun engineGetKey(alias: String, password: CharArray?): Key? = if (alias in nomi) chiave(alias) else null
    override fun engineGetCertificateChain(alias: String?): Array<Certificate>? = null
    override fun engineGetCertificate(alias: String?): Certificate? = null
    override fun engineGetCreationDate(alias: String?): Date = Date(0)
    override fun engineSetKeyEntry(alias: String, key: Key?, password: CharArray?, chain: Array<out Certificate>?) { nomi += alias }
    override fun engineSetKeyEntry(alias: String, key: ByteArray?, chain: Array<out Certificate>?) { nomi += alias }
    override fun engineSetCertificateEntry(alias: String?, cert: Certificate?) = Unit
    override fun engineDeleteEntry(alias: String) { nomi -= alias }
    override fun engineAliases(): Enumeration<String> = Collections.enumeration(nomi.toList())
    override fun engineContainsAlias(alias: String): Boolean = alias in nomi
    override fun engineSize(): Int = nomi.size
    override fun engineIsKeyEntry(alias: String): Boolean = alias in nomi
    override fun engineIsCertificateEntry(alias: String?): Boolean = false
    override fun engineGetCertificateAlias(cert: Certificate?): String? = null
    override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
    override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
  }

  class Generatore : KeyGeneratorSpi() {
    private var nome: String? = null
    override fun engineInit(random: SecureRandom?) = Unit
    override fun engineInit(params: AlgorithmParameterSpec?, random: SecureRandom?) { nome = (params as KeyGenParameterSpec).keystoreAlias }
    override fun engineInit(keysize: Int, random: SecureRandom?) = Unit
    override fun engineGenerateKey(): SecretKey = requireNotNull(nome) { "manca il nome della chiave" }.let { nomi += it; chiave(it) }
  }
}
