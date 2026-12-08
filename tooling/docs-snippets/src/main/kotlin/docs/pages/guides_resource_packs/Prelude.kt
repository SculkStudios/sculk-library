package docs.pages.guides_resource_packs

import com.velocitypowered.api.event.player.ServerPostConnectEvent
import docs.given.unreachable
import org.junit.jupiter.api.Assertions.assertEquals
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.event.listen
import studio.sculk.execution.withAsync
import studio.sculk.getOrThrow
import studio.sculk.resourcepack.FontScanner
import studio.sculk.resourcepack.HostedPack
import studio.sculk.resourcepack.JoinPack
import studio.sculk.resourcepack.PackDescriptor
import studio.sculk.resourcepack.PackFiles
import studio.sculk.resourcepack.PackFormat
import studio.sculk.resourcepack.PackFormatRange
import studio.sculk.resourcepack.PackHost
import studio.sculk.resourcepack.PackIds
import studio.sculk.resourcepack.PackMeta
import studio.sculk.resourcepack.PackState
import studio.sculk.resourcepack.ResourcePacks
import studio.sculk.resourcepack.Sha1
import studio.sculk.resourcepack.check
import studio.sculk.resourcepack.model.BuiltPack
import studio.sculk.resourcepack.model.EquipmentModel
import studio.sculk.resourcepack.model.GlyphSpec
import studio.sculk.resourcepack.model.ItemModel
import studio.sculk.resourcepack.model.ItemModelDefinition
import studio.sculk.resourcepack.model.Language
import studio.sculk.resourcepack.model.ModelFile
import studio.sculk.resourcepack.model.PackBuilder
import studio.sculk.resourcepack.model.PackContribution
import studio.sculk.resourcepack.model.PackMerger
import studio.sculk.resourcepack.model.ResourceId
import studio.sculk.resourcepack.model.SelectCase
import studio.sculk.resourcepack.model.SelectProperty
import studio.sculk.resourcepack.model.Sound
import studio.sculk.resourcepack.model.SoundEvent
import studio.sculk.resourcepack.stack
import studio.sculk.resourcepack.testing.FakeResourcePacks
import studio.sculk.resourcepack.toPackFiles
import studio.sculk.resourcepack.velocity.VelocityPacks
import studio.sculk.text.Text
import studio.sculk.velocity.VelocityRuntime
import java.net.URI
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

internal fun buildPack(): PackFiles = unreachable()

internal val packs: ResourcePacks get() = unreachable()
internal val seasonal: HostedPack get() = unreachable()
internal val host: PackHost get() = unreachable()
internal val rubyPng: ByteArray get() = unreachable()
internal val buyOgg: ByteArray get() = unreachable()
internal val shop: BuiltPack get() = unreachable()
internal val hud: BuiltPack get() = unreachable()
internal val meta: PackMeta get() = unreachable()
internal val pack: PackFiles get() = unreachable()
internal val text: Text get() = unreachable()
internal val join: JoinPack get() = unreachable()
internal val playerId: UUID get() = unreachable()
