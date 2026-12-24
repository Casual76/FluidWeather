package dev.pampa.fluidweather.account

/**
 * Le parole che con l'Account Pampa chiuso non si vedono e non si sentono. PampAI e le «app Pampa» (la famiglia di cui fa
 * parte Aria) restano. Resta anche l'aspetto preso da Pampa Store: funziona senza account, e nascondendolo chi cambia tema qui
 * non saprebbe piu' come tornare a seguirlo.
 */
internal object PampaAccountWords {
  private val forbidden = Regex("""pampa(?!i)|sincronizz|\bsync|\bcopi[ae]\b|backup|back up|back-up""", RegexOption.IGNORE_CASE)
  private val kept = listOf(
    "app Pampa", "Pampa apps",
    "Da Pampa Store", "Torna a seguire Pampa Store", "tornano quelle di Pampa Store",
    "From Pampa Store", "Follow Pampa Store again", "go back to the ones in Pampa Store",
  )

  fun said(text: CharSequence): Boolean = forbidden.containsMatchIn(kept.fold(text.toString()) { rest, phrase -> rest.replace(phrase, "") })
}
