package io.siggi.togethertunes.shared.offline

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import io.siggi.togethertunes.shared.servers.testTempDir
import kotlin.random.Random

/**
 * The platform's [OfflineDriverFactory] as the apps use it (desktop JDBC, Apple native; the Android host tests run
 * on the JVM without Android's SQLite, so JDBC there too).
 */
internal expect fun testDriverFactory(): OfflineDriverFactory

/** A driver on the SQLite file [path] with [schema] (another schema than the offline one: for the migration tests). */
internal expect fun testDriver(path: String, schema: SqlSchema<QueryResult.Value<Unit>>): SqlDriver

/** A fresh folder for a test's databases. */
internal fun testDatabaseDir(): String = testTempDir() + "/offline-" + Random.nextLong(Long.MAX_VALUE)

/** A fresh offline database file in a fresh folder. */
internal fun testDatabasePath(): String {
    val dir = testDatabaseDir()
    createDirectories(dir)
    return "$dir/test.db"
}

/** A schema with no tables at [version]: a database "made by an older app" for the migration tests. */
internal class EmptySchema(override val version: Long) : SqlSchema<QueryResult.Value<Unit>> {
    override fun create(driver: SqlDriver): QueryResult.Value<Unit> = QueryResult.Unit

    override fun migrate(driver: SqlDriver, oldVersion: Long, newVersion: Long, vararg callbacks: app.cash.sqldelight.db.AfterVersion): QueryResult.Value<Unit> =
        QueryResult.Unit
}

/** `PRAGMA user_version`: the schema version the driver recorded. */
internal fun userVersion(driver: SqlDriver): Long =
    driver.executeQuery(null, "PRAGMA user_version", { c -> QueryResult.Value(if (c.next().value) c.getLong(0) else null) }, 0).value ?: -1
