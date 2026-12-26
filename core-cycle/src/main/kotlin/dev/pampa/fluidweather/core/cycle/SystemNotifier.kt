package dev.pampa.fluidweather.core.cycle

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.notify.FluidNotifyAction
import dev.antigravity.fluidengine.notify.FluidNotifyChannel
import dev.antigravity.fluidengine.notify.FluidNotifyConfig
import dev.antigravity.fluidengine.notify.FluidNotifyEvent
import dev.antigravity.fluidengine.notify.FluidNotifyImportance
import dev.antigravity.fluidengine.notify.FluidNotifyLabels
import dev.antigravity.fluidengine.notify.FluidNotifyMessage
import dev.pampa.fluidweather.core.model.AppNotification
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.strings.descriptionRes
import dev.pampa.fluidweather.strings.labelRes

/** Chiavi stabili delle azioni interattive sulle notifiche (arrivate a `FluidNotifyConfig.onEvent`). */
object NotificationActionKeys {
  const val OPEN_RADAR = "fw:open_radar"
  const val SNOOZE_30M = "fw:snooze_30m"
  const val MARK_SEEN = "fw:mark_seen"
  const val FEEDBACK_USEFUL = "fw:feedback_useful"
  const val FEEDBACK_TOO_FREQUENT = "fw:feedback_too_frequent"
  const val FOLLOW_RAIN = "fw:follow_rain"

  private const val PLACE = "?placeId="

  /** Il tasto non passa dall'indirizzo della notifica: il posto di cui parla se lo porta nella chiave. */
  fun withPlaceOf(key: String, open: String): String =
    if (key == OPEN_RADAR && PLACE in open) key + PLACE + open.substringAfter(PLACE) else key

  fun placeIn(key: String): Long? = key.substringAfter(PLACE, "").let { if (it == "gps") Place.GPS_ID else it.toLongOrNull() }

  fun bare(key: String): String = key.substringBefore(PLACE)
}

/**
 * Configurazione dei quattro canali storici di FluidWeather dentro `engine-notify` (Fluid Engine 4.0).
 *
 * Gli id (`nowcast-alert`, `precipitation`, `official-alerts`, `daily-summary`) restano identici:
 * Android ricorda suono, vibrazione e importanza scelti dall'utente per id. I canali obsoleti dei
 * vecchi servizi in primo piano (`calibration`, `surveillance`), ora gestiti dal canale unificato
 * `fluid.live`, vengono rimossi silenziosamente all'avvio.
 */
object WeatherNotifyChannels {

  private val LEGACY_SERVICE_CHANNELS = listOf("calibration", "surveillance")

  fun deepLinkFor(kind: NotificationChannelKind, placeId: Long? = null): String = placeLink(
    when (kind) {
      NotificationChannelKind.NOWCAST_ALERT -> "nowcast"
      NotificationChannelKind.PRECIPITATION -> "precipitation"
      NotificationChannelKind.OFFICIAL_ALERTS -> "home"
      NotificationChannelKind.DAILY_SUMMARY -> "daily"
    },
    placeId,
  )

  /** Come AppDeepLink dei widget: numero vero del posto, oppure «gps». */
  internal fun placeLink(page: String, placeId: Long?): String {
    val address = "fluidweather://open/$page"
    if (placeId == null) return address
    return "$address?placeId=" + if (placeId == Place.GPS_ID) "gps" else placeId.toString()
  }

  fun threadFor(kind: NotificationChannelKind): String? = when (kind) {
    NotificationChannelKind.OFFICIAL_ALERTS -> kind.id
    NotificationChannelKind.NOWCAST_ALERT,
    NotificationChannelKind.PRECIPITATION,
    NotificationChannelKind.DAILY_SUMMARY,
    -> null
  }

  fun messageId(id: Int): String = "fw-$id"

  fun importanceFor(kind: NotificationChannelKind): FluidNotifyImportance =
    if (kind.highImportance) FluidNotifyImportance.Urgent else FluidNotifyImportance.Normal

  fun categoryFor(kind: NotificationChannelKind): String = when (kind) {
    NotificationChannelKind.NOWCAST_ALERT,
    NotificationChannelKind.OFFICIAL_ALERTS,
    -> NotificationCompat.CATEGORY_ALARM
    NotificationChannelKind.PRECIPITATION,
    NotificationChannelKind.DAILY_SUMMARY,
    -> NotificationCompat.CATEGORY_STATUS
  }

  fun channels(context: Context): List<FluidNotifyChannel> = buildChannels(
    language = FluidLanguage.of(context),
    nameFor = { kind -> context.getString(kind.labelRes()) },
    descriptionFor = { kind -> context.getString(kind.descriptionRes()) },
  )

