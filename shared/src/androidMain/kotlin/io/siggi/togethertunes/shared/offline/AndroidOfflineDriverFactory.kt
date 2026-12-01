package io.siggi.togethertunes.shared.offline

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import io.siggi.togethertunes.shared.offline.db.OfflineDb

/** Android's offline databases: the platform's SQLite (an absolute path is used as it is). */
class AndroidOfflineDriverFactory(private val context: Context) : OfflineDriverFactory {
    override fun open(path: String): SqlDriver = AndroidSqliteDriver(OfflineDb.Schema, context.applicationContext, path)
}
