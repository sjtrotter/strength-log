package cloud.trotter.log.strength.diag

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cloud.trotter.log.strength.data.db.StrengthDatabase
import cloud.trotter.log.strength.data.db.entity.PlanEntity
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DiagDatabaseTest {
    @Test fun tableListMatchesNewestSchemaAndRoomWritesNameTheTable() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val db = Room.inMemoryDatabaseBuilder(context, StrengthDatabase::class.java)
            .allowMainThreadQueries().setQueryCoroutineContext(dispatcher).build()
        try {
            val database = DiagDatabase(db)
            val tables = database.tables()
            val repository = sequenceOf(File(System.getProperty("user.dir")), File(System.getProperty("user.dir")).parentFile)
                .first { File(it, "data/schemas").isDirectory }
            val schema = File(repository, "data/schemas/cloud.trotter.log.strength.data.db.StrengthDatabase")
                .listFiles()!!.filter { it.extension == "json" }.maxBy { it.nameWithoutExtension.toInt() }
            val schemaDatabase = Json.parseToJsonElement(schema.readText()).jsonObject.getValue("database").jsonObject
            val expected = schemaDatabase.getValue("entities").jsonArray.map {
                it.jsonObject.getValue("tableName").jsonPrimitive.content
            }.sorted()
            assertEquals(expected, tables)
            assertEquals(schemaDatabase.getValue("version").jsonPrimitive.content.toInt(), database.version())
            val written = CompletableDeferred<String>()
            val events = mutableListOf<String>()
            val observer = backgroundScope.launch(dispatcher) {
                database.observeWrites { kind, fields ->
                    if (kind == "db_write") {
                        val text = (fields.single().second as DiagText).text
                        events += text
                        written.complete(text)
                    }
                }
            }
            runCurrent()
            assertTrue(events.isEmpty())
            db.planDao().insertPlan(PlanEntity(0, "sentinel-plan", "AUTHORED", 0, 0))
            runCurrent()
            assertTrue(withTimeout(2_000) { written.await() }.split(',').contains("plan"))
            assertEquals(1L, database.rowCount("plan"))
            observer.cancelAndJoin()
        } finally {
            db.close()
        }
    }
}
