package com.education.offlineslm.adapters.sqlite

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet

/**
 * Test-only [SQLiteDriver] backed by `sqlite-jdbc` so AndroidX [SQLiteConnection]
 * code (including FTS5) can run in local JVM unit tests on Windows/macOS/Linux.
 * On Android devices, [SqlitePackProvider] uses [androidx.sqlite.driver.bundled.BundledSQLiteDriver].
 */
class JdbcSqliteDriver : SQLiteDriver {

    override fun open(fileName: String): SQLiteConnection {
        val jdbcConn = DriverManager.getConnection("jdbc:sqlite:$fileName")
        return JdbcSqliteConnection(jdbcConn)
    }

    private class JdbcSqliteConnection(
        private val conn: Connection
    ) : SQLiteConnection {

        override fun prepare(sql: String): SQLiteStatement {
            return JdbcSqliteStatement(conn.prepareStatement(sql))
        }

        override fun close() {
            conn.close()
        }
    }

    private class JdbcSqliteStatement(
        private val stmt: PreparedStatement
    ) : SQLiteStatement {

        private var resultSet: ResultSet? = null
        private var executed = false

        override fun bindBlob(index: Int, value: ByteArray) = stmt.setBytes(index, value)
        override fun bindDouble(index: Int, value: Double) = stmt.setDouble(index, value)
        override fun bindLong(index: Int, value: Long) = stmt.setLong(index, value)
        override fun bindText(index: Int, value: String) = stmt.setString(index, value)
        override fun bindNull(index: Int) = stmt.setObject(index, null)

        override fun getBlob(index: Int): ByteArray = resultSet!!.getBytes(index + 1) ?: ByteArray(0)
        override fun getDouble(index: Int): Double = resultSet!!.getDouble(index + 1)
        override fun getLong(index: Int): Long = resultSet!!.getLong(index + 1)
        override fun getText(index: Int): String = resultSet!!.getString(index + 1) ?: ""
        override fun isNull(index: Int): Boolean = resultSet!!.getObject(index + 1) == null

        override fun getColumnCount(): Int = resultSet?.metaData?.columnCount ?: 0
        override fun getColumnName(index: Int): String =
            resultSet?.metaData?.getColumnName(index + 1) ?: ""
        override fun getColumnType(index: Int): Int = when (resultSet?.getObject(index + 1)) {
            null -> 5 // SQLITE_DATA_NULL
            is ByteArray -> 4 // SQLITE_DATA_BLOB
            is Double, is Float -> 2 // SQLITE_DATA_FLOAT
            is Number -> 1 // SQLITE_DATA_INTEGER
            else -> 3 // SQLITE_DATA_TEXT
        }

        override fun step(): Boolean {
            if (!executed) {
                executed = true
                val hasResultSet = stmt.execute()
                if (!hasResultSet) return false
                resultSet = stmt.resultSet
            }
            return resultSet?.next() ?: false
        }

        override fun reset() {
            resultSet?.close()
            resultSet = null
            executed = false
        }

        override fun clearBindings() {
            stmt.clearParameters()
        }

        override fun close() {
            resultSet?.close()
            stmt.close()
        }
    }
}
