package si.skladisce.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ArticleEntity::class,
        StockLocationEntity::class,
        MovementLogEntity::class,
        WarehouseEntity::class,
        MixedBoxEntity::class,
        ReplenishmentEntity::class,
        ReceivingSessionEntity::class,
        ArticleBarcodeEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun warehouseDao(): WarehouseDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `article_barcodes` (
                        `barcode` TEXT NOT NULL,
                        `sku` TEXT NOT NULL,
                        `boxNum` INTEGER NOT NULL DEFAULT 1,
                        `label` TEXT NOT NULL DEFAULT '',
                        `createdAt` TEXT NOT NULL,
                        PRIMARY KEY(`barcode`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_article_barcodes_sku` ON `article_barcodes` (`sku`)"
                )
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "skladisce_native.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
