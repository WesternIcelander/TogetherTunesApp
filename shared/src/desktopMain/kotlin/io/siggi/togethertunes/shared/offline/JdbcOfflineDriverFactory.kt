package io.siggi.togethertunes.shared.offline

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.siggi.togethertunes.shared.offline.db.OfflineDb
import java.util.Properties

/** The desktop's offline databases: SQLite over JDBC (the driver reads and sets `user_version` for the migrations). */
class JdbcOfflineDriverFactory : OfflineDriverFactory {
    override fun open(path: String): SqlDriver = JdbcSqliteDriver("jdbc:sqlite:$path", Properties(), OfflineDb.Schema)
}
