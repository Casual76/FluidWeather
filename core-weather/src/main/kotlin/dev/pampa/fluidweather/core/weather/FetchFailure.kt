package dev.pampa.fluidweather.core.weather

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Perche' un provider non ha risposto, detto in modo leggibile.
 *
 * L'errore finiva nell'istantanea come `error.message` grezzo, quindi la Diagnostica mostrava
 * "Unable to resolve host" accanto a "HTTP 500" senza distinguere le due situazioni, che per chi
 * guarda sono opposte: nella prima non c'e' niente da fare se non aspettare la rete, nella seconda
 * il provider e' giu' e la costellazione dovrebbe coprirlo.
 *
 * Non e' un tentativo di dire "sei offline": lo dice **di questo tentativo**, non del telefono.
 * L'assistente lo fa gia' cosi' (`AiErrorMapper`) e li' e' servito parecchio.
 */
enum class FetchFailureKind {
  /** DNS, connessione, TLS, timeout: non ci siamo arrivati. */
  NETWORK,

  /** Ci siamo arrivati e ha risposto male: HTTP non-2xx, JSON rotto, campi mancanti. */
  PROVIDER,
}

private const val NETWORK_PREFIX = "rete: "

fun failureKindOf(error: Throwable): FetchFailureKind = when (error) {
  // Se anche un servizio ha risposto, non diamo la colpa alla connessione.
  is EmptyRoundException -> if (error.attempts.isNotEmpty() && error.attempts.all { it.error?.startsWith(NETWORK_PREFIX) == true }) {
    FetchFailureKind.NETWORK
  } else FetchFailureKind.PROVIDER
  is UnknownHostException, is ConnectException, is SocketTimeoutException, is SSLException -> FetchFailureKind.NETWORK
  // `IOException` per ultimo: le quattro sopra ne sono sottoclassi e vanno riconosciute prima.
  is IOException -> FetchFailureKind.NETWORK
  else -> FetchFailureKind.PROVIDER
}

private val requestStart = Regex(
  """(?i)(https?://|https?%3a%2f%2f|/points/|\?[\w.-]+=)|\bJSON\s+input\s*:|\{\s*["']|""" +
    """["']?\b(?:appid|api[_-]?key|key|\w*token|lat(?:itude)?|lon(?:gitude)?|coordinates)["']?\s*[:=]|""" +
    // Una coppia di numeri con la virgola: le coordinate senza nome.
    """\[?\s*-?\d{1,3}\.\d{2,}\s*,\s*-?\d{1,3}\.\d{2,}""",
)
private val knownReason = Regex(
  """(?i)(?<=\s)(?:HTTP(?:/\d(?:\.\d)?)? [1-5]\d\d|(?:read |connect )?timed out|timeout|connection refused|connection reset)\b""",
)

// Solo dopo un indirizzo si cerca ancora il motivo. Una risposta JSON o una chiave
// possono contenere anche parole come «timeout».
internal fun withoutRequest(message: String): String {
  val match = requestStart.find(message) ?: return message
  val before = message.substring(0, match.range.first).trimEnd().removeSuffix(":").trimEnd()
  val reason = if (match.groups[1] != null) knownReason.find(message, match.range.first)?.value else null
  return listOfNotNull(before.takeIf { it.isNotBlank() }, reason).joinToString(" ")
}

/** La riga che finisce nell'istantanea e nella Diagnostica. */
fun failureTextOf(error: Throwable): String {
  val detail = error.message?.let(::withoutRequest)?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
  return when (failureKindOf(error)) {
    FetchFailureKind.NETWORK -> NETWORK_PREFIX + detail
    FetchFailureKind.PROVIDER -> detail
  }
}
