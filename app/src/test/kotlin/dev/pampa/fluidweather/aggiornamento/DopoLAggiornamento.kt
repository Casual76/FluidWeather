package dev.pampa.fluidweather.aggiornamento

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.FluidWeatherApp
import dev.pampa.fluidweather.core.cycle.CycleOutcome
import dev.pampa.fluidweather.core.cycle.CycleTrigger
import dev.pampa.fluidweather.nowcast.verdict.ModelVersions
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.robolectric.Shadows.shadowOf

/**
 * Un telefono con dentro l'archivio lasciato dalla 2.1.3, e sopra l'app di oggi appena aggiornata. I file si mettono **prima**
 * che nasca il grafo, come succede davvero: Android cambia l'APK e i dati restano dove sono.
 */
internal class DopoLAggiornamento(archivio: String, adesso: Long = MeteoFinto.T0 + 12 * 60_000L, casa: Triple<Double, Double, Double?> = BOLOGNA, permessi: Boolean = true) {
  val telefono = TelefonoFinto(adesso)
  /** Quello che ne diceva la 2.1.3, scritto dalle sue classi. */
  val prima = JSONObject(risorsa("$archivio.json").bufferedReader().readText())
  lateinit var app: FluidWeatherApp
    private set
  val graph: AppGraph get() = app.graph

  init {
    MeteoFinto.oggi = MeteoFinto.PIOGGIA_DI_OGGI
    MeteoFinto.intensita = 1.4
    MeteoFinto.quartiBagnati = true
    if (permessi) {
      telefono.concediLaPosizioneDuranteLUso()
      telefono.concedi(Manifest.permission.POST_NOTIFICATIONS)
    }
    telefono.sta(casa.first, casa.second, casa.third)
    telefono.metti(risorsa("$archivio.zip"))
    // Il widget che era sulla schermata c'e' ancora: Android lo ricorda per nome del ricevitore, che quindi non puo' cambiare.
    val widget = prima.getJSONObject("chiavi").getJSONObject("GlanceAppWidgetManager").optString("list::Providers").removePrefix("Set ")
    if (widget.isNotBlank()) {
      val info = AppWidgetProviderInfo().apply { provider = ComponentName(telefono.base, widget) }
      shadowOf(AppWidgetManager.getInstance(telefono.base)).apply { addInstalledProvider(info); addBoundWidget(7, info) }
    }
    // Le chiavi del Keystore sopravvivono all'aggiornamento come i file.
    if (!prima.getJSONObject("chiavi").isNull("ai_keys")) KeystoreFinto.nomi += "fluidweather.ai"
  }

  /** Android ha cambiato l'APK: il processo nasce per dire che e' stato sostituito, e finisce quello che ha da fare all'avvio. */
  fun aggiorna(secondi: Int = 60): AppGraph = apri(secondi).also { telefono.annuncia(Intent.ACTION_MY_PACKAGE_REPLACED); telefono.respira(700) }

  fun apri(secondi: Int = 60): AppGraph {
    app = telefono.avvia(FluidWeatherApp::class.java) { it.graph }
    // L'ultima cosa che si vede da fuori dell'avvio: le mappe del modello portano la versione di oggi.
    telefono.aspettaChe("il primo avvio", secondi) { telefono.fai { app.graph.learningStore.snapshot().version } == VERSIONE_DELLE_MAPPE }
    telefono.respira(700)
    return app.graph
  }

  fun riapri(): AppGraph {
    telefono.uccidi()
    return apri()
  }

  fun inventario(): JSONObject = telefono.fai { Inventario.di(graph) }

  fun giro(motivo: CycleTrigger = CycleTrigger.SAMPLING_PASS): CycleOutcome = telefono.fai { graph.backgroundCycle.run(motivo) }

  fun vaiA(istante: Long, dove: Triple<Double, Double, Double?> = BOLOGNA) {
    telefono.vaiA(istante)
    telefono.sta(dove.first, dove.second, dove.third)
  }

