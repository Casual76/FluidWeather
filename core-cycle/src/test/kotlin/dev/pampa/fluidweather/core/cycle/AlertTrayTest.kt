package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.model.AppNotification
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import dev.pampa.fluidweather.core.model.OfficialLineageMark
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** La tendina come la vede chi usa il telefono, giro dopo giro: mai vuota con un'allerta in vigore, mai ferma a un'ora vecchia. */
class AlertTrayTest {
  private val rome: ZoneId = ZoneId.of("Europe/Rome")
  private val hour = 3_600_000L

  /** 2026-06-15 12:00 a Roma. */
  private val noon = 1_781_517_600_000L
  private fun at(hours: Double) = noon + (hours * hour).toLong()

  private fun alert(
    id: String, color: String, from: Double, to: Double, type: String = "Thunderstorm", event: String = "$color $type Warning",
  ) = OfficialAlert(
    id = id, source = OfficialAlertSource.METEOALARM, event = event, severity = "Moderate",
    headline = "$color $type Warning issued for Italy - Calabria", description = null, instruction = null,
    areaDescription = "Calabria", sender = null, onsetMillis = at(from), expiresMillis = at(to), link = null, msgType = "Update",
    geocodes = mapOf("EMMA_ID" to "IT001"), sentMillis = at(-1.0),
  )

  /** Il telefono: la tendina, la sveglia che toglie o fa passare gli avvisi, il registro fra un giro e l'altro. */
  private inner class Phone(
    var ledger: NotificationLedger = NotificationLedger(),
    val settings: NotificationSettings = NotificationSettings(officialAlerts = true, dailyOrdinaryBudget = 1),
  ) {
    val tray = linkedMapOf<Int, AppNotification>()
    val rung = mutableListOf<String>()

    /** Quello che fa `NotificationExpiryReceiver`, all'ora della sveglia. */
    fun alarm(hours: Double) {
      for ((id, shown) in tray.toMap()) {
        var now: AppNotification? = shown
        while (now?.nextAtMillis != null && now.nextAtMillis!! <= at(hours)) now = now.next
        if (now?.expiresAtMillis != null && now.expiresAtMillis!! <= at(hours)) now = null
        if (now == null) tray.remove(id) else tray[id] = now
      }
    }

    /** [area]: l'area di cui il controllo dice tutto; null = la rete o il geocoder non hanno risposto. */
    suspend fun round(hours: Double, feed: List<OfficialAlert> = emptyList(), verdict: NowcastVerdict? = null, area: String? = "IT calabria".takeIf { feed.isNotEmpty() }) {
      alarm(hours)
      val decision = AlertPolicy.decide(
        AlertInputs(
          at(hours), rome, settings, ledger, verdict, emptyList(), feed.filter { it.isActive(at(hours)) }, officialArea = area,
        ),
        ItalianTexts,
      )
      ledger = BackgroundCycle.deliverDecision(
        decision,
        deliver = {
          if (!it.onlyAlertOnce || it.id !in tray) rung += it.title
          tray[it.id] = it
          true
        },
        cancel = { tray.remove(it) },
        refresh = { if (it.id in tray) tray[it.id] = it },
        isShowing = { it in tray },
        restore = { tray[it.id] = it; true },
      ).ledger
    }

    fun shown(hours: Double): AppNotification? {
      alarm(hours)
      assertTrue("un pericolo solo, una notifica sola", tray.size <= 1)
      return tray.values.singleOrNull()
    }
  }

  private val orange = "ORANGE · THUNDERSTORM"
  private val yellow = "YELLOW · THUNDERSTORM"

  @Test fun `finita l'arancione la gialla della sera prende il suo posto da sola, in silenzio`() = runTest {
    val feed = listOf(alert("o", "Orange", 0.0, 3.0), alert("g", "Yellow", 6.0, 11.0))
    val phone = Phone()
    for (h in listOf(0.0, 0.25, 1.0, 2.75)) phone.round(h, feed)
    assertEquals(orange, phone.shown(2.75)?.title)

    // Alle 15, prima di qualunque giro: ci pensa la sveglia.
    val next = phone.shown(3.0)!!
    assertEquals(yellow, next.title)
    assertTrue(next.text, "Inizia: 18:00 · Scade: 23:00" in next.text)

    for (h in listOf(3.25, 5.75, 6.25, 10.75)) phone.round(h, feed)
    val lasting = phone.shown(10.9)!!
    assertEquals(yellow, lasting.title)
    assertFalse("cominciata, l'inizio non serve piu'", "Inizia" in lasting.text)
    assertEquals("la gialla era gia' annunciata: suona solo l'arancione", listOf(orange), phone.rung)
    assertEquals(null, phone.shown(11.0))
  }

