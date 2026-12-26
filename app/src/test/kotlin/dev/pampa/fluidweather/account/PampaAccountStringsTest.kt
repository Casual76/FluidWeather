package dev.pampa.fluidweather.account

import android.app.Application
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Tutte le frasi dell'app, di ogni modulo, in italiano e in inglese: chi nomina l'account, la sincronizzazione o le copie
 * sta in uno dei due elenchi qui sotto. Una frase nuova domani non ci sta, e la prova lo dice.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PampaAccountStringsTest {

  /** Con l'account chiuso non si mostrano: stanno dietro `LocalPampaAccountOpen`, o vogliono un account collegato. */
  private val onlyWithTheAccount = setOf(
    // Dati e privacy: copia di sicurezza (e il suo ripristino al primo avvio).
    "data_backup_section", "data_backup_title", "data_backup_loading", "data_backup_no_store", "data_backup_store_too_old",
    "data_backup_signed_out", "data_backup_no_e2e", "data_backup_locked", "data_backup_unavailable",
    "data_backup_none", "data_backup_available_one", "data_backup_available_many", "data_backup_now", "data_backup_restore",
    "data_backup_restore_desc", "data_backup_restore_confirm_title", "data_backup_restore_confirm_desc",
    "data_backup_manage", "data_backup_manage_desc", "data_backup_result_uploaded", "data_backup_result_unchanged",
    "data_backup_result_restored", "data_backup_result_locked", "data_backup_result_no_e2e", "data_backup_result_signed_out",
    "data_backup_result_failed", "onb_restore_backup", "onb_restore_done",
    // Dati e privacy: sincronizzazione e le due note.
    "data_sync_section", "data_sync_title", "data_sync_no_store", "data_sync_store_too_old", "data_sync_signed_out",
    "data_sync_no_e2e", "data_sync_locked", "data_sync_pending_store", "data_sync_active_pending", "data_sync_active_synced",
    "data_sync_active_never", "data_sync_now", "data_privacy_note_account", "data_new_phone_note",
    // Elenco dei posti.
    "loc_pampa_section", "loc_pampa_connect_title", "loc_pampa_connect_desc", "loc_pampa_badge", "loc_pampa_save_action",
    "loc_pampa_saved_notice",
    // Invia previsione, previsioni ricevute (solo con un account collegato), finestra delle novita'.
    "share_forecast_signed_out", "share_forecast_not_allowed", "shared_forecast_conversation_hint",
    "welcome_feat_pampa_title", "welcome_feat_pampa_text",
    // L'avvio fermo dopo un'uscita confermata da remoto (`StartupHeld.RemoteExit`): senza un account collegato non succede.
    "held_exit_text", "held_exit_title", "held_open_store",
    // Dell'engine: lo stato della sincronizzazione (il segno su «Dati e privacy»).
    "fluid_label_sync_completed", "fluid_label_sync_details_title", "fluid_label_sync_failed", "fluid_label_sync_never_completed",
    "fluid_label_sync_partial",
  )

  /** Restano anche con l'account chiuso: parlano d'altro. */
  private val aboutSomethingElse = setOf(
    // Pampa Store come posto da cui arrivano gli aggiornamenti.
    "about_update_desc",
    // «Copia» negli appunti: il tasto della diagnostica, le istruzioni per le chiavi personali.
    "diag_errors_copy", "ai_tutorial_gemini_3", "ai_tutorial_groq_3", "ai_tutorial_openrouter_3",
    // «Backup» in inglese per il modello di riserva.
    "ai_model_fallback", "ai_model_fallbacks_full", "ai_model_remove_fallback", "ai_model_use_as_fallback", "ai_order_desc",
    // Dell'engine: «Copia» negli appunti (testi riconosciuti e visori dei documenti).
    "fluid_detected_copy", "fluid_detected_copy_address", "fluid_label_viewer_frame_copy", "fluid_label_viewer_frame_copy_file",
    "fluid_label_viewer_pages_copy", "fluid_label_viewer_pages_copy_page_text", "fluid_label_viewer_pages_copy_text",
    "fluid_label_viewer_share_copy", "fluid_label_viewer_text_copy_text",
  )

  private val app = ApplicationProvider.getApplicationContext<Application>()

  /** Nome e testo di ogni stringa, plurale ed elenco del pacchetto dell'app, moduli e librerie compresi. */
  private fun everything(resources: Resources): List<Pair<String, CharSequence>> = buildList {
    for (type in 1..0x40) {
      var missing = 0
      var entry = 0
      while (missing < 64) {
        val id = 0x7f000000 or (type shl 16) or entry++
        val kind = try {
          resources.getResourceTypeName(id)
        } catch (_: Resources.NotFoundException) {
          missing++
          continue
        }
        missing = 0
        if (kind != "string" && kind != "plurals" && kind != "array") continue
        val name = resources.getResourceEntryName(id)
        when (kind) {
          "string" -> add(name to resources.getText(id))
          "plurals" -> listOf(0, 1, 2, 5, 21, 100).forEach { add(name to resources.getQuantityText(id, it)) }
          "array" -> resources.getTextArray(id).forEach { add(name to (it ?: "")) }
        }
      }
    }
  }

  private fun naming(): Set<String> {
    val all = everything(app.resources)
    check(all.any { it.first == "data_backup_title" } && all.any { it.first == "welcome_feat_pampa_text" }) { "la tabella non si legge: ${all.size}" }
    return all.filter { PampaAccountWords.said(it.second) }.map { it.first }.toSet()
  }

  private fun unlisted() = assertEquals(
    "Frasi che nominano account, sincronizzazione o copie: vanno dietro LocalPampaAccountOpen (o in uno degli elenchi, col perche')",
    emptySet<String>(),
    naming() - onlyWithTheAccount - aboutSomethingElse,
  )

  @Test @Config(qualifiers = "it-rIT") fun `in italiano nessuna frase sfugge`() = unlisted()
  @Test @Config(qualifiers = "en-rUS") fun `in inglese nessuna frase sfugge`() = unlisted()

  /** Gli elenchi non invecchiano: ogni nome c'e' ancora e nomina davvero qualcosa in una delle due lingue. */
  @Test @Config(qualifiers = "it-rIT") fun `gli elenchi non hanno nomi morti`() {
    val italian = naming()
    val english = everything(app.createConfigurationContext(android.content.res.Configuration(app.resources.configuration).apply { setLocale(java.util.Locale.US) }).resources)
      .filter { PampaAccountWords.said(it.second) }.map { it.first }
    assertEquals(emptySet<String>(), onlyWithTheAccount + aboutSomethingElse - italian - english.toSet())
  }
}
