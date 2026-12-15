package studio.sculk.config

import kotlinx.serialization.SerialInfo
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable

/** Written above the key when Sculk generates or extends the file. An operator's own comments win. */
@SculkStable
@SerialInfo
@Target(AnnotationTarget.PROPERTY)
public annotation class Comment(vararg val lines: String)

/** An integer must lie in [min]..[max]. */
@SculkStable
@SerialInfo
@Target(AnnotationTarget.PROPERTY)
public annotation class Range(val min: Long, val max: Long)

/** A decimal must lie in [min]..[max]. */
@SculkStable
@SerialInfo
@Target(AnnotationTarget.PROPERTY)
public annotation class DecimalRange(val min: Double, val max: Double)

/** A string must contain something other than whitespace. */
@SculkStable
@SerialInfo
@Target(AnnotationTarget.PROPERTY)
public annotation class NotBlank

/**
 * Marks a property typed as plain text whose value is a secret, such as a private key, or a list or map of them, such
 * as tokens by name: every value inside it is one, a map's keys are not. Such a value is treated as a [ConfigSecret] is,
 * while the code reads it as a `String`: never echoed in an error, never shown by an editor ([ConfigField.secret]),
 * listed by [ConfigFile.secretPaths], replaced in [ConfigFile.redactedText], and its file is created owner-only.
 */
@SculkExperimental
@SerialInfo
@Target(AnnotationTarget.PROPERTY)
public annotation class SecretValue