  @Test fun `due finestre uguali senza rete in mezzo`() = runTest {
    val feed = listOf(alert("g1", "Yellow", 0.0, 3.0), alert("g2", "Yellow", 6.0, 11.0))
    val phone = Phone()
    phone.round(0.0, feed)
    phone.round(1.0) // senza rete l'elenco e' vuoto
    phone.round(2.0)
    assertEquals(at(3.0), phone.shown(2.9)?.nextAtMillis)
    for (h in listOf(3.5, 4.0, 7.0)) {
      phone.round(h, feed)
      assertEquals(at(11.0), phone.shown(h)?.expiresAtMillis)
    }
    assertEquals(listOf(yellow), phone.rung)
  }

  @Test fun `chi ha chiuso l'avviso non se lo ritrova, ma un aggravamento suona`() = runTest {
    val feed = listOf(alert("o", "Orange", 0.0, 3.0), alert("g", "Yellow", 6.0, 11.0))
    val phone = Phone()
    phone.round(0.0, feed)
    phone.tray.clear()
    for (h in listOf(1.0, 3.25, 7.0)) phone.round(h, feed)
    assertEquals(null, phone.shown(7.0))
    phone.round(8.0, listOf(alert("o2", "Orange", 6.0, 11.0)))
    assertEquals(orange, phone.shown(8.0)?.title)
    assertEquals(listOf(orange, orange), phone.rung)
  }

  @Test fun `l'allerta accorciata finisce quando finisce davvero`() = runTest {
    val phone = Phone()
    phone.round(0.0, listOf(alert("g1", "Yellow", 0.0, 9.0)))
    phone.round(1.0, listOf(alert("g2", "Yellow", 0.0, 2.0)))
    assertTrue(phone.shown(1.0)!!.text, "14:00" in phone.shown(1.0)!!.text)
    assertEquals(null, phone.shown(2.0))
    assertEquals(1, phone.rung.size)
  }

  @Test fun `un'arancione che rientra a gialla cambia la tendina, una che finisce non e' un rientro`() = runTest {
    val phone = Phone()
    phone.round(0.0, listOf(alert("o", "Orange", 0.0, 9.0)))
    phone.round(1.0, listOf(alert("g", "Yellow", 0.0, 9.0)))
    assertEquals(yellow, phone.shown(1.0)?.title)
    phone.round(2.0, listOf(alert("o2", "Orange", 0.0, 9.0)))
    assertEquals("rientrata e di nuovo arancione: e' un aggravamento", listOf(orange, orange), phone.rung)
  }

  @Test fun `chiusa e poi scesa di livello non torna`() = runTest {
    val phone = Phone()
    phone.round(0.0, listOf(alert("o", "Orange", 0.0, 9.0)))
    phone.tray.clear()
    phone.round(1.0, listOf(alert("g", "Yellow", 0.0, 9.0)))
    assertEquals(null, phone.shown(1.0))
    assertEquals(listOf(orange), phone.rung)
  }

  @Test fun `in fascia silenziosa aspetta solo cio' che suona`() = runTest {
    val quiet = NotificationSettings(officialAlerts = true, quietHoursEnabled = true, quietStartHour = 13, quietEndHour = 20)
    val phone = Phone(settings = quiet)
    phone.round(0.0, listOf(alert("o", "Orange", 0.0, 9.0)))
    phone.round(2.0, listOf(alert("g", "Yellow", 0.0, 9.0)))
    assertEquals("la tendina non resta arancione fino al mattino", yellow, phone.shown(2.0)?.title)
    // Una gialla nuova invece aspetta la fine della fascia.
    val wind = alert("w", "Yellow", 0.0, 11.0, "Wind")
    phone.round(3.0, listOf(alert("g", "Yellow", 0.0, 9.0), wind))
    assertEquals(listOf(orange), phone.rung)
    phone.round(8.25, listOf(alert("g", "Yellow", 0.0, 9.0), wind))
    assertEquals(listOf(orange, "YELLOW · WIND"), phone.rung)
  }

