package dev.pampa.fluidweather

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.account.AccountSections
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.pampa.fluidweather.strings.R

/** Dopo quanto un avvio che non si apre dice perche', invece di restare una pagina vuota. */
internal const val STARTUP_HELD_NOTICE_MILLIS = 6_000L

/** Perche' l'app non mostra ancora i suoi dati (2.2.1). */
internal enum class StartupHeld {
  /** Un'uscita da remoto confermata: i dati si tolgono, e la fine la deve confermare Pampa Store. */
  RemoteExit,

  /** Un ripristino o uno svuotamento lasciato a meta' che non riesce a finire: il disco pieno, un file bloccato. */
  Storage,
}

/** Al posto della Home finche' l'app non puo' aprirsi. Riprova da sola: qui si dice solo che cosa aspetta. */
@Composable
internal fun StartupHeldScreen(held: StartupHeld, onOpenStore: (() -> Unit)?) {
  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background)
      .safeDrawingPadding()
      .verticalScroll(rememberScrollState())
      .padding(24.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    val exit = held == StartupHeld.RemoteExit
    Text(
      text = stringResource(if (exit) R.string.held_exit_title else R.string.held_storage_title),
      style = MaterialTheme.typography.headlineSmall,
      color = MaterialTheme.colorScheme.onSurface,
      textAlign = TextAlign.Center,
    )
    Text(
      text = stringResource(if (exit) R.string.held_exit_text else R.string.held_storage_text),
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = TextAlign.Center,
    )
    if (exit && onOpenStore != null) {
      FluidButton(text = stringResource(R.string.held_open_store), style = FluidButtonStyle.Tinted, onClick = onOpenStore)
    }
  }
}

/** Apre Pampa Store sulla sua pagina principale; null se lo Store non c'e'. */
internal fun pampaStoreOpener(context: Context): (() -> Unit)? {
  val section = PampaAccount.storeIntent(context, AccountSections.ACCOUNT) ?: return null
  val home = (section.`package` ?: section.component?.packageName)?.let(context.packageManager::getLaunchIntentForPackage)
  return { runCatching { context.startActivity((home ?: section).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
}
