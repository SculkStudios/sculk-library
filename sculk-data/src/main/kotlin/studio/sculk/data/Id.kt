package studio.sculk.data

import kotlinx.serialization.SerialInfo
import studio.sculk.annotation.SculkExperimental

/**
 * Marks the property that is the table's primary key. An entity has exactly one, and it is not
 * nullable.
 */
@SculkExperimental
@SerialInfo
@Target(AnnotationTarget.PROPERTY)
public annotation class Id

/**
 * Marks an [Id] property of type `Int` or `Long` whose value the engine assigns, counting up and
 * never reusing a key, when a row is added with [Repository.insertAndGetKey]. The entity needs at
 * least one other property, and the key a default such as `0` so a new entity can be built without
 * one.
 */
@SculkExperimental
@SerialInfo
@Target(AnnotationTarget.PROPERTY)
public annotation class GeneratedKey
