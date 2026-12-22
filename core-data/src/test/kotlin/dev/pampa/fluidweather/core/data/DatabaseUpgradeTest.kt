package dev.pampa.fluidweather.core.data

import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.ForecastVerification
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.HorizonBucket
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.model.VerificationSemantics
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class DatabaseUpgradeTest {
  private val context get() = RuntimeEnvironment.getApplication()
  private val name = "upgrade.db"

  @After fun cleanup() {
    context.deleteDatabase(name)
  }

  private fun seed(schemaName: String, extra: (SQLiteDatabase) -> Unit = {}) {
    val resource = "${FluidWeatherDatabase::class.java.name}/$schemaName.json"
    val schema = checkNotNull(javaClass.classLoader!!.getResourceAsStream(resource)).bufferedReader().use {
      JSONObject(it.readText()).getJSONObject("database")
    }
    val file = context.getDatabasePath(name)
    file.parentFile!!.mkdirs()
    SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
      val tables = schema.getJSONArray("entities")
      for (index in 0 until tables.length()) {
        val entity = tables.getJSONObject(index)
        fun create(definition: JSONObject) {
          database.execSQL(definition.getString("createSql").replace("\${TABLE_NAME}", entity.getString("tableName")))
        }
        create(entity)
        val indices = entity.optJSONArray("indices") ?: continue
        for (position in 0 until indices.length()) create(indices.getJSONObject(position))
      }
      val setup = schema.getJSONArray("setupQueries")
      for (index in 0 until setup.length()) database.execSQL(setup.getString(index))
      database.version = schema.getInt("version")
      database.execSQL("INSERT INTO pressure_samples (timestampMillis, pressureHpa, source, activity) VALUES (10, 1001.5, 'PERIODIC', 'STILL')")
      database.execSQL("INSERT INTO saved_locations (name, latitude, longitude, sortOrder, zoneId) VALUES ('Bologna', 44.5, 11.3, 0, 'Europe/Rome')")
      database.execSQL("INSERT INTO pending_predictions (providerId, variable, targetTimestampMillis, predictedValue, issuedAtMillis) VALUES ('model', 'temp', 20, 7, 10)")
      database.execSQL("INSERT INTO forecast_verifications (providerId, variable, horizonBucket, absoluteError, verifiedAtMillis) VALUES ('model', 'temp', 'SHORT', 1, 10)")
      extra(database)
    }
  }

  private fun verifyUpgrade(checks: (SupportSQLiteDatabase) -> Unit) {
    repeat(2) {
      val room = FluidWeatherDatabase.buildForName(context, name)
      try {
        val database = room.openHelper.writableDatabase
        assertEquals(11, database.version)
        assertEquals("Bologna", database.single("SELECT name FROM saved_locations WHERE zoneId = 'Europe/Rome'"))
        assertEquals("1001.5", database.single("SELECT pressureHpa FROM pressure_samples"))
        assertEquals("1", database.single("SELECT count(*) FROM pending_predictions WHERE placeKey = 'legacy'"))
        checks(database)
      } finally {
        room.close()
      }
    }
  }

  private fun SupportSQLiteDatabase.single(sql: String): String? = query(sql).use {
    assertEquals(1, it.count)
    check(it.moveToFirst())
    it.getString(0)
  }

  @Test fun publishedBetaKeepsBothPlacesAndVerificationProvenance() {
    seed("9-beta1") { database ->
      database.execSQL("INSERT INTO pending_predictions VALUES ('model','temp',20,8,10,44.5,11.3,'Bologna','peer-analysis-v2')")
      database.execSQL("UPDATE forecast_verifications SET latitude = 44.5, longitude = 11.3, semanticsVersion = 'peer-analysis-v2'")
    }
    verifyUpgrade { database ->
      assertEquals("2", database.single("SELECT count(*) FROM pending_predictions"))
      assertEquals(8.0, database.single("SELECT predictedValue FROM pending_predictions WHERE placeKey = 'Bologna'")!!.toDouble(), 0.0)
      assertEquals("peer-analysis-v2", database.single("SELECT semanticsVersion FROM forecast_verifications WHERE latitude = 44.5 AND longitude = 11.3"))
      assertEquals(null, database.single("SELECT elapsedRealtimeNanos FROM pressure_samples"))
    }
    val room = FluidWeatherDatabase.buildForName(context, name)
    try {
      runBlocking {
        val store = RoomVerificationStore(room.verificationDao())
        val pending = store.duePending(20)
        store.removePending(pending.filter { it.placeKey == "legacy" })
        val remaining = store.duePending(20).single()
        assertEquals("Bologna", remaining.placeKey)
        assertEquals("peer-analysis-v2", remaining.semanticsVersion)
      }
    } finally {
      room.close()
    }
  }

  /** Le verifiche sui millimetri di prima confrontavano ore diverse: restano nel database, ma non pesano piu'. */
  @Test fun oldRainVerificationsStayButNoLongerCount() {
    seed("9") { database ->
      database.execSQL("INSERT INTO forecast_verifications (providerId, variable, horizonBucket, absoluteError, verifiedAtMillis) VALUES ('met-norway', 'precipitation', 'SHORT', 3, 10)")
      database.execSQL("INSERT INTO forecast_verifications (providerId, variable, horizonBucket, absoluteError, verifiedAtMillis) VALUES ('met-norway', 'temperature', 'SHORT', 1, 10)")
    }
    val room = FluidWeatherDatabase.buildForName(context, name)
    try {
      runBlocking {
        val store = RoomVerificationStore(room.verificationDao())
        assertEquals(emptyList<ForecastVerification>(), store.verificationsFor(FusionVariables.PRECIPITATION, HorizonBucket.SHORT))
        assertEquals(1, store.verificationsFor(FusionVariables.TEMPERATURE, HorizonBucket.SHORT).size)
        store.addVerifications(listOf(ForecastVerification("met-norway", FusionVariables.PRECIPITATION, HorizonBucket.SHORT, 0.2, 20,
          VerificationSemantics.of(FusionVariables.PRECIPITATION))))
        assertEquals(listOf(0.2), store.verificationsFor(FusionVariables.PRECIPITATION, HorizonBucket.SHORT).map { it.absoluteError })
        assertEquals(1, store.allVerifications(0).count { it.variable == FusionVariables.PRECIPITATION })
      }
      assertEquals("2", room.openHelper.writableDatabase.single("SELECT count(*) FROM forecast_verifications WHERE variable = 'precipitation'"))
    } finally {
      room.close()
    }
  }

  @Test fun migrationBranchKeepsSensorTelemetry() {
    seed("9") { database -> database.execSQL("UPDATE pressure_samples SET elapsedRealtimeNanos = 123456, bootCount = 4") }
    verifyUpgrade { database ->
      assertEquals("123456", database.single("SELECT elapsedRealtimeNanos FROM pressure_samples WHERE bootCount = 4"))
      assertEquals("legacy", database.single("SELECT semanticsVersion FROM forecast_verifications"))
    }
  }

  /** Le letture di prima non dicono quanto era precisa la posizione, quelle nuove si'. */
  @Test fun oldSamplesDoNotKnowTheirPositionError() {
    seed("10") { database -> database.execSQL("UPDATE pressure_samples SET latitude = 43.8, longitude = 11.2, verticalAccuracyMeters = 8") }
    verifyUpgrade { database ->
      assertEquals("1", database.single("SELECT count(*) FROM pressure_samples WHERE verticalAccuracyMeters = 8 AND horizontalAccuracyMeters IS NULL"))
    }
    val room = FluidWeatherDatabase.buildForName(context, name)
    try {
      runBlocking {
        val repository = PressureRepository(room.pressureDao()) { 100L }
        val sample = PressureSample(50, 1_000.0, SampleSource.PERIODIC, latitude = 43.8, longitude = 11.2, activity = ActivityKind.STILL, activityConfidence = 85, horizontalAccuracyMeters = 25.0)
        repository.record(listOf(sample))
        assertEquals(listOf(null, 25.0), repository.samplesSince(0).map { it.horizontalAccuracyMeters })
        assertEquals("anche nelle mezz'ore", 25.0, repository.halfHourlyStationarySamplesSince(0).single().horizontalAccuracyMeters!!, 0.0)
      }
    } finally {
      room.close()
    }
  }

  @Test fun stableVersionFollowsBothSteps() {
    seed("8")
    verifyUpgrade { database ->
      assertEquals(null, database.single("SELECT bootCount FROM pressure_samples"))
      assertEquals("legacy", database.single("SELECT semanticsVersion FROM forecast_verifications"))
    }
  }
}