  /** Costruzione pura dei 4 canali (testabile su JVM senza Context). */
  internal fun buildChannels(
    language: FluidLanguage,
    nameFor: (NotificationChannelKind) -> String,
    descriptionFor: (NotificationChannelKind) -> String,
  ): List<FluidNotifyChannel> {
    val officialSummary: (Int) -> String = if (language == FluidLanguage.Italian) {
      { count -> if (count == 1) "1 allerta ufficiale" else "$count allerte ufficiali" }
    } else {
      { count -> if (count == 1) "1 official alert" else "$count official alerts" }
    }
    val defaultSummary: (Int) -> String = if (language == FluidLanguage.Italian) {
      { count -> if (count == 1) "1 notifica" else "$count notifiche" }
    } else {
      { count -> if (count == 1) "1 notification" else "$count notifications" }
    }
    return NotificationChannelKind.entries.map { kind ->
      FluidNotifyChannel(
        id = kind.id,
        name = nameFor(kind),
        description = descriptionFor(kind),
        importance = importanceFor(kind),
        summary = if (kind == NotificationChannelKind.OFFICIAL_ALERTS) officialSummary else defaultSummary,
        // FluidWeather gestisce in proprio il riepilogo mattutino: allerte e avvisi arrivano subito.
        digestible = false,
        category = categoryFor(kind),
      )
    }
  }

  /**
   * Registra (o aggiorna dopo cambio lingua) canali, icona, parole e gestore eventi dell'engine.
   * Idempotente: Android aggiorna nome e descrizione senza toccare l'importanza scelta dall'utente.
   */
  fun install(
    context: Context,
    launchActivity: Class<out Activity>? = null,
    onEvent: (FluidNotifyEvent) -> Unit = {},
  ): FluidNotify {
    val config = FluidNotifyConfig(
      channels = channels(context),
      smallIcon = R.drawable.ic_notification,
      labels = FluidNotifyLabels.of(FluidLanguage.of(context)),
      launchActivity = launchActivity,
      onEvent = onEvent,
    )
    val notify = FluidNotify.install(context, config)
    val manager = context.getSystemService(NotificationManager::class.java)
    LEGACY_SERVICE_CHANNELS.forEach { legacyId ->
      runCatching { manager?.deleteNotificationChannel(legacyId) }
    }
    return notify
  }

  /** Converte una [AppNotification] nel modello dati di `engine-notify`. */
  fun toMessage(notification: AppNotification): FluidNotifyMessage {
    val body = notification.bigText?.takeIf { it.isNotBlank() } ?: notification.text
    val open = notification.openDeepLink ?: deepLinkFor(notification.channel)
    return FluidNotifyMessage(
      id = messageId(notification.id),
      channel = notification.channel.id,
      title = notification.title,
      text = body,
      thread = threadFor(notification.channel),
      open = open,
      actions = notification.actions.take(3).map { action ->
        FluidNotifyAction(label = action.label, key = NotificationActionKeys.withPlaceOf(action.key, open), opensApp = action.opensApp)
      },
      urgent = true,
      sensitive = notification.sensitive,
      onlyAlertOnce = notification.onlyAlertOnce,
    )
  }
}

/**
 * Compatibilita' con i punti che assicurano l'esistenza dei canali prima di pubblicare.
 * Delega a [WeatherNotifyChannels] e `FluidNotify`.
 */
object NotificationChannels {

  fun ensure(context: Context) {
    val notify = FluidNotify.get(context)
    if (notify.channel(NotificationChannelKind.NOWCAST_ALERT.id) == null) {
      WeatherNotifyChannels.install(context, launchActivity = notify.config.launchActivity)
    } else {
      notify.ensureChannels()
    }
  }
}

/** L'id con cui l'engine pubblica ogni messaggio (`FluidNotify.MessageNotificationId`); li distingue l'etichetta. */
private const val ENGINE_MESSAGE_ID = 0x5F1E

/** Consegna nella tendina di sistema tramite `FluidNotify`. Sa quando NON puo' e lo dice. */
class SystemNotifier(private val context: Context, private val clock: () -> Long = System::currentTimeMillis) {

