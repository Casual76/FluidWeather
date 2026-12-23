package dev.pampa.fluidweather.core.ai.tools

import android.content.res.Resources
import dev.antigravity.fluidengine.ai.tools.Args.double
import dev.antigravity.fluidengine.ai.tools.Args.str
import dev.antigravity.fluidengine.ai.tools.AiTool
import dev.antigravity.fluidengine.ai.tools.AiToolGroup
import dev.antigravity.fluidengine.ai.tools.Schema
import dev.antigravity.fluidengine.ai.tools.ToolCard
import dev.antigravity.fluidengine.ai.tools.ToolError
import dev.antigravity.fluidengine.ai.tools.ToolExecution
import dev.antigravity.fluidengine.ai.tools.ToolFreshness
import dev.antigravity.fluidengine.ai.tools.ToolOperationRef
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.antigravity.fluidengine.ai.tools.ToolRegistry
import dev.antigravity.fluidengine.ai.tools.ToolResultDetails
import dev.pampa.fluidweather.core.ai.data.AiDataSources
import dev.pampa.fluidweather.core.ai.data.PlaceSearchException
import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.ai.data.WeatherPlaceResolver
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.DataFreshness
import dev.pampa.fluidweather.core.model.WeatherZones
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.strings.UnitFormatter
import java.time.ZoneId
import java.util.Locale
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * I gruppi del catalogo esposto ad Aria tramite `WeatherToolHostProvider`.
 */
enum class ToolGroup(
  override val id: String,
  override val statusKey: String,
  override val hint: String,
  override val awaitsConfirmation: Boolean = false,
) : AiToolGroup {
  PLACES("luogo", "places", "cercare o elencare localita', salvate o nuove"),
  NOWCAST("nowcast", "nowcast", "il barometro del telefono: probabilita' di pioggia nelle prossime 6 ore, pressione, tendenza, fattori"),
  HOURLY("orario", "hourly", "il tempo di adesso e ora per ora (temperatura, vento, umidita', UV, nuvole), quando conviene un'attivita' all'aperto, il meteo lungo un viaggio"),
  DAILY("giornaliero", "daily", "i prossimi giorni: minime, massime, pioggia, vento, alba e tramonto per giorno"),
  PRECIP("precipitazioni", "precip", "pioggia o neve nelle prossime ore, quando inizia e finisce, il radar (intensita', celle in arrivo)"),
  AIR("aria", "air", "qualita' dell'aria, inquinanti, pollini"),
  SKY("cielo", "sky", "sole (alba, tramonto, crepuscoli, durata del giorno) e luna (fase, sorgere, distanza)"),
  PROVIDERS("provider", "providers", "i servizi meteo usati, il confronto fra le loro previsioni, la classifica di chi ci prende di piu' qui"),
  ALERTS("allerte", "alerts", "allerte ufficiali della protezione civile e stato delle notifiche dell'app"),
  APP(
    "app",
    "app",
    "azioni nell'app: cambiare localita', aprire pagine, avviare le misure ravvicinate o la taratura del barometro, registrare un'osservazione, salvare un posto",
    awaitsConfirmation = true,
  );

  companion object {
    fun fromId(id: String?): ToolGroup? = entries.firstOrNull { it.id == id?.trim()?.lowercase() }
  }
}

/** Cosa un tool puo' toccare mentre gira: i dati dell'app, le unita' dell'utente, l'ora, il posto. */
class ToolContext(
  private val sourcesProvider: () -> AiDataSources,
  private val unitsProvider: () -> UnitFormatter,
  private val resourcesProvider: () -> Resources,
  val locale: Locale,
  val zone: ZoneId,
  val nowMillis: Long,
  /** La localita' mostrata in home, gia' risolta; null se il telefono non sa dov'e'. */
  val selected: ResolvedPlace?,
  val actionsEnabled: Boolean,
  val actions: ActionSink,
  /** Orologio del turno: in produzione `System::currentTimeMillis`, nei test JVM deterministico. */
  val clock: () -> Long = { nowMillis },
  /** Token opaco di sessione/generazione catturato dal bridge PampAI in `context()` e riverificato in `describe`/`run`/azioni. */
  val sessionStamp: Any? = null,
  /** Chiave stabile del target risolto al momento di `describe()` (es. `obs:<id>` / `place:<id>`), verificata dentro `execute()`. */
  val expectedTargetKey: String? = null,
  /**
   * Ondata 2c-4b · Lo strumento sta per mettere nel risultato testo di terzi (il testo di un ente nelle allerte): la sessione
   * di «Chiedi ad Aria» lo segna, e una chat aperta da quella risposta con «Continua in PampAI» nasce non fidata.
   */
  val onThirdPartyText: () -> Unit = {},
) {
  /** Pigri, cosi' un test JVM costruisce un contesto senza Android sotto. */
  val sources: AiDataSources by lazy { sourcesProvider() }
  val units: UnitFormatter by lazy { unitsProvider() }
  val resources: Resources by lazy { resourcesProvider() }

  fun withExpectedTargetKey(targetKey: String?): ToolContext = ToolContext(
    sourcesProvider = sourcesProvider,
    unitsProvider = unitsProvider,
    resourcesProvider = resourcesProvider,
    locale = locale,
    zone = zone,
    nowMillis = nowMillis,
    selected = selected,
    actionsEnabled = actionsEnabled,
    actions = actions,
    clock = clock,
    sessionStamp = sessionStamp,
    expectedTargetKey = targetKey,
    onThirdPartyText = onThirdPartyText,
  )

  fun string(res: Int): String = resources.getString(res)
  fun string(res: Int, vararg args: Any): String = resources.getString(res, *args)
  val isItalian: Boolean get() = locale.language.equals("it", ignoreCase = true)
}