  /** Meteoalarm non mette i `Cancel` nei feed: un'allerta annullata sparisce e basta. */
  @Test fun `un'allerta che il controllo non trova piu' si ritira, un controllo fallito non ritira niente`() = runTest {
    val feed = listOf(alert("o", "Orange", 0.0, 3.0), alert("g", "Yellow", 6.0, 11.0))
    val phone = Phone()
    phone.round(0.0, feed)
    phone.round(0.5, area = null)
    assertEquals("senza rete resta", orange, phone.shown(0.5)?.title)
    phone.round(0.75, area = "IT lazio")
    assertEquals("il feed di un altro posto non ne dice niente", orange, phone.shown(0.75)?.title)
    phone.round(1.0, area = "IT calabria")
    assertEquals("un controllo a vuoto non basta", orange, phone.shown(1.0)?.title)
    phone.round(1.25, area = "IT calabria")
    assertEquals(null, phone.shown(1.25))
    assertEquals("e non torna la finestra della sera, annullata anche lei", null, phone.shown(7.0))
    phone.round(8.0, listOf(alert("o2", "Orange", 6.0, 11.0)))
    assertEquals("riemessa, e' una notizia", listOf(orange, orange), phone.rung)
  }

  /** Il feed esce vuoto un giro, o ne tiene fuori una per ore: finche' vale, un'allerta torna in tendina. Senza risuonare. */
  @Test fun `un'allerta sparita dal feed e poi ricomparsa torna in silenzio`() = runTest {
    val red = "RED · THUNDERSTORM"
    val feed = listOf(alert("r", "Red", 0.0, 12.0))
    val phone = Phone()
    phone.round(0.0, feed)
    phone.round(0.25, area = "IT calabria")
    phone.round(0.5, feed)
    phone.round(0.75, area = "IT calabria")
    assertEquals("il conto riparte ogni volta che si trova", red, phone.shown(0.75)?.title)
    phone.round(1.0, feed)

    for (h in listOf(1.25, 1.5, 1.75)) phone.round(h, area = "IT calabria")
    assertEquals(null, phone.shown(1.75))
    phone.round(2.0, feed)
    assertEquals(red, phone.shown(2.0)?.title)
    assertEquals("ha gia' suonato", listOf(red), phone.rung)
    phone.round(2.25, listOf(alert("r2", "Red", 0.0, 9.0)))
    assertEquals("e da li' si aggiorna come sempre", at(9.0), phone.shown(2.25)?.expiresAtMillis)

    // Tolta di nuovo, torna piu' grave: quella si' che suona.
    val worse = Phone()
    worse.round(0.0, listOf(alert("g", "Yellow", 0.0, 12.0)))
    for (h in listOf(0.25, 0.5)) worse.round(h, area = "IT calabria")
    worse.round(1.0, feed)
    assertEquals(listOf(yellow, red), worse.rung)
  }

  @Test fun `chi l'aveva chiusa non se la ritrova nemmeno se sparisce e ricompare`() = runTest {
    val feed = listOf(alert("o", "Orange", 0.0, 12.0))
    val phone = Phone()
    phone.round(0.0, feed)
    phone.tray.clear()
    for (h in listOf(0.25, 0.5)) phone.round(h, area = "IT calabria")
    phone.round(1.0, feed)
    phone.round(1.25, feed)
    assertEquals(null, phone.shown(1.25))
    assertEquals(listOf(orange), phone.rung)
  }

  /** NWS risponde per punto, ma l'area di controllo e' la contea: dal lavoro, fuori dalla zona dell'allerta, si torna a casa. */
  @Test fun `tornando nella zona dell'allerta la si ritrova`() = runTest {
    val wind = OfficialAlert(
      "urn:oid:1", OfficialAlertSource.NWS, "High Wind Warning", "Severe", "High Wind Warning issued", null, null, "Western San Gabriel Mountains",
      null, at(0.0), at(30.0), null, msgType = "Alert",
    )
    val county = "US california/california los angeles county"
    val phone = Phone()
    phone.round(0.0, listOf(wind), area = county)
    val shown = phone.shown(0.0)!!.title
    for (h in listOf(2.0, 2.25, 5.0)) phone.round(h, area = county)
    assertEquals(null, phone.shown(5.0))
    phone.round(9.0, listOf(wind), area = county)
    assertEquals(shown, phone.shown(9.0)?.title)
    assertEquals(listOf(shown), phone.rung)
  }

