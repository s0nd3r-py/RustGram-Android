package android.util

class LruCache<K, V>(private val capacity: Int) {
    private val data = LinkedHashMap<K, V>(capacity, 0.75f, true)
    @Synchronized fun get(key: K): V? = data[key]
    @Synchronized fun put(key: K, value: V): V? {
        val old = data.put(key, value)
        if (data.size > capacity) data.remove(data.keys.first())
        return old
    }
    @Synchronized fun remove(key: K): V? = data.remove(key)
    @Synchronized fun snapshot(): Map<K, V> = LinkedHashMap(data)
}