/**
 * Un tool del meteo, nel vocabolario di `engine-ai` (protocollo v2).
 *
 * I tool semplici implementano [answer]; i tool che producono schede [ToolCard] validate o esiti
 * tipizzati di scrittura (`ToolOutcome`, `ToolOperationRef`, `ToolFreshness`) sovrascrivono
 * [execute].
 */
abstract class WeatherTool : AiTool<ToolContext> {
  abstract override val group: ToolGroup

  /** Testo compatto per il modello: righe `chiave: valore`, mai JSON verboso. */
  open suspend fun answer(args: JsonObject, ctx: ToolContext): String = ""

  /** Punto di estensione v2: restituisce testo + eventuali `ToolResultDetails` e `ToolCard`. */
  protected open suspend fun execute(
    args: JsonObject,
    ctx: ToolContext,
    execution: ToolExecution?,
  ): ToolOutput {
    val text = answer(args, ctx)
    return if (text.startsWith("errore")) {
      ToolOutput.error(text.removePrefix("errore:").trim())
    } else {
      ToolOutput(text)
    }
  }

  final override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput = executeOrSay(args, ctx, execution = null)

  final override suspend fun run(args: JsonObject, ctx: ToolContext, execution: ToolExecution): ToolOutput =
    executeOrSay(args, ctx, execution)

