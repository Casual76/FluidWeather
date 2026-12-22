package dev.pampa.fluidweather.core.weather

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

/**
 * Un corpo letto dalla cache, con l'istante in cui e' stato scaricato davvero: il timbro del file.
 *
 * Serve a non far sembrare fresco un dato vecchio. Prima un colpo di cache restituiva solo il testo,
 * e il client ci metteva sopra "adesso": un contesto di venti minuti fa passava per appena scaricato,
 * e un'eta' sbagliata sposta il livello del contesto (fresco o vecchio) e la finalita' della verita'.
 */
data class CachedText(val text: String, val writtenAtMillis: Long)

/** Voce completa di cache con validatori HTTP condizionali (`ETag` / `Last-Modified`, R36 `FW-10`). */
data class CachedEntry(
  val text: String,
  val writtenAtMillis: Long,
  val etag: String? = null,
  val lastModified: String? = null,
)

/**
 * Cache per-URL su file, con TTL deciso dal chiamante: 30 minuti per una previsione, giorni per
 * un lookup di griglia che non cambia mai. Supporta validatori HTTP condizionali (`ETag` /
 * `Last-Modified`) per rivalidazione `304 Not Modified`. Vive nella cacheDir, che il sistema
 * puo' svuotare quando vuole — ed e' giusto cosi': una cache che non si puo' perdere non e' una cache.
 */