  fun canPost(): Boolean {
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
    }
    return true
  }

  fun canPostSummary(): Boolean {
    if (!canPost()) return false
    val channel = context.getSystemService(NotificationManager::class.java)
      ?.getNotificationChannel(NotificationChannelKind.DAILY_SUMMARY.id)
    return channel?.importance != NotificationManager.IMPORTANCE_NONE
  }

  /** Vero se consegnata; falso se Android o il canale non ce lo lasciano fare. */
  fun post(notification: AppNotification): Boolean {
    if (!canPost() || notification.title.isBlank()) return false
    val notify = FluidNotify.get(context)
    if (notify.channel(notification.channel.id) == null) {
      WeatherNotifyChannels.install(context, launchActivity = notify.config.launchActivity)
    }
    // Rimuove eventuali notifiche numeriche residue pubblicate prima della migrazione a engine-notify
    // per evitare doppioni accanto alla nuova notifica taggata `fluid.msg/fw-N`.
    runCatching { NotificationManagerCompat.from(context).cancel(notification.id) }
    val message = WeatherNotifyChannels.toMessage(notification)
    val posted = runCatching {
      notify.post(message).posted
    }.getOrDefault(false)
    if (posted) scheduleEnd(notification.id, notification)
    return posted
  }

  /** Aggiorna in silenzio una notifica ancora in tendina; chi l'ha gia' chiusa non la rivede. */
  fun refresh(notification: AppNotification) {
    if (isShowing(notification.id)) post(notification)
  }

  fun isShowing(id: Int): Boolean = runCatching {
    context.getSystemService(NotificationManager::class.java).activeNotifications.any { it.tag == engineTag(id) }
  }.getOrDefault(false)

  /**
   * Rimette in tendina senza suonare. L'engine fa tacere solo gli aggiornamenti di cio' che c'e' gia': perche' il suo lo
   * sia, prima ce ne mettiamo noi una muta, con la stessa identita'.
   */
  fun restore(notification: AppNotification): Boolean {
    if (!canPost()) return false
    NotificationChannels.ensure(context)
    val silent = NotificationCompat.Builder(context, notification.channel.id).setSmallIcon(R.drawable.ic_notification)
      .setContentTitle(notification.title).setContentText(notification.text).setSilent(true).build()
    runCatching { context.getSystemService(NotificationManager::class.java).notify(engineTag(notification.id), ENGINE_MESSAGE_ID, silent) }
    return post(notification.copy(onlyAlertOnce = true))
  }

  private fun engineTag(id: Int) = "fluid.msg/" + WeatherNotifyChannels.messageId(id)

  /**
   * L'engine non ha una scadenza per le notifiche: la toglie, o la fa passare alla finestra dopo
   * ([AppNotification.next]), una sveglia che non accende il telefono e scatta al primo risveglio. Un riavvio
   * porta via insieme la sveglia e la notifica. Conta il tempo che passa, non l'ora: un avviso dato col telefono avanti
   * se ne andrebbe solo quel giorno. La fine di un'allerta ufficiale invece l'ha scritta chi l'ha emessa, e vale quella: se il
   * telefono era avanti, rimessa l'ora la sveglia si sposta da sola.
   */
  private fun scheduleEnd(id: Int, notification: AppNotification?) {
    val alarms = context.getSystemService(AlarmManager::class.java) ?: return
    val intent = Intent(context, NotificationExpiryReceiver::class.java).putExtra(NotificationExpiryReceiver.EXTRA_ID, id)
      .putExtra(NotificationExpiryReceiver.EXTRA_NEXT, notification?.next?.toBundle())
    val end = PendingIntent.getBroadcast(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val atMillis = notification?.nextAtMillis ?: notification?.expiresAtMillis
    if (atMillis == null) alarms.cancel(end)
    else if (notification?.channel == NotificationChannelKind.OFFICIAL_ALERTS) alarms.set(AlarmManager.RTC, atMillis, end)
    else alarms.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + atMillis - clock(), end)
  }

  fun cancel(id: Int) {
    scheduleEnd(id, null)
    runCatching { FluidNotify.get(context).cancel(WeatherNotifyChannels.messageId(id)) }
    // Pulisce anche eventuali notifiche numeriche residue pubblicate prima della migrazione a engine-notify.
    runCatching { NotificationManagerCompat.from(context).cancel(id) }
  }

  /** «Cancella tutti i dati»: un avviso dice dove si e' e, col nome di un momento, che cosa si fa. Via tutti, con la loro sveglia. */
  fun clear() {
    val prefix = engineTag(0).removeSuffix("0")
    context.getSystemService(NotificationManager::class.java).activeNotifications
      .mapNotNull { it.tag?.takeIf { tag -> tag.startsWith(prefix) }?.removePrefix(prefix)?.toIntOrNull() }
      .forEach(::cancel)
  }
}

/** Toglie dalla tendina una notifica che non e' piu' vera ([AppNotification.expiresAtMillis]), o ci mette la successiva. */
class NotificationExpiryReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val id = intent.getIntExtra(EXTRA_ID, 0)
    if (id == 0) return
    val notifier = SystemNotifier(context.applicationContext)
    val next = intent.getBundleExtra(EXTRA_NEXT)?.toNotification()
    if (next != null) notifier.refresh(next) else notifier.cancel(id)
  }

  internal companion object {
    const val EXTRA_ID = "notification_id"
    const val EXTRA_NEXT = "notification_next"
  }
}

/** Solo cio' che serve a una finestra successiva: aggiorna in silenzio, senza azioni. */
private fun AppNotification.toBundle(): Bundle = Bundle().apply {
  putString("channel", channel.name)
  putInt("id", id)
  putString("title", title)
  putString("text", text)
  putString("big", bigText)
  putString("open", openDeepLink)
  expiresAtMillis?.let { putLong("expires", it) }
  nextAtMillis?.let { putLong("nextAt", it) }
  next?.let { putBundle("next", it.toBundle()) }
}

private fun Bundle.toNotification(): AppNotification? {
  fun time(key: String) = if (containsKey(key)) getLong(key) else null
  return AppNotification(
    channel = NotificationChannelKind.entries.firstOrNull { it.name == getString("channel") } ?: return null,
    id = getInt("id"),
    title = getString("title") ?: return null,
    text = getString("text").orEmpty(),
    bigText = getString("big"),
    openDeepLink = getString("open"),
    onlyAlertOnce = true,
    expiresAtMillis = time("expires"),
    next = getBundle("next")?.toNotification(),
    nextAtMillis = time("nextAt"),
  )
}
