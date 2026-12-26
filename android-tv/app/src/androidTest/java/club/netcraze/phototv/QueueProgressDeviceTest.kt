package club.netcraze.phototv

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class QueueProgressDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "lumi-batch-test-${UUID.randomUUID()}.db"

    @After fun close() { context.deleteDatabase(name) }

    @Test fun progressSurvivesReopeningAndDoesNotBleedIntoTheNextBatch() {
        MobileUploadStore(context, name).use { db ->
            repeat(120) { i ->
                assertTrue(db.enqueue("content://demo/$i", "$i.jpg", 200, "image/jpeg", "a", "1"))
            }
            db.enqueue("content://demo/b", "b.jpg", 200, "image/jpeg", "b", "1")
            db.beginBatch("a", auto = true)
            val first = db.list("a", pendingOnly = true)
            assertEquals(100, first.size)
            first.forEachIndexed { i, file -> db.state(file.id, if (i % 2 == 0) "done" else "duplicate") }
        }
        MobileUploadStore(context, name).use { db ->
            db.beginBatch("a", auto = true)
            val remaining = db.list("a", pendingOnly = true)
            val state = db.progress("a", true, remaining.first().id)
            assertEquals(120, state.total)
            assertEquals(20, state.pending)
            assertEquals(50, state.duplicates)
            assertEquals(83, state.percent(25, false))
            assertEquals(1, db.progress("b", true, "").total)
            remaining.forEach { db.state(it.id, "done") }
            db.enqueue("content://demo/next", "next.jpg", 200, "image/jpeg", "a", "1")
            assertEquals(0, db.progress("a", true, "").batchFinished)
            db.beginBatch("a", auto = true)
            assertEquals(1, db.progress("a", true, "").total)
        }
    }

    @Test fun upgradingVersionOneKeepsJobsAndRespectsDisabledAutoUploads() {
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db: SQLiteDatabase ->
            db.execSQL("""CREATE TABLE jobs(id TEXT PRIMARY KEY, uri TEXT, name TEXT, size INTEGER,
                        mime TEXT, auth TEXT, revision TEXT, state TEXT, error TEXT,
                        source TEXT, visible INTEGER DEFAULT 1)""")
            db.execSQL("INSERT INTO jobs(id,auth,state,source) VALUES('saved','owner','pending','manual')")
            db.execSQL("INSERT INTO jobs(id,auth,state,source) VALUES('auto','owner','pending','auto')")
            db.execSQL("INSERT INTO jobs(id,auth,state,source) VALUES('past','owner','done','manual')")
            db.version = 1
        }
        MobileUploadStore(context, name).use { db ->
            assertEquals(2, db.readableDatabase.version)
            db.beginBatch("owner", auto = false)
            val state = db.progress("owner", false, "saved")
            assertTrue(state.currentPending)
            assertEquals(1, state.total)
            assertEquals(1, state.finished)
            assertEquals(2, db.progress("owner", true, "").pending)
            assertEquals(0, state.percent(90, checking = true))
            assertEquals(30, state.percent(30, checking = false))
        }
    }
}
