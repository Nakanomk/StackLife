package io.github.nakanomk.stacklife.storage

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

internal object SeriesMigration : Migration(17, 18) {
    override fun migrate(connection: SQLiteConnection) = with(connection) {
        for (table in listOf("tasks", "frame_items")) execSQL("ALTER TABLE $table ADD COLUMN scheduleDefaultsJson TEXT NOT NULL DEFAULT '{}'")
        for (column in listOf("anchorDay INTEGER", "frequency TEXT NOT NULL DEFAULT 'DAILY'", "repeatEvery INTEGER NOT NULL DEFAULT 1",
            "weekdayMask INTEGER NOT NULL DEFAULT 0", "monthOrdinal INTEGER", "untilDay INTEGER", "repeatCount INTEGER", "dateShiftDays INTEGER NOT NULL DEFAULT 0"))
            execSQL("ALTER TABLE agenda_schedule_segments ADD COLUMN $column")
        for (table in listOf("course_meetings", "agenda_schedules", "agenda_exceptions")) {
            execSQL("DROP INDEX index_${table}_startMillis")
            execSQL("CREATE INDEX index_${table}_startMillis_endMillis ON $table(startMillis,endMillis)")
        }
    }
}