  /** Due giri possono leggere la stessa copia scaricata: e' un controllo solo. */
  @Test fun `la stessa copia del feed letta due volte non conta doppio`() = runTest {
    val feed = listOf(alert("o", "Orange", 0.0, 12.0))
    fun decide(ledger: NotificationLedger, hours: Double, live: List<OfficialAlert>, checked: Double) = AlertPolicy.decide(
      AlertInputs(
        at(hours), rome, NotificationSettings(officialAlerts = true), ledger, null, emptyList(), live, officialArea = "IT calabria",
        officialCheckedAtMillis = at(checked),
      ),
      ItalianTexts,
    )
    val sent = decide(NotificationLedger(), 0.0, feed, 0.0).ledger
    val once = decide(sent, 0.25, emptyList(), 0.25).ledger
    assertEquals(emptyMap<String, Int>(), decide(once, 0.5, emptyList(), 0.25).withdrawn)
    assertEquals(1, decide(once, 0.5, emptyList(), 0.5).withdrawn.size)
  }

  @Test fun `un'arancione nuova suona anche se una gialla teneva viva la famiglia`() = runTest {
    val longYellow = alert("y", "Yellow", 0.0, 11.0)
    val phone = Phone()
    phone.round(0.0, listOf(alert("o1", "Orange", 0.0, 3.0), longYellow))
    phone.tray.clear()
    // Uscita dopo la fine della prima, senza un giro in mezzo.
    phone.round(4.0, listOf(alert("o2", "Orange", 6.0, 9.0), longYellow))
    assertEquals(listOf(orange, orange), phone.rung)
    // Riemessa con un altro identificativo, o gia' annunciata insieme alla prima, no.
    phone.round(4.25, listOf(alert("o3", "Orange", 6.0, 9.0), longYellow))
    val both = Phone()
    both.round(0.0, listOf(alert("o1", "Orange", 0.0, 3.0), alert("o2", "Orange", 6.0, 9.0), longYellow))
    both.round(4.0, listOf(alert("o3", "Orange", 6.0, 9.0), longYellow))
    // Ne' la stessa, allungata poco prima di finire.
    val longer = Phone()
    longer.round(0.0, listOf(alert("o1", "Orange", 0.0, 3.0), longYellow))
    longer.round(3.1, listOf(alert("o2", "Orange", 0.0, 6.0), longYellow))
    assertEquals(orange, longer.shown(3.1)?.title)
    assertEquals(listOf(2, 1, 1), listOf(phone, both, longer).map { it.rung.size })
  }

  /** Finlandia e Germania, dai feed veri: «Snow-ice» nel titolo, pericoli diversi nel testo. */
  @Test fun `due pericoli diversi sotto lo stesso titolo sono due avvisi`() = runTest {
    val finland = Phone()
    finland.round(0.0, listOf(
      alert("p", "Yellow", 0.0, 4.0, "Snow-ice", "Pedestrian weather warning"),
      alert("t", "Yellow", 0.0, 4.0, "Snow-ice", "Traffic weather warning"),
    ))
    assertEquals(2, finland.tray.size)
    val germany = Phone()
    val snow = alert("n", "Yellow", 0.0, 4.0, "Snow-ice", "light snowfall")
    germany.round(0.0, listOf(snow))
    germany.tray.clear()
    germany.round(3.0, listOf(snow, alert("g", "Yellow", 9.0, 11.5, "Snow-ice", "icy surfaces")))
    assertEquals("il ghiaccio della sera suona anche se la neve del mattino e' stata chiusa", 2, germany.rung.size)
  }

  @Test fun `il barometro ancora in allerta tiene il suo avviso, senza risuonare e senza consumare il tetto`() = runTest {
    val alarm = NowcastVerdict(listOf(WindowVerdict("0-1h", 0.7, 0.6, 0.8, emptyList())), AlertLevel.ALLERTA)
    val phone = Phone()
    val rounds = listOf(0.0, 0.25, 0.5, 0.75, 1.0, 1.25, 2.0, 2.75)
    for (h in rounds) {
      phone.round(h, verdict = alarm)
      assertTrue("a +$h ore", phone.shown(h) != null)
    }
    assertEquals(1, phone.rung.size)
    assertEquals(1, phone.ledger.ordinarySentCount)
    // Rientrata l'allerta, l'avviso se ne va.
    phone.round(3.0, verdict = NowcastVerdict(emptyList(), AlertLevel.QUIETE))
    assertEquals(null, phone.shown(3.0))
  }

