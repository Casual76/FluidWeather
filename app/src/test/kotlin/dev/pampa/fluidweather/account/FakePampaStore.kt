package dev.pampa.fluidweather.account

import dev.antigravity.fluidengine.account.AccountClientConfig
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.AccountTransport
import dev.antigravity.fluidengine.account.CallResult
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.account.PampaAccountClient
import dev.antigravity.fluidengine.account.StoreHost
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * Un Pampa Store finto messo al posto di quello di `PampaAccount`: presente, con dentro nessuno oppure «Ada». Con qualcuno
 * dentro ha un luogo condiviso e una persona a cui mandare; senza, offre di chiedere i luoghi. Cosi' le schermate «aperte»
 * hanno tutto quello che possono dire sull'account.
 */
internal object FakePampaStore {
  const val PERSON = "Marta Prova"
  const val PLACE = "Casa di Ada"

  /** Le previsioni ricevute da [PERSON], come JSON. */
  var received: String? = null

  /** Vero: lo Store c'e' e negozia, ma sull'accesso risponde «per ora non disponibile» (2.0.1 con la R39.5). */
  var silent = false

  /** [accountOpen]: quello che lo Store dice dell'account a chi e' fuori; null = non dice niente, come la 1.9.1. */
  fun install(signedIn: Boolean, accountOpen: Boolean? = null) {
    val client = PampaAccountClient(
      locate = { StoreHost("dev.pampa.store.finto", "dev.pampa.store.finto.account", "9.9.9") },
      transport = AccountTransport { _, method, _ -> CallResult.Ok(Json.parseToJsonElement(reply(method, signedIn, accountOpen)).jsonObject) },
    )
    // Una lettura del cliente di prima ancora in volo riporterebbe quello che diceva il suo Store. Nell'app il cliente e' uno solo.
    (field("client").get(null) as? PampaAccountClient)?.let { onAccountVisible.set(it, null) }
    field("client").set(null, client)
    // `PampaAccount` lo collega quando il cliente lo crea lui: `accountVisible` e la riga dell'account leggono da qui.
    val show = PampaAccount::class.java.getDeclaredMethod("showAccount", Boolean::class.java).apply { isAccessible = true }
    val listener: (Boolean) -> Unit = { show.invoke(PampaAccount, it) }
    onAccountVisible.set(client, listener)
    listener(client.accountVisible.value)
    runBlocking { client.refresh() }
  }

  fun remove() {
    silent = false
    // Il ricevitore lasciato da una prova precedente sta su un'applicazione che non c'e' piu': non si toglie, si dimentica,
    // o `configure` fallisce.
    field("stopWatchingStore").set(null, null)
    PampaAccount.configure(AccountClientConfig())
  }

  private val onAccountVisible = PampaAccountClient::class.java.getDeclaredField("onAccountVisible").apply { isAccessible = true }

  private fun field(name: String) = PampaAccount::class.java.getDeclaredField(name).apply { isAccessible = true }

  private fun reply(method: String, signedIn: Boolean, accountOpen: Boolean?): String = if (silent && method != AccountProtocol.METHOD_NEGOTIATE) {
    """{"ok":false,"reason":"unavailable"}"""
  } else when (method) {
    AccountProtocol.METHOD_NEGOTIATE -> """{"ok":true,"capabilities":["state","places","people","backup","appKey","token"]}"""
    AccountProtocol.METHOD_STATE ->
      if (signedIn) """{"signedIn":true,"accountId":"acc-ada","displayName":"Ada","initials":"A","recovery":true}"""
      else if (accountOpen == null) """{"signedIn":false}""" else """{"signedIn":false,"${AccountProtocol.KEY_ACCOUNT_OPEN}":$accountOpen}"""
    AccountProtocol.METHOD_PLACES_LIST ->
      if (signedIn) {
        """{"ok":true,"canWrite":true,"places":[{"id":"casa","name":"$PLACE","kind":"home","lat":45.46,"lon":9.19}]}"""
      } else {
        """{"ok":false,"access":"not_asked"}"""
      }
    AccountProtocol.METHOD_PEOPLE_ROW -> """{"ok":true,"row":[{"id":"marta","kind":"person","name":"$PERSON"}]}"""
    AccountProtocol.METHOD_SHARE_RECEIVED -> """{"ok":true,"items":[${received.orEmpty()}]}"""
    else -> """{"ok":false,"reason":"unavailable"}"""
  }
}
