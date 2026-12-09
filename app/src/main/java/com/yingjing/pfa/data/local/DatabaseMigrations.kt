package com.yingjing.pfa.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** 正式发布前的数据库无损迁移集合。 */
object DatabaseMigrations {
    val MIGRATION_12_13: Migration = object : Migration(12, 13) {
        override fun migrate(database: SupportSQLiteDatabase) {
            database.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `ai_report_records` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `userId` INTEGER NOT NULL,
                    `kind` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `model` TEXT,
                    `markdown` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            database.execSQL(
                """
                CREATE INDEX IF NOT EXISTS `index_ai_report_records_userId_kind_createdAt`
                ON `ai_report_records` (`userId`, `kind`, `createdAt`)
                """.trimIndent(),
            )
        }
    }

    /**
     * 13→14：仅新增市场情绪日线缓存表（恐慌指数 + 叠加价格），不触碰任何既有表。
     * 表内为可重新下载的公开行情，不含用户数据。
     */
    val MIGRATION_13_14: Migration = object : Migration(13, 14) {
        override fun migrate(database: SupportSQLiteDatabase) {
            database.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `market_series_points` (
                    `seriesCode` TEXT NOT NULL,
                    `epochDay` INTEGER NOT NULL,
                    `value` REAL NOT NULL,
                    PRIMARY KEY(`seriesCode`, `epochDay`)
                )
                """.trimIndent(),
            )
        }
    }

    /**
     * 14→15：仅新增 AI 资本开支快照表，不触碰任何既有表。
     * 快照含公开市场数据 + 人工判读，不含用户身份/持仓。
     */
    val MIGRATION_14_15: Migration = object : Migration(14, 15) {
        override fun migrate(database: SupportSQLiteDatabase) {
            database.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `capex_snapshots` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `asOfEpochDay` INTEGER NOT NULL,
                    `method` TEXT NOT NULL,
                    `payloadJson` TEXT NOT NULL,
                    `model` TEXT,
                    `summary` TEXT
                )
                """.trimIndent(),
            )
            database.execSQL(
                """
                CREATE INDEX IF NOT EXISTS `index_capex_snapshots_createdAt`
                ON `capex_snapshots` (`createdAt`)
                """.trimIndent(),
            )
        }
    }

    /**
     * 15→16：持仓表新增 `depreciable` 可空列（「其他」类目的折旧开关）。
     *
     * 只加列、不改既有列：旧行该列为 NULL，读取后视为「不折旧」，估值与升级前完全一致。
     * 年折旧率复用既有 `annualRatePercent`，折旧起算日复用 `startDateEpochMs`
     * （两者原本只被存款使用，其他类目下为空），因此无需再加列。
     */
    val MIGRATION_15_16: Migration = object : Migration(15, 16) {
        override fun migrate(database: SupportSQLiteDatabase) {
            database.execSQL("ALTER TABLE `holdings` ADD COLUMN `depreciable` INTEGER")
        }
    }

    /** 全部已验证迁移（按版本顺序）；DatabaseModule 与测试共用，避免漏注册。 */
    val ALL: Array<Migration> get() = arrayOf(MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16)
}