  /** Una ricerca non riuscita non e' «localita' non trovata»: si dice che cosa manca. */
  private suspend fun executeOrSay(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput = try {
    execute(args, ctx, execution)
  } catch (failure: PlaceSearchException) {
    ToolOutput.error(ToolFailure.of(failure).text(ctx))
  }

  override val isAction: Boolean get() = group == ToolGroup.APP
  override val needsConfirmation: Boolean get() = name in WRITES

  /**
   * Identita' univoca e stabile del target risolto per `describe()` / `run()` (es. `obs:<id>` o `place:<id>`),
   * distinta dal solo testo di conferma: impedisce che due record diversi con la stessa etichetta
   * (es. due osservazioni nella stessa minuta con la stessa condizione) vengano confusi fra `describe` e `run`.
   */
  open suspend fun confirmationTargetKey(args: JsonObject, ctx: ToolContext): String? = null

  protected fun actionOutput(
    outcome: ActionOutcome,
    doneText: String,
    execution: ToolExecution?,
    card: ToolCard? = null,
    actionsOffText: String = DEFAULT_ACTIONS_OFF,
  ): ToolOutput = when (outcome) {
    ActionOutcome.DONE -> ToolOutput(
      text = doneText,
      result = ToolResultDetails(
        outcome = ToolOutcome.COMPLETED,
        operation = execution?.let { ToolOperationRef(it.operationId, "fluidweather") },
        card = card?.validated(),
      ),
    )
    ActionOutcome.REJECTED -> ToolOutput(
      text = "l'utente ha annullato",
      result = ToolResultDetails(
        outcome = ToolOutcome.ERROR,
        operation = execution?.let { ToolOperationRef(it.operationId, "fluidweather") },
        error = ToolError("rejected", "l'utente ha annullato", retryable = false),
      ),
    )
    ActionOutcome.TIMEOUT -> ToolOutput(
      text = "nessuna conferma dall'utente: non fatto",
      result = ToolResultDetails(
        outcome = ToolOutcome.ERROR,
        operation = execution?.let { ToolOperationRef(it.operationId, "fluidweather") },
        error = ToolError("timeout", "nessuna conferma dall'utente", retryable = false),
      ),
    )
    ActionOutcome.UNAVAILABLE -> ToolOutput(
      text = actionsOffText,
      result = ToolResultDetails(
        outcome = ToolOutcome.ERROR,
        operation = execution?.let { ToolOperationRef(it.operationId, "fluidweather") },
        error = ToolError("unavailable", actionsOffText, retryable = false),
      ),
    )
  }

  companion object {
    internal const val DEFAULT_ACTIONS_OFF =
      "azione non disponibile al momento: l'utente puo' completarla direttamente in FluidWeather"

    /** I tool che scrivono qualcosa: sul ponte richiedono conferma esplicita con `describe()`. */
    val WRITES = setOf(
      "avvia_raffica",
      "registra_osservazione",
      "salva_luogo",
      "localita_rimuovi",
      "osservazione_elimina",
      "avvia_taratura",
    )
  }
}

/** Freschezza onesta dello snapshot: marca `stale = true` quando supera `DataAge.STALE_AFTER_MILLIS`. */
internal fun snapshotFreshness(snapshot: WeatherSnapshot, nowMillis: Long): ToolFreshness {
  val stale = DataAge.of(snapshot.fetchedAtMillis, nowMillis) != DataFreshness.FRESH
  return ToolFreshness(observedAtMillis = snapshot.fetchedAtMillis, stale = stale)
}

/** Il parametro che quasi ogni tool ha: dove. */
val Schema.place: JsonObject
  get() = Schema.str("localita': nome di un posto salvato, un posto qualsiasi, oppure vuoto per quella selezionata")

/** Coordinate esplicite opzionali in alternativa o supporto a `luogo` (PampAI v2.1). */
val Schema.latitude: JsonObject
  get() = buildJsonObject {
    put("type", "number")
    put("description", "latitudine decimale opzionale (-90..90), da passare insieme a lon")
    put("minimum", -90)
    put("maximum", 90)
  }

val Schema.longitude: JsonObject
  get() = buildJsonObject {
    put("type", "number")
    put("description", "longitudine decimale opzionale (-180..180), da passare insieme a lat")
    put("minimum", -180)
    put("maximum", 180)
  }

/** Mappa parametri standard con `luogo`, `lat`, `lon` piu' eventuali parametri specifici del tool. */
fun Schema.placeParams(vararg extra: Pair<String, JsonObject>): Map<String, JsonObject> = linkedMapOf(
  "luogo" to place,
  "lat" to latitude,
  "lon" to longitude,
  *extra,
)

/**
 * Risolve il luogo da `args`: se `lat` e `lon` sono entrambi presenti e validi li usa direttamente
 * (evitando ambiguita' di geocoding); se uno solo dei due e' passato o sono fuori scala fallisce
 * chiuso (`null`); altrimenti usa il parametro testuale `luogo`.
 */
suspend fun WeatherPlaceResolver.resolveFromArgs(
  args: JsonObject,
  selected: ResolvedPlace?,
): ResolvedPlace? {
  val lat = args.double("lat")
  val lon = args.double("lon")
  if (lat != null || lon != null) {
    if (lat == null || lon == null) return null
    if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
    return resolveCoordinates(args.str("luogo"), lat, lon, selected)
  }
  return resolve(args.str("luogo"), selected)
}

/** Il catalogo dei tool del meteo, coi gruppi dell'app e il gruppo delle azioni che si spegne. */
fun weatherRegistry(tools: List<WeatherTool>): ToolRegistry<ToolContext> =
  ToolRegistry(tools, groups = ToolGroup.entries, actionGroup = ToolGroup.APP)

/**
 * Il contesto nel fuso del posto, per gli strumenti che non leggono una previsione. Un posto senza fuso salvato lo prende
 * dalla sua istantanea, anche a costo di un giro: un'alba nell'ora del telefono sarebbe sbagliata di ore.
 */
internal suspend fun WeatherPlaceResolver.contextAt(place: ResolvedPlace, ctx: ToolContext): ToolContext {
  if (WeatherZones.validId(place.zoneId) != null) return ctx.atPlace(place, null)
  val snapshot = cachedSnapshot(place) ?: if (place.isGps) null else snapshot(place)
  return ctx.atPlace(place, snapshot)
}

/** Preserve request capabilities while formatting a consulted place's actual zone. */
internal fun ToolContext.atPlace(place: ResolvedPlace, snapshot: WeatherSnapshot?): ToolContext {
  val resolved = WeatherZones.resolve(
    place.zoneId,
    dev.pampa.fluidweather.core.ai.grounding.consultedSnapshotZone(place, snapshot),
    ZoneId.systemDefault(),
  )
  return ToolContext(
    sourcesProvider = { sources },
    unitsProvider = { units },
    resourcesProvider = { resources },
    locale = locale,
    zone = resolved.zoneId,
    nowMillis = clock(),
    selected = selected,
    actionsEnabled = actionsEnabled,
    actions = actions,
    clock = clock,
    sessionStamp = sessionStamp,
    expectedTargetKey = expectedTargetKey,
    onThirdPartyText = onThirdPartyText,
  )
}