  /** Le notifiche in tendina: «canale: titolo · testo». */
  fun inTendina(): List<String> = shadowOf(telefono.base.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).allNotifications
    .filterNot { it.flags and Notification.FLAG_GROUP_SUMMARY != 0 }
    .map { "${it.channelId}: ${it.extras.getCharSequence(Notification.EXTRA_TITLE)} · ${it.extras.getCharSequence(Notification.EXTRA_TEXT)}" }

  /** Mette mano a un file di preferenze prima che l'app nasca, col DataStore vero. */
  fun ritocca(file: String, come: (MutablePreferences) -> Unit) {
    val ambito = CoroutineScope(Dispatchers.IO + SupervisorJob())
    telefono.fai { PreferenceDataStoreFactory.create(scope = ambito) { File(telefono.dati, "files/datastore/$file.preferences_pb") }.edit { come(it) } }
    ambito.cancel()
    TelefonoFinto.dimentica()
  }

  val fileDelDatabase: File get() = File(telefono.dati, "databases/fluidweather.db")

  /**
   * Ogni tabella della 2.1.3, riga per riga e con le sue colonne: quelle aggiunte dopo non si guardano. Legge il file, quindi si
   * chiama ad app chiusa. E' piu' severo dell'inventario, che passa dall'app e non vede le righe che lei scarta.
   */
  fun tabelle(colonne: Map<String, List<String>>? = null): Map<String, Pair<List<String>, List<String>>> = sulDatabase { db ->
    val nomi = colonne?.keys ?: db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata', 'room_master_table')", null)
      .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
    nomi.associateWith { tabella ->
      val quali = colonne?.getValue(tabella) ?: db.rawQuery("PRAGMA table_info($tabella)", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(1)) } }
      quali to db.rawQuery("SELECT ${quali.joinToString { "`$it`" }} FROM $tabella", null).use { c -> buildList { while (c.moveToNext()) add(quali.indices.joinToString("|") { c.getString(it) ?: "-" }) } }.sorted()
    }
  }

  /** Che cosa manca o e' di troppo rispetto a [prima], tabella per tabella; vuoto se sono uguali. */
  fun diverse(prima: Map<String, Pair<List<String>, List<String>>>): List<String> {
    val adesso = tabelle(prima.mapValues { it.value.first })
    return prima.mapNotNull { (nome, tabella) ->
      val righe = adesso.getValue(nome).second
      if (righe == tabella.second) null
      else "$nome: ${tabella.second.size} righe, ora ${righe.size}; sparita ${(tabella.second - righe.toSet()).firstOrNull()}, nuova ${(righe - tabella.second.toSet()).firstOrNull()}"
    }
  }

  /** Mette mano al database prima che l'app nasca. */
  fun <T> sulDatabase(cosa: (SQLiteDatabase) -> T): T = SQLiteDatabase.openDatabase(fileDelDatabase.path, null, SQLiteDatabase.OPEN_READWRITE).use(cosa)

  fun spegni() {
    MeteoFinto.oggi = MeteoFinto.PIOGGIA_DI_OGGI
    telefono.spegni()
  }

  companion object {
    val BOLOGNA: Triple<Double, Double, Double?> = Triple(44.4938, 11.3387, 54.0)
    val BOLZANO: Triple<Double, Double, Double?> = Triple(46.4983, 11.3548, 262.0)
    val VERSIONE_DELLE_MAPPE: String = dev.pampa.fluidweather.nowcast.learning.PlattRefitPolicy.VERSION
    val MODELLO: String = ModelVersions.TAG

    fun risorsa(nome: String): InputStream =
      checkNotNull(DopoLAggiornamento::class.java.classLoader!!.getResourceAsStream("aggiornamento-2.1.3/$nome")) { "manca $nome: si rifa' con tools/aggiornamento-2.1.3/LEGGIMI.md" }
  }
}
