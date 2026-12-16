/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.xposed.hook

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/** 显式契约反射缓存：不做模糊字段猜测，缺失时明确报错。 */
internal class HostAccess {
    private data class Key(val owner: Class<*>, val name: String)

    private val fields = ConcurrentHashMap<Key, Field>()
    private val methods = ConcurrentHashMap<Key, Method>()

    fun findField(owner: Any, name: String): Field = fields.getOrPut(Key(owner.javaClass, name)) {
        var type: Class<*>? = owner.javaClass
        var found: Field? = null
        while (type != null && found == null) {
            found = try {
                type.getDeclaredField(name)
            } catch (_: NoSuchFieldException) {
                null
            }
            type = type.superclass
        }
        requireNotNull(found) { "Missing ${owner.javaClass.name}.$name" }.apply {
            isAccessible = true
        }
    }

    fun nullableField(owner: Any, name: String): Any? = findField(owner, name).get(owner)

    fun field(owner: Any, name: String): Any = nullableField(owner, name)
        ?: error("Null ${owner.javaClass.name}.$name")

    fun callNullable(owner: Any, name: String): Any? = methods.getOrPut(Key(owner.javaClass, name)) {
        owner.javaClass.getMethod(name).apply { isAccessible = true }
    }.invoke(owner)

    fun call(owner: Any, name: String): Any = callNullable(owner, name)
        ?: error("Null ${owner.javaClass.name}.$name()")
}
