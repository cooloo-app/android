package app.cooloo.android.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        RoomEntity::class,
        MessageEntity::class,
        DraftEntity::class,
        PendingSendEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class CoolooDatabase : RoomDatabase() {
    abstract fun roomDao(): RoomDao
    abstract fun messageDao(): MessageDao
    abstract fun draftDao(): DraftDao
    abstract fun pendingSendDao(): PendingSendDao

    companion object {
        @Volatile
        private var INSTANCE: CoolooDatabase? = null

        fun getInstance(context: Context): CoolooDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    CoolooDatabase::class.java,
                    "cooloo_cache.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
