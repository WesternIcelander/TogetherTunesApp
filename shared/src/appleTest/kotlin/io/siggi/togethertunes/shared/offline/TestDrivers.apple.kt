package io.siggi.togethertunes.shared.offline

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.cash.sqldelight.driver.native.NativeSqliteDriver

internal actual fun testDriverFactory(): OfflineDriverFactory = NativeOfflineDriverFactory()

internal actual fun testDriver(path: String, schema: SqlSchema<QueryResult.Value<Unit>>): SqlDriver {
    val slash = path.lastIndexOf('/')
    return NativeSqliteDriver(schema, path.substring(slash + 1), onConfiguration = { config ->
        config.copy(extendedConfig = config.extendedConfig.copy(basePath = path.substring(0, slash)))
    })
}
