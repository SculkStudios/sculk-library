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

/**
 * Marks a map whose shipped entries, the property's default, are added to the file on load when it lacks their keys,
 * so an update that ships a new entry reaches servers whose file already has the map. Entries the file has, and keys
 * it adds, are never changed. A shipped key the operator deletes comes back on the next load: to turn one off, give
 * its value a setting that does, such as `enabled: false`. Applies to a map in a section reached from the top of the
 * file, not to one inside a list, a map or a sealed subtype; the type then needs a default for every property, as a
 * generated file does.
 */
@SculkExperimental
@SerialInfo
@Target(AnnotationTarget.PROPERTY)
public annotation class MergeDefaults
