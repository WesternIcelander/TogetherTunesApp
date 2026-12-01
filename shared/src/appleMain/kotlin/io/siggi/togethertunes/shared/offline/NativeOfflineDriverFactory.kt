package io.siggi.togethertunes.shared.offline

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import co.touchlab.sqliter.DatabaseConfiguration
import io.siggi.togethertunes.shared.offline.db.OfflineDb

/** Apple's offline databases: the system's SQLite (the Xcode targets link `-lsqlite3`). */
class NativeOfflineDriverFactory : OfflineDriverFactory {
    override fun open(path: String): SqlDriver {
        val slash = path.lastIndexOf('/')
        val dir = if (slash > 0) path.substring(0, slash) else null
        val name = path.substring(slash + 1)
        return NativeSqliteDriver(OfflineDb.Schema, name, onConfiguration = { config ->
            config.copy(extendedConfig = config.extendedConfig.copy(basePath = dir))
        })
    }
}
