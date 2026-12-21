package com.you.walkingtracker.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        Walk::class,
        TrackPoint::class,
        StepDay::class,
        StrideSample::class,
        StrideModelEntity::class,
        Place::class,
        Stop::class,
        StopVisit::class,
        TriggerLog::class,
        RouteGeometry::class,
        CoveredSegment::class,
        RouteFingerprint::class,
        PlacePairName::class,
        PmtilesCachedSegment::class,
        WalkSegment::class,
    ],
    version = 9,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun walkDao(): WalkDao
    abstract fun trackPointDao(): TrackPointDao
    abstract fun stepDayDao(): StepDayDao
    abstract fun strideDao(): StrideDao
    abstract fun placeDao(): PlaceDao
    abstract fun stopDao(): StopDao
    abstract fun triggerLogDao(): TriggerLogDao
    abstract fun routeGeometryDao(): RouteGeometryDao
    abstract fun coveredSegmentDao(): CoveredSegmentDao
    abstract fun routeFingerprintDao(): RouteFingerprintDao
    abstract fun placePairNameDao(): PlacePairNameDao
    abstract fun pmtilesCachedSegmentDao(): PmtilesCachedSegmentDao
    abstract fun walkSegmentDao(): WalkSegmentDao

    companion object {
        const val DB_NAME = "walkingtracker.db"
        const val SCHEMA_VERSION = 9

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `originPlaceId` INTEGER")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `destinationPlaceId` INTEGER")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `place` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `lat` REAL NOT NULL,
                        `lon` REAL NOT NULL,
                        `radiusM` REAL NOT NULL,
                        `type` TEXT NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `stop` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `lat` REAL NOT NULL,
                        `lon` REAL NOT NULL,
                        `visitCount` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `stop_visit` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `walkId` INTEGER NOT NULL,
                        `stopId` INTEGER NOT NULL,
                        `startTime` INTEGER NOT NULL,
                        `endTime` INTEGER NOT NULL,
                        `dwellS` INTEGER NOT NULL,
                        FOREIGN KEY(`walkId`) REFERENCES `walk`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`stopId`) REFERENCES `stop`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_stop_visit_walkId` ON `stop_visit` (`walkId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_stop_visit_stopId` ON `stop_visit` (`stopId`)")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `batteryStartPct` INTEGER")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `batteryEndPct` INTEGER")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `isManualStart` INTEGER NOT NULL DEFAULT 1")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `trigger_log` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `time` INTEGER NOT NULL,
                        `source` TEXT NOT NULL,
                        `decision` TEXT NOT NULL,
                        `reason` TEXT NOT NULL
                    )
                    """.trimIndent(),
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `route_geometry` (
                        `walkId` INTEGER NOT NULL,
                        `startTime` INTEGER NOT NULL,
                        `pointCount` INTEGER NOT NULL,
                        `minLat` REAL NOT NULL,
                        `maxLat` REAL NOT NULL,
                        `minLon` REAL NOT NULL,
                        `maxLon` REAL NOT NULL,
                        `encodedPoints` TEXT NOT NULL,
                        PRIMARY KEY(`walkId`),
                        FOREIGN KEY(`walkId`) REFERENCES `walk`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `covered_segment` (
                        `segmentId` INTEGER NOT NULL,
                        `coveredFraction` REAL NOT NULL,
                        `firstWalked` INTEGER NOT NULL,
                        `lastWalked` INTEGER NOT NULL,
                        `timesWalked` INTEGER NOT NULL,
                        PRIMARY KEY(`segmentId`)
                    )
                    """.trimIndent(),
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `route_fingerprint` (
                        `walkId` INTEGER NOT NULL,
                        `routeKey` TEXT NOT NULL,
                        `originPlaceId` INTEGER,
                        `destinationPlaceId` INTEGER,
                        `startTime` INTEGER NOT NULL,
                        `orderedSegmentIds` TEXT NOT NULL,
                        `timeAtDistanceSamples` TEXT NOT NULL,
                        `totalDistanceM` REAL NOT NULL,
                        `totalTimeS` INTEGER NOT NULL,
                        PRIMARY KEY(`walkId`),
                        FOREIGN KEY(`walkId`) REFERENCES `walk`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_route_fingerprint_routeKey` ON `route_fingerprint` (`routeKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_route_fingerprint_walkId` ON `route_fingerprint` (`walkId`)")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `tags` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `isSuspect` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `gapSpeedMps` REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `waitingTimeS` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `newRecords` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `isApproximateDistance` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `isLowQualityStride` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `place` ADD COLUMN `dormant` INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE `place` ADD COLUMN `dormantRadiusM` REAL NOT NULL DEFAULT 120.0")
                db.execSQL("ALTER TABLE `stop` ADD COLUMN `avgWaitS` INTEGER NOT NULL DEFAULT 0")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `place_pair_name` (
                        `pairKey` TEXT NOT NULL,
                        `originPlaceId` INTEGER NOT NULL,
                        `destinationPlaceId` INTEGER NOT NULL,
                        `customName` TEXT NOT NULL,
                        PRIMARY KEY(`pairKey`)
                    )
                    """.trimIndent(),
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pmtiles_cached_segment` (
                        `segmentId` INTEGER NOT NULL,
                        `tileX` INTEGER NOT NULL,
                        `tileY` INTEGER NOT NULL,
                        `name` TEXT NOT NULL,
                        `highway` TEXT NOT NULL,
                        `lengthM` REAL NOT NULL,
                        `bearingDeg` REAL NOT NULL,
                        `minLat` REAL NOT NULL,
                        `maxLat` REAL NOT NULL,
                        `minLon` REAL NOT NULL,
                        `maxLon` REAL NOT NULL,
                        `encodedPoints` TEXT NOT NULL,
                        `startNode` INTEGER NOT NULL,
                        `endNode` INTEGER NOT NULL,
                        PRIMARY KEY(`segmentId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pmtiles_cached_segment_tileX_tileY` ON `pmtiles_cached_segment` (`tileX`, `tileY`)")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `mode` TEXT NOT NULL DEFAULT 'OUTDOOR'")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `treadmillInclinePct` REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `treadmillSpeedSource` TEXT NOT NULL DEFAULT 'STEPS'")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `treadmillDisplayDistanceM` REAL")
                db.execSQL("ALTER TABLE `place` ADD COLUMN `treadmillExcluded` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `activity` TEXT NOT NULL DEFAULT 'WALK'")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `walkDistanceM` REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `runDistanceM` REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `walkTimeS` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `runTimeS` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `best1kS` INTEGER")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `best1MiS` INTEGER")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `best5kS` INTEGER")
                db.execSQL("ALTER TABLE `walk` ADD COLUMN `best10kS` INTEGER")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `walk_segment` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `walkId` INTEGER NOT NULL,
                        `type` TEXT NOT NULL,
                        `startMs` INTEGER NOT NULL,
                        `endMs` INTEGER NOT NULL,
                        `distanceM` REAL NOT NULL,
                        `steps` INTEGER NOT NULL,
                        `avgPaceSecPerKm` REAL NOT NULL,
                        FOREIGN KEY(`walkId`) REFERENCES `walk`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_walk_segment_walkId` ON `walk_segment` (`walkId`)")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `walk_segment` ADD COLUMN `recoveryTimeS` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `walk_segment` ADD COLUMN `recoveryDistanceM` REAL NOT NULL DEFAULT 0.0")
            }
        }

        val ALL_MIGRATIONS = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
        )

        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
                .addMigrations(*ALL_MIGRATIONS)
                .build()
    }
}
