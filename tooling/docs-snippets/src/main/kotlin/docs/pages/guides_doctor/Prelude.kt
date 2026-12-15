package docs.pages.guides_doctor

import docs.given.unreachable
import studio.sculk.annotation.SculkExperimental
import studio.sculk.command.CommandGate
import studio.sculk.command.command
import studio.sculk.command.paper.commands
import studio.sculk.doctor.Doctor
import studio.sculk.doctor.DoctorOptions
import studio.sculk.doctor.DoctorReport
import studio.sculk.doctor.paper.doctor
import studio.sculk.version.MinecraftVersion

internal val doctor: Doctor get() = unreachable()

/** Asks the licence server whether this copy may run. */
internal suspend fun checkLicence(): Unit = unreachable()
