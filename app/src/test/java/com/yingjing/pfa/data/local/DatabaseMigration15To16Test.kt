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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * 15→16 无损迁移：用已提交的 v15 导出 schema 建真实 v15 文件库，每表写 2 行合成数据，
 * 迁移后逐列比对；`holdings` 多出的 `depreciable` 列必须为 NULL（旧数据 = 不折旧）。
 * 不读取任何真实用户数据库。
 */
@RunWith(AndroidJUnit4::class)
class DatabaseMigration15To16Test {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "migration15-${UUID.randomUUID()}.db"

    @After fun cleanup() { context.deleteDatabase(name) }

    private fun current() = Room.databaseBuilder(context, AppDatabase::class.java, name)
        .addMigrations(*DatabaseMigrations.ALL).allowMainThreadQueries().build()

    private fun schemaV15(): JSONObject {
        val path = "schemas/com.yingjing.pfa.data.local.AppDatabase/15.json"
        val file = listOf(File(path), File("app/$path")).first { it.exists() }
        return JSONObject(file.readText()).getJSONObject("database")
    }

    /** v15 里 holdings 的列名，顺序即 schema 顺序（迁移后用于逐列比对）。 */
    private fun holdingsColumnsV15(): List<String> {
        val entities = schemaV15().getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            if (entity.getString("tableName") == "holdings") {
                val fields = entity.getJSONArray("fields")
                return (0 until fields.length()).map { fields.getJSONObject(it).getString("columnName") }
            }
        }
        error("v15 schema 缺少 holdings 表")
    }

    private fun buildV15(): List<String> {
        val schema = schemaV15()
        assertEquals(15, schema.getInt("version"))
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
            db.version = 15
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

    private fun rows(db: SupportSQLiteDatabase, table: String, columns: List<String>? = null): List<List<String?>> {
        val projection = columns?.joinToString { "`$it`" } ?: "*"
        return db.query("SELECT $projection FROM `$table` ORDER BY 1, 2").use { c ->
            buildList {
                while (c.moveToNext()) add((0 until c.columnCount).map { if (c.isNull(it)) null else c.getString(it) })
            }
        }
    }

    private fun rowsRaw(table: String, columns: List<String>? = null): List<List<String?>> =
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            val projection = columns?.joinToString { "`$it`" } ?: "*"
            db.rawQuery("SELECT $projection FROM `$table` ORDER BY 1, 2", null).use { c ->
                buildList {
                    while (c.moveToNext()) add((0 until c.columnCount).map { if (c.isNull(it)) null else c.getString(it) })
                }
            }
        }

    @Test
    fun migrate15To16_preservesRows_andOldRowsAreNotDepreciable() = runTest {
        val tables = buildV15()
        assertTrue("v15 应含 11 张业务表", tables.size == 11 && "holdings" in tables && "capex_snapshots" in tables)

        val holdingColumns = holdingsColumnsV15()
        val expectedHoldings = rowsRaw("holdings", holdingColumns)
        val expectedOthers = tables.filter { it != "holdings" }.associateWith { rowsRaw(it) }

        val migrated = current()
        val sql = migrated.openHelper.writableDatabase
        assertEquals(16, sql.version)

        // holdings 的既有列必须逐列不变
        assertEquals(expectedHoldings, rows(sql, "holdings", holdingColumns))
        // 其余表完全不变
        expectedOthers.forEach { (table, expected) -> assertEquals(table, expected, rows(sql, table)) }

        // 新增列存在、类型 INTEGER、可空，且旧行为 NULL（= 不折旧，估值与升级前一致）
        val info = sql.query("PRAGMA table_info(`holdings`)").use { c ->
            buildList { while (c.moveToNext()) add(Triple(c.getString(1), c.getString(2), c.getInt(3))) }
        }.last()
        assertEquals("depreciable", info.first)
        assertEquals("INTEGER", info.second)
        assertEquals(0, info.third)
        sql.query("SELECT `depreciable` FROM `holdings`").use { c ->
            var seen = 0
            while (c.moveToNext()) {
                assertTrue(c.isNull(0))
                seen++
            }
            assertEquals(2, seen)
        }

        migrated.close()
    }

    @Test
    fun migrate15To16_depreciationRoundTripsThroughRoom() = runTest {
        buildV15()
        val migrated = current()
        val dao = migrated.holdingDao()
        val before = dao.findById(1) ?: error("seeded row missing")
        assertNull(before.depreciable)

        dao.update(
            before.copy(
                type = "MISC",
                manualValue = 20_000.0,
                annualRatePercent = 25.0,
                startDateEpochMs = 1_767_225_600_000,
                depreciable = true,
            ),
        )

        val after = dao.findById(1) ?: error("row disappeared")
        assertEquals(true, after.depreciable)
        assertEquals(25.0, after.annualRatePercent ?: 0.0, 0.001)
        assertEquals(1_767_225_600_000, after.startDateEpochMs)

        // 关闭折旧后回到 NULL，估值退回录入值
        dao.update(after.copy(depreciable = null))
        assertNull(dao.findById(1)?.depreciable)

        migrated.close()
    }
}
