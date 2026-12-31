/**
 * This is the source code of Cherrygram for Android.
 *
 * We do not and cannot prevent the use of our code,
 * but be respectful and credit the original author.
 *
 * Copyright github.com/arsLan4k1390, 2022-2026.
 *
 * Licensed under the GNU GPL v. 3 or later, with the additional terms
 * in ADDITIONAL_TERMS.md at the root of the repository.
 *
 * Modified for RustGram: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.preferences

import android.content.SharedPreferences
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty
import androidx.core.content.edit

object SharedPrefsCache {
    private val counter = AtomicInteger(0)
    private val watched = WeakHashMap<SharedPreferences, Boolean>()
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        invalidate()
    }

    @JvmField
    @Volatile
    var generation: Int = 0

    @JvmStatic
    fun invalidate() {
        generation = counter.incrementAndGet()
    }

    @JvmStatic
    fun watch(sharedPreferences: SharedPreferences) {
        synchronized(watched) {
            if (watched.put(sharedPreferences, java.lang.Boolean.TRUE) == null) {
                sharedPreferences.registerOnSharedPreferenceChangeListener(listener)
            }
        }
    }
}

class StringPreference(
        private val sharedPreferences: SharedPreferences,
        private val key: String,
        private val defaultValue: String,
) : ReadWriteProperty<Any, String> {
    @Volatile private var cached: String? = null
    @Volatile private var cachedGen: Int = -1

    init {
        SharedPrefsCache.watch(sharedPreferences)
    }

    override fun getValue(thisRef: Any, property: KProperty<*>): String {
        val gen = SharedPrefsCache.generation
        val current = cached
        if (current != null && cachedGen == gen) return current
        val loaded = sharedPreferences.getString(key, defaultValue) ?: defaultValue
        cached = loaded
        cachedGen = gen
        return loaded
    }

    override fun setValue(thisRef: Any, property: KProperty<*>, value: String) {
        val gen = SharedPrefsCache.generation
        cached = value
        cachedGen = gen
        sharedPreferences.edit { putString(key, value) }
    }
}

class IntPreference(
        private val sharedPreferences: SharedPreferences,
        private val key: String,
        private val defaultValue: Int,
) : ReadWriteProperty<Any, Int> {
    @Volatile private var cached: Int = defaultValue
    @Volatile private var cachedGen: Int = -1

    init {
        SharedPrefsCache.watch(sharedPreferences)
    }

    override fun getValue(thisRef: Any, property: KProperty<*>): Int {
        val gen = SharedPrefsCache.generation
        if (cachedGen == gen) return cached
        val loaded = sharedPreferences.getInt(key, defaultValue)
        cached = loaded
        cachedGen = gen
        return loaded
    }

    override fun setValue(thisRef: Any, property: KProperty<*>, value: Int) {
        val gen = SharedPrefsCache.generation
        cached = value
        cachedGen = gen
        sharedPreferences.edit { putInt(key, value) }
    }
}

class FloatPreference(
    private val sharedPreferences: SharedPreferences,
    private val key: String,
    private val defaultValue: Float,
) : ReadWriteProperty<Any, Float> {
    @Volatile private var cached: Float = defaultValue
    @Volatile private var cachedGen: Int = -1

    init {
        SharedPrefsCache.watch(sharedPreferences)
    }

    override fun getValue(thisRef: Any, property: KProperty<*>): Float {
        val gen = SharedPrefsCache.generation
        if (cachedGen == gen) return cached
        val loaded = try {
            sharedPreferences.getFloat(key, defaultValue)
        } catch (_: ClassCastException) {
            val raw = sharedPreferences.all[key]
            val parsed = when (raw) {
                is Number -> raw.toFloat()
                is String -> raw.toFloatOrNull() ?: defaultValue
                else -> defaultValue
            }
            sharedPreferences.edit { putFloat(key, parsed) }
            parsed
        }
        cached = loaded
        cachedGen = gen
        return loaded
    }

    override fun setValue(thisRef: Any, property: KProperty<*>, value: Float) {
        val gen = SharedPrefsCache.generation
        cached = value
        cachedGen = gen
        sharedPreferences.edit { putFloat(key, value) }
    }
}

class BooleanPreference(
        private val sharedPreferences: SharedPreferences,
        private val key: String,
        private val defaultValue: Boolean,
) : ReadWriteProperty<Any, Boolean> {
    @Volatile private var cached: Boolean = defaultValue
    @Volatile private var cachedGen: Int = -1

    init {
        SharedPrefsCache.watch(sharedPreferences)
    }

    override fun getValue(thisRef: Any, property: KProperty<*>): Boolean {
        val gen = SharedPrefsCache.generation
        if (cachedGen == gen) return cached
        val loaded = sharedPreferences.getBoolean(key, defaultValue)
        cached = loaded
        cachedGen = gen
        return loaded
    }

    override fun setValue(thisRef: Any, property: KProperty<*>, value: Boolean) {
        val gen = SharedPrefsCache.generation
        cached = value
        cachedGen = gen
        sharedPreferences.edit { putBoolean(key, value) }
    }
}

class LongPreference(
        private val sharedPreferences: SharedPreferences,
        private val key: String,
        private val defaultValue: Long,
) : ReadWriteProperty<Any, Long> {
    @Volatile private var cached: Long = defaultValue
    @Volatile private var cachedGen: Int = -1

    init {
        SharedPrefsCache.watch(sharedPreferences)
    }

    override fun getValue(thisRef: Any, property: KProperty<*>): Long {
        val gen = SharedPrefsCache.generation
        if (cachedGen == gen) return cached
        val loaded = sharedPreferences.getLong(key, defaultValue)
        cached = loaded
        cachedGen = gen
        return loaded
    }

    override fun setValue(thisRef: Any, property: KProperty<*>, value: Long) {
        val gen = SharedPrefsCache.generation
        cached = value
        cachedGen = gen
        sharedPreferences.edit { putLong(key, value) }
    }
}

fun SharedPreferences.int(key: String, defaultValue: Int): ReadWriteProperty<Any, Int> = IntPreference(this, key, defaultValue)
fun SharedPreferences.float(key: String, defaultValue: Float): ReadWriteProperty<Any, Float> = FloatPreference(this, key, defaultValue)
fun SharedPreferences.boolean(key: String, defaultValue: Boolean): ReadWriteProperty<Any, Boolean> = BooleanPreference(this, key, defaultValue)
fun SharedPreferences.string(key: String, defaultValue: String): ReadWriteProperty<Any, String> = StringPreference(this, key, defaultValue)
fun SharedPreferences.long(key: String, defaultValue: Long): ReadWriteProperty<Any, Long> = LongPreference(this, key, defaultValue)