package dev.pampa.fluidweather.feedback

import android.content.Context
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareFiles
import java.io.File
import java.io.IOException

/**
 * Barriera su filesystem contro la ricreazione di file temporanei di feedback/condivisione
 * (`cacheDir/fluid-feedback` e `cacheDir/fluid-share`) da parte di export ZIP o catture gia'
 * entrati nel blocco I/O su `Dispatchers.IO` durante un wipe da remoto (`PampaAccount.onWiped`).
 *
 * Come funziona:
 * - [sealStrict] elimina ricorsivamente entrambe le cartelle (lanciando [IOException] se resta un
 *   file) e piazza al loro percorso un **file regolare vuoto da 0 byte**. Su Linux/Android qualsiasi
 *   thread I/O residuo che invoca `FluidShareFiles.newFile(...)` (`dir.mkdirs()` + `outputStream()`)
 *   o `FluidFeedbackCapture.writePng(...)` riceve `ENOTDIR` / `FileNotFoundException` e non puo'
 *   creare alcuna cartella ne' scrivere alcun byte dopo il wipe.
 * - [unsealIfNeeded] rimuove i due file sigillo da 0 byte al successivo avvio di processo oppure
 *   quando l'utente riapre esplicitamente «Segnala un problema» nella nuova sessione post-wipe.
 */
internal object FeedbackStorageBarrier {

  private const val FEEDBACK_WORK_DIR = "fluid-feedback"

  fun feedbackWorkPath(context: Context): File = File(context.cacheDir, FEEDBACK_WORK_DIR)

  fun shareRootPath(context: Context): File = FluidShareFiles.root(context)

  fun sealStrict(context: Context) {
    sealPathStrict(feedbackWorkPath(context))
    sealPathStrict(shareRootPath(context))
  }

  fun unsealIfNeeded(context: Context) {
    unsealPath(feedbackWorkPath(context))
    unsealPath(shareRootPath(context))
  }

  internal fun sealPathStrict(target: File) {
    if (target.exists() && (!target.deleteRecursively() || target.exists())) {
      throw IOException("Impossibile eliminare la cartella temporanea ${target.name}")
    }
    val parent = target.parentFile
    if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
      throw IOException("Impossibile preparare la cartella cache per ${target.name}")
    }
    if (!target.createNewFile() || !target.isFile || target.length() != 0L) {
      throw IOException("Impossibile sigillare il percorso temporaneo ${target.name}")
    }
  }

  internal fun unsealPath(target: File) {
    if (target.isFile && target.length() == 0L) {
      target.delete()
    }
  }
}
