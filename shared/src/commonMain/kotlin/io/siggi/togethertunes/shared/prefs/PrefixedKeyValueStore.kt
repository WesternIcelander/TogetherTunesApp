package io.siggi.togethertunes.shared.prefs

/** [store] with every key under [prefix] (e.g. one server and account's part of the app's prefs). */
class PrefixedKeyValueStore(private val store: KeyValueStore, private val prefix: String) : KeyValueStore {
    override fun get(key: String): String? = store.get(prefix + key)

    override fun set(key: String, value: String?) = store.set(prefix + key, value)

    override fun removeAll(prefix: String, except: Collection<String>) =
        store.removeAll(this.prefix + prefix, except.map { this.prefix + it })
}
