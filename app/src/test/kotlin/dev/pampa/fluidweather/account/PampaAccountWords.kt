package dev.pampa.fluidweather.account

/**
 * Le parole che con l'Account Pampa chiuso non si vedono e non si sentono. PampAI e le «app Pampa» (la famiglia di cui fa
 * parte Aria) restano.
 */
internal object PampaAccountWords {
  private val forbidden = Regex("""pampa(?!i)|sincronizz|\bsync|\bcopi[ae]\b|backup|back up|back-up""", RegexOption.IGNORE_CASE)
  private val kept = listOf("app Pampa", "Pampa apps")

  fun said(text: CharSequence): Boolean = forbidden.containsMatchIn(kept.fold(text.toString()) { rest, phrase -> rest.replace(phrase, "") })
}
