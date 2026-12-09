package com.yingjing.pfa.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * 14→15 无损迁移：用**已提交的 v14 导出 schema**（`app/schemas/.../14.json`）建出真实 v14 文件库，
 * 每张表写 2 行合成数据（含中文），迁移后逐列比对 + 新表可写 + 再次打开不丢。
 * 不读取任何真实用户数据库。
 */
@RunWith(AndroidJUnit4::class)
class DatabaseMigration14To15Test {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "migration14-${UUID.randomUUID()}.db"

    @After fun cleanup() { context.deleteDatabase(name) }

    private fun current() = Room.databaseBuilder(context, AppDatabase::class.java, name)
        .addMigrations(*DatabaseMigrations.ALL).allowMainThreadQueries().build()

    private fun schemaV14(): JSONObject {
        val path = "schemas/com.yingjing.pfa.data.local.AppDatabase/14.json"
        val file = listOf(File(path), File("app/$path")).first { it.exists() }
        return JSONObject(file.readText()).getJSONObject("database")
    }

    private fun buildV14(): List<String> {
        val schema = schemaV14()
        assertEquals(14, schema.getInt("version"))
        val tables = mutableListOf<String>()
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                tables += table
                db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = entity.getJSONArray("indices")
                for (j in 0 until indices.length()) {
                    db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            tables.forEach { seed(db, it) }
            db.version = 14
        }
        return tables
    }

    private fun seed(db: SQLiteDatabase, table: String) {
        val columns = db.rawQuery("PRAGMA table_info(`$table`)", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(1) to c.getString(2)) }
        }
        for (row in 1..2) {
            val values = columns.map { (column, type) ->
                when (type) {
                    "INTEGER" -> row.toLong()
                    "REAL" -> row + 0.125
                    else -> "fixture-$column-$row-中文"
                }
            }.toTypedArray()
            db.execSQL(
                "INSERT INTO `$table` (${columns.joinToString { "`${it.first}`" }}) VALUES (${columns.joinToString { "?" }})",
                values,
            )
        }
    }

    private fun rows(
        db: SupportSQLiteDatabase,
        table: String,
        columns: List<String>? = null,
    ): List<List<String?>> =
        db.query("SELECT ${columns?.joinToString { "`$it`" } ?: "*"} FROM `$table` ORDER BY 1, 2").use { c ->
            buildList {
                while (c.moveToNext()) add((0 until c.columnCount).map { if (c.isNull(it)) null else c.getString(it) })
            }
        }

    private fun rowsRaw(table: String, columns: List<String>? = null): List<List<String?>> =
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            db.rawQuery("SELECT ${columns?.joinToString { "`$it`" } ?: "*"} FROM `$table` ORDER BY 1, 2", null).use { c ->
                buildList {
                    while (c.moveToNext()) add((0 until c.columnCount).map { if (c.isNull(it)) null else c.getString(it) })
                }
            }
        }

    private fun columnsRaw(table: String): List<String> =
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            db.rawQuery("PRAGMA table_info(`$table`)", null).use { c ->
                buildList { while (c.moveToNext()) add(c.getString(1)) }
            }
        }

    @Test
    fun migrate14To15_preservesAllRows_createsCapexTable_andReopens() = runTest {
        val tables = buildV14()
        assertTrue("v14 应含 10 张业务表", tables.size == 10 && "market_series_points" in tables)
        // 迁移只允许「加列」；按迁移前的列清单逐列比对，新增列不参与。
        val layout = tables.associateWith { columnsRaw(it) }
        val expected = tables.associateWith { rowsRaw(it, layout.getValue(it)) }

        val migrated = current()
        val sql = migrated.openHelper.writableDatabase
        assertEquals(16, sql.version)
        tables.forEach { assertEquals(it, expected[it], rows(sql, it, layout.getValue(it))) }

        val info = sql.query("PRAGMA table_info(`capex_snapshots`)").use { c ->
            buildList { while (c.moveToNext()) add(Triple(c.getString(1), c.getString(2), c.getInt(5))) }
        }
        assertEquals(
            listOf(
                Triple("id", "INTEGER", 1),
                Triple("createdAt", "INTEGER", 0),
                Triple("asOfEpochDay", "INTEGER", 0),
                Triple("method", "TEXT", 0),
                Triple("payloadJson", "TEXT", 0),
                Triple("model", "TEXT", 0),
                Triple("summary", "TEXT", 0),
            ),
            info,
        )

        val dao = migrated.capexSnapshotDao()
        val id = dao.insert(
            CapexSnapshotEntity(
                createdAt = 1_797_000_000_000,
                asOfEpochDay = 20_000,
                method = "MANUAL",
                payloadJson = "{\"asOf\":\"2026-12-07\"}",
                model = null,
                summary = "fixture",
            ),
        )
        assertTrue(id > 0)
        assertEquals("fixture", dao.latest()?.summary)
        migrated.close()

        val reopened = current()
        try {
            assertEquals("fixture", reopened.capexSnapshotDao().latest()?.summary)
            tables.forEach { assertEquals(it, expected[it], rows(reopened.openHelper.writableDatabase, it, layout.getValue(it))) }
        } finally {
            reopened.close()
        }
    }
}