  @Test fun ilBarometroCorreggeAncheLaFinestraPiuBreveATettoRaggiunto() {
    fun round(minute: Int, window: String, ledger: NotificationLedger) = AlertPolicy.decide(
      AlertInputs(noon + minute * 60_000L, rome, NotificationSettings(dailyOrdinaryBudget = 1), ledger,
        NowcastVerdict(listOf(WindowVerdict(window, 0.7, 0.6, 0.8, emptyList())), AlertLevel.ALLERTA), emptyList(), emptyList()),
      ItalianTexts,
    )
    val first = round(0, "1-3h", NotificationLedger()).ledger
    val shorter = round(1, "0-1h", first)
    assertTrue(shorter.notifications.isEmpty())
    assertTrue(shorter.refreshed.single().onlyAlertOnce)
    assertEquals(noon + 61 * 60_000L, shorter.refreshed.single().expiresAtMillis)
    assertEquals(1, shorter.ledger.ordinarySentCount)
    assertTrue(round(2, "0-1h", shorter.ledger).refreshed.isEmpty())
    // Cambia la finestra, ma le due scadenze quasi coincidono.
    assertEquals(1, round(119, "0-1h", first).refreshed.size)
    assertEquals(1, round(2, "0-1h", shorter.ledger.copy(nowcastShownUntilMillis = noon + 80 * 60_000L)).refreshed.size)
  }

  @Test fun `in sorveglianza la tendina non si riscrive ogni minuto`() {
    val verdict = NowcastVerdict(listOf(WindowVerdict("0-1h", 0.7, 0.6, 0.8, emptyList())), AlertLevel.ALLERTA)
    var ledger = NotificationLedger()
    var refreshed = 0
    for (minute in 0..59) {
      val decision = AlertPolicy.decide(
        AlertInputs(noon + minute * 60_000L, rome, NotificationSettings(), ledger, verdict, emptyList(), emptyList()), ItalianTexts,
      )
      refreshed += decision.refreshed.size
      ledger = decision.ledger
    }
    assertEquals(5, refreshed)
  }

  /** Spagna, Francia, Grecia: il testo dell'evento cambia con la gravita', il pericolo nel titolo no. */
  @Test fun `un aggravamento resta sulla stessa notifica anche se cambia il nome dell'evento`() = runTest {
    val moderate = alert("y", "Yellow", 0.0, 9.0, "Wind", event = "Moderate wind warning")
    val severe = alert("o", "Orange", 0.0, 9.0, "Wind", event = "Severe wind warning")
    val phone = Phone()
    phone.round(0.0, listOf(moderate))
    phone.round(1.0, listOf(moderate, severe))
    assertEquals("ORANGE · WIND", phone.shown(1.0)?.title)
    assertEquals(listOf("YELLOW · WIND", "ORANGE · WIND"), phone.rung)
  }

  /** Il registro della versione precedente chiamava la famiglia col testo dell'evento. */
  @Test fun `chi aggiorna non risente l'allerta che ha gia' in tendina`() = runTest {
    val wind = alert("y", "Yellow", 0.0, 9.0, "Wind")
    val old = "METEOALARM|it001|wind warning|${at(0.0) / 86_400_000L}"
    val phone = Phone(NotificationLedger(officialAlertIds = listOf("y"), officialLineages = mapOf(old to OfficialLineageMark(2, at(9.0)))))
    phone.round(1.0, listOf(wind))
    assertTrue(phone.rung.isEmpty())
    phone.round(2.0, listOf(alert("o", "Orange", 0.0, 9.0, "Wind")))
    assertEquals("l'aggravamento sostituisce quella notifica", AlertPolicy.officialNotificationId(old), phone.shown(2.0)?.id)
  }

  @Test fun `l'avviso dice fonte, ora di emissione e da quando vale`() = runTest {
    val phone = Phone()
    phone.round(0.0, listOf(alert("g", "Yellow", 6.0, 11.0)))
    val shown = phone.shown(0.0)!!
    assertEquals("Calabria · Inizia: 18:00 · Scade: 23:00", shown.text)
    assertTrue(shown.bigText, "Emessa: 11:00 · Fonte: EUMETNET – MeteoAlarm" in shown.bigText!!)
  }
}
