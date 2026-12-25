package cz.courierledger.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import cz.courierledger.security.DatabaseKeyManager
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [CalendarEntryEntity::class, ShiftEntity::class, RouteEntity::class, CustomerEntity::class,
        OrderEntity::class, MergeGroupEntity::class, StatisticsSnapshotEntity::class, FinancialEntryEntity::class,
        AdvanceEntity::class, FuelExpenseEntity::class, RateRuleEntity::class, SalaryPaymentEntity::class,
        GoalEntity::class, SourcePhotoEntity::class, OcrResultEntity::class, AuditLogEntity::class,
        AppNotificationEntity::class, TripDraft::class],
    version = 5,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun courierDao(): CourierDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE statistics_snapshots ADD COLUMN cumulativeTipsHellers INTEGER")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS trip_drafts (
                    shiftId INTEGER NOT NULL PRIMARY KEY, token TEXT NOT NULL, routeType TEXT NOT NULL,
                    warehouse TEXT NOT NULL, expected INTEGER NOT NULL, startedAt INTEGER NOT NULL,
                    stopsJson TEXT NOT NULL, FOREIGN KEY(shiftId) REFERENCES shifts(id)
                    ON UPDATE NO ACTION ON DELETE CASCADE
                )""")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE orders ADD COLUMN cargo TEXT")
            }
        }

        internal val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Older rows have no verifiable account binding. Never attribute them to the next login.
                db.execSQL("ALTER TABLE calendar_entries ADD COLUMN accountUid TEXT")
                db.execSQL("ALTER TABLE calendar_entries ADD COLUMN importRequestId TEXT")
                db.execSQL("ALTER TABLE routes ADD COLUMN accountUid TEXT")
                db.execSQL("ALTER TABLE orders ADD COLUMN deliveryFloor TEXT")
                db.execSQL("ALTER TABLE orders ADD COLUMN deliveryWindow TEXT")
                db.execSQL("ALTER TABLE orders ADD COLUMN latitude REAL")
                db.execSQL("ALTER TABLE orders ADD COLUMN longitude REAL")
            }
        }

        @Volatile private var instance: AppDatabase? = null
        fun get(context: Context, keys: DatabaseKeyManager): AppDatabase = instance ?: synchronized(this) {
            instance ?: run {
                System.loadLibrary("sqlcipher")
                val factory = SupportOpenHelperFactory(keys.getOrCreateDatabasePassphrase())
                Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "courier-ledger.db")
                    .openHelperFactory(factory)
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
