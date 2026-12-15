package docs.pages.guides_doctor

import docs.given.dataPath
import docs.given.unreachable
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.command.CommandGate
import studio.sculk.command.command
import studio.sculk.command.paper.commands
import studio.sculk.config.ConfigFile
import studio.sculk.doctor.Doctor
import studio.sculk.doctor.DoctorOptions
import studio.sculk.doctor.DoctorReport
import studio.sculk.doctor.Redactor
import studio.sculk.doctor.paper.doctor
import studio.sculk.version.MinecraftVersion
import java.nio.file.Path

internal val doctor: Doctor get() = unreachable()

internal val shopConfig: ConfigFile<*> get() = unreachable()

internal val databasePassword: Secret get() = unreachable()

internal fun vaultVersion(): String = unreachable()

/** Asks the licence server whether this copy may run. */
internal suspend fun checkLicence(): Unit = unreachable()
