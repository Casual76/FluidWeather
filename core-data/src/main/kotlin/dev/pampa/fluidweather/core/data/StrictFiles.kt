package dev.pampa.fluidweather.core.data

import java.io.File
import java.io.IOException

/**
 * I file di una cartella da svuotare. `listFiles()` risponde null sia se la cartella non c'e' sia se non si riesce a
 * leggerla: nel secondo caso «niente da cancellare» sarebbe una bugia, e chi svuota deve saperlo.
 */
fun File.listFilesStrict(): List<File> = listFiles()?.toList()
  ?: if (exists()) throw IOException("La cartella $name non si legge") else emptyList()