class UrlCache(
  private val directory: File,
  private val clock: () -> Long,
  /** L'ora con cui le risposte vecchie escono dalla cartella; null = non si sa, restano. */
  private val expiryNow: () -> Long?,
) {
  constructor(directory: File, clock: () -> Long = System::currentTimeMillis) : this(directory, clock, clock)

  fun read(url: String, maxAgeMillis: Long): String? = readTimed(url, maxAgeMillis)?.text

  /**
   * Il corpo e l'istante in cui e' stato scritto, se il file e' entro [maxAgeMillis].
   *
   * L'istante e' la data di modifica del file, che [write] mette uguale all'ora del download. Alcuni
   * filesystem la tengono al secondo: il timbro puo' risultare fino a un secondo *prima* del vero,
   * cioe' il dato sembra appena piu' vecchio — l'errore dalla parte giusta.
   */
  fun readTimed(url: String, maxAgeMillis: Long): CachedText? {
    val entry = readEntry(url) ?: return null
    if (clock() - entry.writtenAtMillis !in -WeatherSnapshotRefresher.CLOCK_SKEW_MILLIS..maxAgeMillis) return null
    return CachedText(entry.text, entry.writtenAtMillis)
  }

  /** Legge corpo, timbro e validatori HTTP anche se scaduti dal TTL (per inviare `If-None-Match`). */
  fun readEntry(url: String): CachedEntry? {
    val file = fileFor(url)
    if (!file.exists()) return null
    val writtenAt = file.lastModified()
    val text = runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
    val metaFile = metaFileFor(url)
    var etag: String? = null
    var lastModified: String? = null
    if (metaFile.exists()) {
      runCatching { metaFile.readLines() }.getOrNull()?.forEach { line ->
        when {
          line.startsWith(PREFIX_ETAG) -> etag = line.removePrefix(PREFIX_ETAG).trim().takeIf { it.isNotEmpty() }
          line.startsWith(PREFIX_LAST_MODIFIED) -> lastModified = line.removePrefix(PREFIX_LAST_MODIFIED).trim().takeIf { it.isNotEmpty() }
        }
      }
    }
    return CachedEntry(text = text, writtenAtMillis = writtenAt, etag = etag, lastModified = lastModified)
  }

  /**
   * Scrive il corpo e gli eventuali validatori HTTP (`ETag`, `Last-Modified`) e restituisce il timbro
   * con cui l'ha scritto. Il timbro si prende prima di provare a scrivere: il download e' avvenuto
   * adesso anche se il disco e' pieno, e chi ha appena scaricato deve poterlo dire.
   */
  fun write(
    url: String,
    body: String,
    etag: String? = null,
    lastModified: String? = null,
  ): Long {
    val stamp = clock()
    runCatching {
      directory.mkdirs()
      sweep()
      val file = fileFor(url)
      val metaFile = metaFileFor(url)
      // Prima via i validatori vecchi, poi il corpo per intero su un file temporaneo e una rinomina:
      // un corpo troncato (disco pieno) col vecchio ETag accanto riceverebbe `304` per sempre.
      metaFile.delete()
      // Un temporaneo per scrittura (nome unico): due scritture dello stesso URL non si mescolano.
      val partial = File.createTempFile(file.name, PARTIAL_SUFFIX, directory)
      try {
        partial.writeText(body)
        if (!partial.renameTo(file)) {
          file.delete()
          if (!partial.renameTo(file)) return@runCatching
        }
      } finally {
        // Dopo una rinomina riuscita non c'e' piu'; dopo un errore (disco pieno) non resta in cartella.
        partial.delete()
      }
      file.setLastModified(stamp)
      val cleanEtag = etag?.replace(Regex("[\\r\\n]+"), "")?.trim()?.takeIf { it.isNotEmpty() }
      val cleanLastMod = lastModified?.replace(Regex("[\\r\\n]+"), "")?.trim()?.takeIf { it.isNotEmpty() }
      if (cleanEtag != null || cleanLastMod != null) {
        val content = buildString {
          cleanEtag?.let { append(PREFIX_ETAG).append(it).append('\n') }
          cleanLastMod?.let { append(PREFIX_LAST_MODIFIED).append(it).append('\n') }
        }
        metaFile.writeText(content)
      }
    }
    return stamp
  }

  /**
   * Rinnova il timbro e gli eventuali nuovi validatori dopo una risposta `304 Not Modified`,
   * evitando di riscrivere l'intero corpo.
   */
  fun touch(url: String, etag: String? = null, lastModified: String? = null): Long {
    val stamp = clock()
    runCatching {
      val file = fileFor(url)
      if (file.exists()) {
        file.setLastModified(stamp)
      }
      if (etag != null || lastModified != null) {
        val existing = readEntry(url)
        val mergedEtag = (etag ?: existing?.etag)?.replace(Regex("[\\r\\n]+"), "")?.trim()?.takeIf { it.isNotEmpty() }
        val mergedLastMod = (lastModified ?: existing?.lastModified)?.replace(Regex("[\\r\\n]+"), "")?.trim()?.takeIf { it.isNotEmpty() }
        if (mergedEtag != null || mergedLastMod != null) {
          val metaFile = metaFileFor(url)
          metaFile.writeText(
            buildString {
              mergedEtag?.let { append(PREFIX_ETAG).append(it).append('\n') }
              mergedLastMod?.let { append(PREFIX_LAST_MODIFIED).append(it).append('\n') }
            },
          )
        }
      }
    }
    return stamp
  }

  private fun baseName(url: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
    return digest.joinToString("") { "%02x".format(it) }.take(24)
  }

  private fun fileFor(url: String): File = File(directory, "${baseName(url)}.json")

  private fun metaFileFor(url: String): File = File(directory, "${baseName(url)}.meta")

  private val sweptAt = AtomicLong(Long.MIN_VALUE)

  /**
   * Ogni posto nuovo ha indirizzi nuovi, che nessuno riscrive: senza pulizia la cartella cresce per sempre. Alla prima
   * scrittura di ogni avvio e poi al piu' una volta l'ora escono:
   * - i temporanei di un processo ucciso a meta' scrittura, se hanno piu' di un'ora (i recenti possono essere in corso);
   * - le risposte piu' vecchie di [MAX_AGE_MILLIS], e le piu' vecchie finche' il resto non sta in [MAX_BYTES].
   *
   * Al piu' [MAX_SWEPT_FILES] per volta: chi scrive aspetta la pulizia, e la prima puo' trovare migliaia di file.
   */
  private fun sweep() {
    val now = clock()
    val last = sweptAt.get()
    if ((last != Long.MIN_VALUE && now - last in 0 until SWEEP_INTERVAL_MILLIS) || !sweptAt.compareAndSet(last, now)) return
    val wallClock = System.currentTimeMillis()
    val expired = expiryNow()?.let { it - MAX_AGE_MILLIS } ?: Long.MIN_VALUE
    val files = directory.listFiles().orEmpty()
    val (partials, entries) = files.partition { it.name.endsWith(PARTIAL_SUFFIX) }
    partials.filter { wallClock - it.lastModified() > STALE_PARTIAL_MILLIS }.forEach { it.delete() }
    // I validatori (.meta) stanno col loro corpo: da soli non servono a niente.
    val bodies = entries.filter { it.extension == "json" }.map { Triple(it, it.lastModified(), it.length()) }.sortedBy { it.second }
    var bytes = bodies.sumOf { it.third }
    var swept = 0
    for ((file, writtenAt, length) in bodies) {
      if (swept >= MAX_SWEPT_FILES || (writtenAt >= expired && bytes <= MAX_BYTES)) break
      file.delete()
      File(directory, "${file.nameWithoutExtension}.meta").delete()
      bytes -= length
      swept++
    }
  }

  companion object {
    /** Una settimana: quanto vive la risposta piu' longeva che l'app rilegge (la cella di griglia NWS). */
    const val MAX_AGE_MILLIS: Long = 7L * 24 * 3_600_000L

    /** Venti megabyte: un giro completo di tutti i provider pesa meno di uno. */
    const val MAX_BYTES: Long = 20L * 1024 * 1024
    internal const val SWEEP_INTERVAL_MILLIS: Long = 3_600_000L
    internal const val MAX_SWEPT_FILES: Int = 500
    private const val PREFIX_ETAG = "etag="
    private const val PARTIAL_SUFFIX = ".part"
    private const val STALE_PARTIAL_MILLIS = 3_600_000L
    private const val PREFIX_LAST_MODIFIED = "lastModified="
  }
}
