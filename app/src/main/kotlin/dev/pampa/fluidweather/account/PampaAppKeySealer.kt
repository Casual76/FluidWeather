package dev.pampa.fluidweather.account

import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.crypto.PampaCryptoException
import dev.antigravity.fluidengine.account.crypto.PampaEnvelope
import dev.antigravity.fluidengine.account.crypto.PampaLabels
import dev.antigravity.fluidengine.sync.SyncFailure
import dev.antigravity.fluidengine.sync.SyncRelayException
import dev.antigravity.fluidengine.sync.SyncSealContext
import dev.antigravity.fluidengine.sync.SyncSealException
import dev.antigravity.fluidengine.sync.SyncSealedPayload
import dev.antigravity.fluidengine.sync.SyncSealer
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException

/**
 * Sigillo E2E per `engine-sync` con `K_app` (`KeyPurpose.APP`) di Account Pampa:
 * - AES-256-GCM in formato canonico `PampaEnvelope` (`{v:1, e, alg:"A256GCM", n, c}`);
 * - dati associati K4 `accountId|packageName|collection|recordId|version` (`PampaLabels.recordAad`)
 *   cosi' il relay non puo' spostare righe tra spazi, record, versioni o account diversi;
 * - nessun salvataggio di chiavi su disco: le chiavi per epoca arrivano sempre da `PampaAccount.appKey`;
 * - verifica l'account attivo sia PRIMA di sospendere su `fetchAppKeys()` sia LIVE tramite
 *   [confirmAccount] IMMEDIATAMENTE DOPO il rientro di `fetchAppKeys()` — PRIMA di interpretare
 *   anche `Locked`/`NeedsDoor`/`NoE2e` — cosi' un cambio account volontario A -> B interrompe
 *   sempre il giro con `CODE_ABORTED` e non conta mai contro le righe `unreadable` di A.
 */
