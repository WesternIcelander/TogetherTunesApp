package io.siggi.togethertunes.shared.offline

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.siggi.togethertunes.shared.offline.db.OfflineDb
import java.util.Properties

// The host tests have no Android SQLite (AndroidOfflineDriverFactory needs a device): JDBC stands in.
internal actual fun testDriverFactory(): OfflineDriverFactory = OfflineDriverFactory { path -> testDriver(path, OfflineDb.Schema) }

internal actual fun testDriver(path: String, schema: SqlSchema<QueryResult.Value<Unit>>): SqlDriver =
    JdbcSqliteDriver("jdbc:sqlite:$path", Properties(), schema)
