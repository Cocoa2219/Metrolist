package com.metrolist.music.core

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** A thread-safe map that drops its least recently used entry once it holds more than [maxSize]. */
class LruCache<K : Any, V : Any>(private val maxSize: Int) {
    private val lock = SynchronizedObject()
    private val entries = LinkedHashMap<K, V>()

    operator fun get(key: K): V? =
        synchronized(lock) {
            entries.remove(key)?.also { entries[key] = it }
        }

    operator fun set(key: K, value: V) {
        synchronized(lock) {
            entries.remove(key)
            entries[key] = value
            if (entries.size > maxSize) entries.remove(entries.keys.first())
        }
    }

    fun remove(key: K): V? = synchronized(lock) { entries.remove(key) }

    fun getOrPut(key: K, create: () -> V): V =
        synchronized(lock) {
            get(key) ?: create().also { set(key, it) }
        }
}
