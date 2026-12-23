package com.example.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "agent_runs")
data class AgentRunEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val goal: String,
    val status: String,
    val routingMode: String,
    val totalSteps: Int,
    val localSteps: Int,
    val cloudSteps: Int,
    val visionSteps: Int,
    val startedAtMs: Long,
    val finishedAtMs: Long?
)

@Entity(
    tableName = "agent_steps",
    foreignKeys = [
        ForeignKey(
            entity = AgentRunEntity::class,
            parentColumns = ["id"],
            childColumns = ["runId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("runId")]
)
data class AgentStepEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val runId: Long,
    val stepNumber: Int,
    val brainSource: String,
    val actionType: String,
    val actionSummary: String,
    val rawJson: String,
    val uiTreeSnippet: String,
    val inferenceMs: Long,
    val executionMs: Long,
    val nodeCount: Int,
    val packageName: String,
    val timestampMs: Long
)

@Entity(
    tableName = "app_skills",
    indices = [Index(value = ["goalPattern"], unique = true)]
)
data class AppSkillEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val goalPattern: String,
    val rawGoalExample: String,
    val packageName: String,
    val actionSequenceJson: String,
    val successCount: Int = 1,
    val lastUsedMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "user_memories",
    indices = [Index(value = ["aliasKey"], unique = true)]
)
data class UserMemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val aliasKey: String,
    val resolvedValue: String,
    val category: String = "FACT",
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Dao
interface AgentRunDao {
    @Query("SELECT * FROM agent_runs ORDER BY startedAtMs DESC LIMIT 50")
    fun observeRuns(): Flow<List<AgentRunEntity>>

    @Query("SELECT * FROM agent_steps WHERE runId = :runId ORDER BY stepNumber ASC")
    fun observeStepsForRun(runId: Long): Flow<List<AgentStepEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRun(run: AgentRunEntity): Long

    @Query(
        "UPDATE agent_runs SET status = :status, totalSteps = :totalSteps, localSteps = :localSteps, " +
            "cloudSteps = :cloudSteps, visionSteps = :visionSteps, finishedAtMs = :finishedAtMs WHERE id = :runId"
    )
    suspend fun updateRunSummary(
        runId: Long,
        status: String,
        totalSteps: Int,
        localSteps: Int,
        cloudSteps: Int,
        visionSteps: Int,
        finishedAtMs: Long
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertStep(step: AgentStepEntity)

    @Query("DELETE FROM agent_runs")
    suspend fun clearAll()
}

@Dao
interface AppSkillDao {
    @Query("SELECT * FROM app_skills ORDER BY lastUsedMs DESC LIMIT 100")
    fun observeSkills(): Flow<List<AppSkillEntity>>

    @Query("SELECT * FROM app_skills ORDER BY lastUsedMs DESC LIMIT 100")
    suspend fun getAllSkills(): List<AppSkillEntity>

    @Query("SELECT * FROM app_skills WHERE goalPattern = :pattern LIMIT 1")
    suspend fun findByPattern(pattern: String): AppSkillEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSkill(skill: AppSkillEntity): Long

    @Query("DELETE FROM app_skills WHERE id = :id")
    suspend fun deleteSkill(id: Long)

    @Query("DELETE FROM app_skills")
    suspend fun clearSkills()
}

@Dao
interface UserMemoryDao {
    @Query("SELECT * FROM user_memories ORDER BY updatedAtMs DESC LIMIT 100")
    fun observeMemories(): Flow<List<UserMemoryEntity>>

    @Query("SELECT * FROM user_memories ORDER BY updatedAtMs DESC LIMIT 100")
    suspend fun getAllMemories(): List<UserMemoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMemory(memory: UserMemoryEntity): Long

    @Query("DELETE FROM user_memories WHERE id = :id")
    suspend fun deleteMemory(id: Long)

    @Query("DELETE FROM user_memories")
    suspend fun clearMemories()
}

@Database(
    entities = [
        AgentRunEntity::class,
        AgentStepEntity::class,
        AppSkillEntity::class,
        UserMemoryEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class AgentDatabase : RoomDatabase() {
    abstract fun agentRunDao(): AgentRunDao
    abstract fun appSkillDao(): AppSkillDao
    abstract fun userMemoryDao(): UserMemoryDao

    companion object {
        @Volatile
        private var INSTANCE: AgentDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `app_skills` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `goalPattern` TEXT NOT NULL,
                        `rawGoalExample` TEXT NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `actionSequenceJson` TEXT NOT NULL,
                        `successCount` INTEGER NOT NULL,
                        `lastUsedMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_app_skills_goalPattern` ON `app_skills` (`goalPattern`)"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `user_memories` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `aliasKey` TEXT NOT NULL,
                        `resolvedValue` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_user_memories_aliasKey` ON `user_memories` (`aliasKey`)"
                )
            }
        }

        fun getInstance(context: Context): AgentDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AgentDatabase::class.java,
                    "skyroot_telemetry.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    // Keep only fallbackToDestructiveMigration; calling OnDowngrade afterwards flips requireMigration back to true in Room.
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}

class TelemetryRepository(
    private val dao: AgentRunDao,
    private val skillDao: AppSkillDao? = null,
    private val memoryDao: UserMemoryDao? = null
) {
    val recentRuns: Flow<List<AgentRunEntity>> = dao.observeRuns()
    val savedSkills: Flow<List<AppSkillEntity>> = skillDao?.observeSkills() ?: kotlinx.coroutines.flow.flowOf(emptyList())
    val userMemories: Flow<List<UserMemoryEntity>> = memoryDao?.observeMemories() ?: kotlinx.coroutines.flow.flowOf(emptyList())

    fun stepsForRun(runId: Long): Flow<List<AgentStepEntity>> = dao.observeStepsForRun(runId)

    suspend fun startRun(goal: String, routingMode: String): Long {
        return dao.insertRun(
            AgentRunEntity(
                goal = goal,
                status = "RUNNING",
                routingMode = routingMode,
                totalSteps = 0,
                localSteps = 0,
                cloudSteps = 0,
                visionSteps = 0,
                startedAtMs = System.currentTimeMillis(),
                finishedAtMs = null
            )
        )
    }

    suspend fun recordStep(step: AgentStepEntity) = dao.insertStep(step)

    suspend fun finishRun(
        runId: Long,
        status: String,
        totalSteps: Int,
        localSteps: Int,
        cloudSteps: Int,
        visionSteps: Int
    ) {
        dao.updateRunSummary(
            runId = runId,
            status = status,
            totalSteps = totalSteps,
            localSteps = localSteps,
            cloudSteps = cloudSteps,
            visionSteps = visionSteps,
            finishedAtMs = System.currentTimeMillis()
        )
    }

    suspend fun clearHistory() = dao.clearAll()

    suspend fun getAllSkills(): List<AppSkillEntity> = skillDao?.getAllSkills().orEmpty()

    suspend fun saveSkill(
        goalPattern: String,
        rawGoalExample: String,
        packageName: String,
        actionSequenceJson: String
    ) {
        val daoRef = skillDao ?: return
        if (goalPattern.isBlank() || actionSequenceJson.isBlank() || actionSequenceJson == "[]") return
        val existing = daoRef.findByPattern(goalPattern)
        val now = System.currentTimeMillis()
        if (existing != null) {
            daoRef.upsertSkill(
                existing.copy(
                    packageName = packageName.ifBlank { existing.packageName },
                    actionSequenceJson = actionSequenceJson,
                    successCount = existing.successCount + 1,
                    lastUsedMs = now
                )
            )
        } else {
            daoRef.upsertSkill(
                AppSkillEntity(
                    goalPattern = goalPattern,
                    rawGoalExample = rawGoalExample.take(120),
                    packageName = packageName,
                    actionSequenceJson = actionSequenceJson,
                    successCount = 1,
                    lastUsedMs = now
                )
            )
        }
    }

    suspend fun touchSkillUsed(skill: AppSkillEntity) {
        skillDao?.upsertSkill(
            skill.copy(
                successCount = skill.successCount + 1,
                lastUsedMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteSkill(id: Long) {
        skillDao?.deleteSkill(id)
    }

    suspend fun clearSkills() {
        skillDao?.clearSkills()
    }

    suspend fun getAllMemories(): List<UserMemoryEntity> = memoryDao?.getAllMemories().orEmpty()

    suspend fun upsertMemory(aliasKey: String, resolvedValue: String, category: String = "FACT") {
        val key = aliasKey.trim().lowercase()
        val value = resolvedValue.trim()
        if (key.isEmpty() || value.isEmpty()) return
        memoryDao?.upsertMemory(
            UserMemoryEntity(
                aliasKey = key,
                resolvedValue = value,
                category = category.uppercase(),
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteMemory(id: Long) {
        memoryDao?.deleteMemory(id)
    }

    suspend fun clearMemories() {
        memoryDao?.clearMemories()
    }
}