internal class PampaAppKeySealer(
  private val expectedAccountId: () -> String?,
  private val currentAccountId: () -> String?,
  private val packageName: String,
  private val fetchAppKeys: suspend () -> AppKeyResult,
  private val confirmAccount: suspend (String) -> Boolean = { expected -> currentAccountId() == expected },
  private val expectedRoundKey: () -> Pair<Int, ByteArray>? = { null },
) : SyncSealer {

  override suspend fun seal(context: SyncSealContext, plaintext: ByteArray): SyncSealedPayload {
    val accountId = requireStableAccountId()
    val keys = requireKeysConfirmed(accountId)
    val epoch = keys.current
    val key = keys.keys[epoch]
      ?: throw SyncSealException("Manca la chiave app dell'epoca corrente $epoch")
    return try {
      val aad = PampaLabels.recordAad(accountId, packageName, context.space.value, context.recordId, context.version)
      val envelope = PampaEnvelope.seal(key, epoch, plaintext, aad)
      SyncSealedPayload(envelope.toJson().toByteArray(Charsets.UTF_8), epoch)
    } catch (ce: CancellationException) {
      throw ce
    } catch (e: PampaCryptoException) {
      throw SyncSealException("Impossibile sigillare ${context.space}/${context.recordId}@${context.version}", e)
    }
  }

  override suspend fun open(context: SyncSealContext, payload: SyncSealedPayload): ByteArray {
    val accountId = requireStableAccountId()
    val envelope = try {
      PampaEnvelope.parseJson(payload.bytes.decodeToString())
    } catch (e: PampaCryptoException) {
      throw SyncSealException("Busta cifrata non valida per ${context.recordId}", e)
    }
    if (payload.keyVersion != 0 && payload.keyVersion != envelope.epoch) {
      throw SyncSealException(
        "Epoca keyVersion=${payload.keyVersion} incoerente con busta e=${envelope.epoch} per ${context.recordId}",
      )
    }
    val keys = requireKeysConfirmed(accountId)
    val key = keys.keys[envelope.epoch]
      ?: throw SyncSealException("Manca la chiave app dell'epoca ${envelope.epoch} per ${context.recordId}")
    return try {
      val aad = PampaLabels.recordAad(accountId, packageName, context.space.value, context.recordId, context.version)
      envelope.open(key, aad)
    } catch (ce: CancellationException) {
      throw ce
    } catch (e: PampaCryptoException) {
      throw SyncSealException("Decifrazione fallita o AAD K4 non valido per ${context.recordId}", e)
    }
  }

  private fun requireStableAccountId(): String {
    val expected = expectedAccountId()?.takeIf { it.isNotBlank() }
      ?: throw SyncRelayException(SyncFailure.Rejected(PampaAccountSyncRelay.CODE_ABORTED, "sessione sync senza account"))
    val live = currentAccountId()?.takeIf { it.isNotBlank() }
    if (live != expected) {
      throw SyncRelayException(SyncFailure.Rejected(PampaAccountSyncRelay.CODE_ABORTED, "account cambiato"))
    }
    return expected
  }

  private suspend fun confirmSessionOrAbort(expectedAccountId: String) {
    if (!confirmAccount(expectedAccountId)) {
      throw SyncRelayException(
        SyncFailure.Rejected(PampaAccountSyncRelay.CODE_ABORTED, "sessione account cambiata dopo recupero chiavi"),
      )
    }
  }

  private suspend fun requireKeysConfirmed(accountId: String): AppKeyResult.Ok {
    val result = fetchAppKeys()
    // Conferma LIVE conclusiva PRIMA di interpretare qualsiasi esito: un risultato di B (o di un
    // provider `unavailable`) non deve mai essere classificato come `SyncSealException` (unreadable).
    confirmSessionOrAbort(accountId)
    return when (result) {
      is AppKeyResult.Ok -> {
        // FW-12 (R36): se lo Store dichiara l'account della chiave, respinge subito ogni mismatch.
        if (result.accountId != null && result.accountId != accountId) {
          throw SyncRelayException(
            SyncFailure.Rejected(PampaAccountSyncRelay.CODE_ABORTED, "chiave app legata ad altro account"),
          )
        }
        expectedRoundKey()?.let { (expectedEpoch, expectedBytes) ->
          val actual = result.keys[expectedEpoch]
          if (actual == null || !MessageDigest.isEqual(actual, expectedBytes)) {
            throw SyncRelayException(
              SyncFailure.Rejected(PampaAccountSyncRelay.CODE_ABORTED, "chiave app cambiata durante il giro"),
            )
          }
        }
        result
      }
      // `Locked` (restituito da PampaAccountClient anche su provider `unavailable`), `NeedsDoor` e
      // `NoE2e` sono condizioni del dispositivo/account, MAI righe remote corrotte: lanciano sempre
      // `SyncRelayException` cosi' `SyncSpace.unreadable()` interrompe il giro senza mai accumulare
      // tentativi falliti ne' parcheggiare righe valide in `MetaUnreadable`.
      AppKeyResult.Locked, AppKeyResult.NeedsDoor ->
        throw SyncRelayException(SyncFailure.Rejected(PampaAccountSyncRelay.CODE_LOCKED))
      AppKeyResult.NoE2e ->
        throw SyncRelayException(SyncFailure.Rejected(PampaAccountSyncRelay.CODE_NO_E2E))
      AppKeyResult.NotAllowed -> throw SyncRelayException(SyncFailure.Rejected(PampaAccountSyncRelay.CODE_NOT_ALLOWED))
      AppKeyResult.SignedOut -> throw SyncRelayException(SyncFailure.Rejected(PampaAccountSyncRelay.CODE_SIGNED_OUT))
      AppKeyResult.NoStore -> throw SyncRelayException(SyncFailure.Rejected(PampaAccountSyncRelay.CODE_NO_STORE))
    }
  }
}
