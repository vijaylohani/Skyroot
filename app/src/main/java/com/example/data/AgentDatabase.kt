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

@Database(
    entities = [AgentRunEntity::class, AgentStepEntity::class],
    version = 1,
    exportSchema = false
)
abstract class AgentDatabase : RoomDatabase() {
    abstract fun agentRunDao(): AgentRunDao

    companion object {
        @Volatile
        private var INSTANCE: AgentDatabase? = null

        fun getInstance(context: Context): AgentDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AgentDatabase::class.java,
                    "skyroot_telemetry.db"
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}

class TelemetryRepository(private val dao: AgentRunDao) {
    val recentRuns: Flow<List<AgentRunEntity>> = dao.observeRuns()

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
}
