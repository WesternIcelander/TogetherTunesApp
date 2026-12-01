package io.siggi.togethertunes.shared.offline

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.util.Properties

internal actual fun testDriverFactory(): OfflineDriverFactory = JdbcOfflineDriverFactory()

internal actual fun testDriver(path: String, schema: SqlSchema<QueryResult.Value<Unit>>): SqlDriver =
    JdbcSqliteDriver("jdbc:sqlite:$path", Properties(), schema)
