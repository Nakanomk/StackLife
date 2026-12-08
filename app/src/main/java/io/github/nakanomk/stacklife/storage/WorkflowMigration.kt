package io.github.nakanomk.stacklife.storage

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

internal object WorkflowMigration : Migration(18,19) {
    override fun migrate(connection: SQLiteConnection) = with(connection) {
        for (table in listOf("tasks","frame_items","graph_nodes")) execSQL("ALTER TABLE $table ADD COLUMN stepsJson TEXT NOT NULL DEFAULT '[]'")
        execSQL("ALTER TABLE frame_items ADD COLUMN pendingOccurrence INTEGER NOT NULL DEFAULT 0")
        execSQL("ALTER TABLE agenda_exceptions ADD COLUMN pendingStartMillis INTEGER")
        execSQL("ALTER TABLE agenda_exceptions ADD COLUMN pendingEndMillis INTEGER")
        execSQL("CREATE TABLE energy_settings (id INTEGER NOT NULL PRIMARY KEY, enabled INTEGER NOT NULL, manualCapacityUnits REAL, showOverload INTEGER NOT NULL)")
        execSQL("CREATE TABLE energy_effort (subject TEXT NOT NULL PRIMARY KEY, level TEXT NOT NULL, updatedRevision INTEGER NOT NULL, labelKey TEXT NOT NULL, rootId TEXT)")
        execSQL("CREATE INDEX index_energy_effort_rootId ON energy_effort(rootId)")
        execSQL("""CREATE TABLE energy_observations (subject TEXT NOT NULL PRIMARY KEY, completedAtMillis INTEGER NOT NULL,
            cancelledAtMillis INTEGER, recordedDay INTEGER NOT NULL, zoneId TEXT NOT NULL, plannedMillis INTEGER, plannedEffort TEXT,
            actualMinutes INTEGER, feltEffort TEXT, excludeFromLearning INTEGER NOT NULL, seriesKey TEXT, familyKey TEXT NOT NULL,
            effortLabelKey TEXT, revision INTEGER NOT NULL)""")
        for (column in listOf("recordedDay","seriesKey","familyKey")) execSQL("CREATE INDEX index_energy_observations_$column ON energy_observations($column)")
        execSQL("CREATE TABLE energy_days (day INTEGER NOT NULL PRIMARY KEY, zoneId TEXT NOT NULL, rating INTEGER NOT NULL, excludeFromLearning INTEGER NOT NULL, updatedAtMillis INTEGER NOT NULL)")
    }
}
