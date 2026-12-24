package dev.pampa.fluidweather.aggiornamento

import android.app.Application
import androidx.datastore.preferences.core.longPreferencesKey
import dev.pampa.fluidweather.aggiornamento.MeteoFinto.ORA
import java.time.Instant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val MINUTO = 60_000L

/** Le 10:50 a Bologna, l'ora dell'aggiornamento; le piogge si contano dalle 11. */
private val ALLE = Instant.parse("2026-11-19T09:50:00Z").toEpochMilli()
private val UNDICI = ALLE + 10 * MINUTO

/**
 * L'app appena aggiornata alle 10:50, con la pioggia da [inizio] a [fine] (ore dalle 11). Il registro e' quello della 2.1.3:
 * l'ora della prima riga bagnata, detta fino a un'ora e un quarto prima. Con tutti i servizi e' l'ora vera, con Open-Meteo da
 * solo quella dopo ([detta] = 1): lei leggeva la pioggia dell'ora che finisce come di quella che comincia.
 */
private fun aggiornata(inizio: Int, fine: Int, mmOra: Double, siVede: Boolean, annunciata: Long? = UNDICI + inizio * ORA, fineDetta: Boolean = false, cielo: () -> Unit = {}) =
  DopoLAggiornamento("senza-quota", ALLE).apply {
    MeteoFinto.oggi = UNDICI + inizio * ORA..UNDICI + fine * ORA
    MeteoFinto.intensita = mmOra
    MeteoFinto.quartiBagnati = siVede
    cielo()
    ritocca("notifications") {
      it.remove(longPreferencesKey("ledger_precip_onset"))
      it.remove(longPreferencesKey("ledger_precip_end"))
      if (annunciata != null) it[longPreferencesKey("ledger_precip_onset")] = annunciata
      if (fineDetta) it[longPreferencesKey("ledger_precip_end")] = UNDICI + fine * ORA
      it[longPreferencesKey("ledger_cycle_at")] = ALLE - 7 * MINUTO
    }
    aggiorna()
  }

/** Quello che suona nelle ore dopo, un giro ogni venti minuti. */
private fun DopoLAggiornamento.suona(giri: IntRange): List<String> = giri.flatMap { n ->
  if (n > 0) vaiA(ALLE + n * 20 * MINUTO)
  giro().delivered.map { "${n * 20}' ${it.title} · ${it.text}" }
}

private fun inizi(suoni: List<String>) = suoni.filter { "in arrivo" in it || "possibile" in it }

/**
 * Si aggiorna mentre piove, o poco prima. La 2.1.3 l'ha gia' detto, e nel suo registro c'e' solo l'ora: la 2.2 ne ricorda molto
 * di piu' (se piove ancora, che cosa ha scritto, se ha gia' detto la fine), e quello che manca non deve farla ripartire da capo.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT", instrumentedPackages = ["dev.pampa.fluidweather"], shadows = [GeocoderFinto::class])
class StessaPioggiaTest(private val inizio: Int, private val detta: Int, private val mmOra: Double, private val siVede: Boolean) {
  private lateinit var dopo: DopoLAggiornamento

  @After fun spegni() = dopo.spegni()

  @Test fun `la pioggia gia' annunciata dalla 2-1-3 non si annuncia di nuovo`() {
    dopo = aggiornata(inizio, inizio + 11, mmOra, siVede, annunciata = UNDICI + (inizio + detta) * ORA)
    val suoni = dopo.suona(0..12)
    assertEquals("$suoni", emptyList<String>(), inizi(suoni))
    // Quella cominciata alle cinque finisce mentre si guarda, e lo si dice una volta.
    assertEquals("$suoni", if (inizio == -6) 1 else 0, suoni.size)
  }

  companion object {
    @JvmStatic
    @ParameterizedRobolectricTestRunner.Parameters(name = "da {0} h, detta {1} h dopo, {2} mm/h, si vede {3}")
    fun casi(): List<Array<Any>> = listOf(0, -1, -3, -6).flatMap { inizio ->
      // Se si vede piovere la 2.2 tace comunque; senza, decide quello che ricorda.
      listOf(arrayOf<Any>(inizio, 0, 4.0, true)) + listOf(0, 1).flatMap { detta -> listOf(0.8, 4.0).map { arrayOf<Any>(inizio, detta, it, false) } }
    }
  }
}

/** Attorno a quella pioggia: la sua fine, quella dopo, quella che nessuno aveva detto. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT", instrumentedPackages = ["dev.pampa.fluidweather"], shadows = [GeocoderFinto::class])
class PioggiaDopoLAggiornamentoTest {
  private lateinit var dopo: DopoLAggiornamento

  @After fun spegni() = dopo.spegni()

  @Test fun `se non l'aveva annunciata nessuno suona`() {
    dopo = aggiornata(0, 9, 1.4, siVede = false, annunciata = null)
    val suoni = dopo.suona(0..6)
    assertEquals("$suoni", 1, inizi(suoni).size)
  }

  @Test fun `un annuncio di ieri non zittisce la pioggia di oggi`() {
    dopo = aggiornata(-1, 9, 1.4, siVede = false, annunciata = ALLE - 20 * ORA)
    val suoni = dopo.suona(0..6)
    assertEquals("$suoni", 1, inizi(suoni).size)
  }

  @Test fun `quando smette lo dice una volta sola`() {
    dopo = aggiornata(-3, 2, 1.4, siVede = true)
    val suoni = dopo.suona(0..15)
    assertEquals("$suoni", emptyList<String>(), inizi(suoni))
    assertEquals("$suoni", 1, suoni.size)
  }

  @Test fun `la fine gia' detta dalla 2-1-3 non si ripete`() {
    dopo = aggiornata(-3, 1, 1.4, siVede = true, fineDetta = true)
    assertEquals(emptyList<String>(), dopo.suona(0..12))
  }

  /** Annunciata [oreFa] ore prima delle 11; adesso e' asciutto, e quella che c'e' stata e' [caduta]. */
  private fun asciutto(oreFa: Int, caduta: LongRange? = null): List<String> {
    dopo = aggiornata(0, 0, 1.4, siVede = true, annunciata = UNDICI - oreFa * ORA) { MeteoFinto.oggi = caduta }
    return dopo.suona(0..9)
  }

  /** «Dovrebbe aver gia' smesso» per una pioggia che nessuno ha visto: il cielo e' asciutto e il registro ne ha solo l'annuncio. */
  @Test fun `di una pioggia mai arrivata non si dice la fine`() = assertEquals(emptyList<String>(), asciutto(3))
  @Test fun `nemmeno undici ore dopo`() = assertEquals(emptyList<String>(), asciutto(11))
  @Test fun `ne' di quella finita da tre ore`() = assertEquals(emptyList<String>(), asciutto(6, UNDICI - 6 * ORA..UNDICI - 3 * ORA))

  @Test fun `la pioggia dopo, quella nuova, suona`() {
    dopo = aggiornata(-4, 1, 1.4, siVede = true)
    val prima = dopo.suona(0..7)
    assertEquals("$prima", emptyList<String>(), inizi(prima))
    // Asciutto fino alle 17, poi un'altra.
    MeteoFinto.oggi = UNDICI + 6 * ORA..UNDICI + 10 * ORA
    val nuova = dopo.suona(8..24)
    assertEquals("$nuova", 1, inizi(nuova).size)
  }
}
