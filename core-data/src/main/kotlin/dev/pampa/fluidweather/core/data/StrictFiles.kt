package dev.pampa.fluidweather.core.data

import java.io.File
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.NoSuchFileException

/**
 * I file di una cartella da svuotare: nessuno se la cartella non c'e'. `File.listFiles()` risponde null anche quando non si
 * riesce a leggerla, e «niente da cancellare» sarebbe una bugia: qui si lancia, e chi svuota lo sa.
 */
fun File.listFilesStrict(): List<File> = try {
  Files.newDirectoryStream(toPath()).use { entries -> entries.map { it.toFile() } }
} catch (_: NoSuchFileException) {
  emptyList()
} catch (error: DirectoryIteratorException) {
  throw error.cause ?: error
}
