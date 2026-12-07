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
