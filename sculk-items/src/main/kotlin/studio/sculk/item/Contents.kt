@file:OptIn(SculkExperimental::class)

package studio.sculk.item

import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer
import org.bukkit.Color
import studio.sculk.annotation.SculkExperimental
import java.util.UUID

/**
 * The player a head shows (`minecraft:profile`), by [name], [uuid] or skin [texture], at least one.
 *
 * Sculk never looks a profile up, so building and creating the item never blocks or touches the
 * network. A [texture] (the base64 `textures` property value, with its [signature] when it has one)
 * shows that skin on every version with no lookup at all; use it for menus. A [name] or [uuid] alone
 * is sent as it is and the client resolves the skin itself, so the skin may appear late or not at
 * all for a name nobody owns.
 */
@SculkExperimental
public class Profile(
    /** A player name: 1 to 16 printable ASCII characters, no spaces. */
    public val name: String? = null,
    public val uuid: UUID? = null,
    /** The `textures` property value, at most 32767 characters. */
    public val texture: String? = null,
    /** The property's signature, at most 1024 characters; only with [texture]. */
    public val signature: String? = null,
) {
    init {
        require(name != null || uuid != null || texture != null) { "a profile needs a name, a uuid or a texture" }
        name?.let { require(it.length in 1..MAX_NAME && it.all { c -> c.code in 33..126 }) { "'$it' is not a player name" } }
        texture?.let { require(it.isNotEmpty() && it.length <= MAX_TEXTURE) { "texture must be 1 to $MAX_TEXTURE characters" } }
        signature?.let {
            require(texture != null) { "a signature needs a texture" }
            require(it.length <= MAX_SIGNATURE) { "signature must be at most $MAX_SIGNATURE characters" }
        }
    }

    override fun equals(other: Any?): Boolean =
        other is Profile && other.name == name && other.uuid == uuid && other.texture == texture && other.signature == signature

    override fun hashCode(): Int = listOf(name, uuid, texture, signature).hashCode()

    override fun toString(): String = "Profile(name=$name, uuid=$uuid, texture=${texture?.let { "<${it.length} chars>" }})"

    @SculkExperimental
    public companion object {
        public const val MAX_NAME: Int = 16
        public const val MAX_TEXTURE: Int = 32767
        public const val MAX_SIGNATURE: Int = 1024
    }
}

/**
 * What a potion, tipped arrow or splash potion holds (`minecraft:potion_contents`): the [base]
 * potion type, such as `minecraft:strong_healing`, plus [effects]; [color] overrides the liquid's
 * colour and [customName] picks the translated name `item.minecraft.potion.effect.<customName>`.
 * [ItemSpec.check] confirms [base] and every effect type are registered.
 */
@SculkExperimental
public class Potion(
    public val base: Key? = null,
    public val color: Color? = null,
    effects: List<StatusEffect> = emptyList(),
    public val customName: String? = null,
) {
    public val effects: List<StatusEffect> = effects.toList()

    init {
        customName?.let { require(it.isNotBlank()) { "customName must not be blank" } }
    }

    override fun equals(other: Any?): Boolean =
        other is Potion && other.base == base && other.color == color && other.effects == effects && other.customName == customName

    override fun hashCode(): Int = listOf(base, color, effects, customName).hashCode()

    override fun toString(): String = "Potion(base=$base, color=$color, effects=$effects, customName=$customName)"
}

/**
 * A signed book's content (`minecraft:written_book_content`), held to the limits that keep it from
 * disconnecting anyone who opens or carries it: at most [MAX_PAGES] pages, each at most
 * [MAX_PAGE_JSON] characters as JSON, [MAX_BOOK_JSON] for the whole book, and a title of at most
 * [MAX_TITLE] characters.
 *
 * Pages are sent as they are: selector, score and NBT components are never resolved for the reader,
 * so a page built from player input cannot read the server's data.
 */
@SculkExperimental
public class WrittenBook(
    public val title: String,
    public val author: String,
    pages: List<Component>,
    /** 0 for an original, 1 a copy, 2 a copy of a copy, 3 tattered. */
    public val generation: Int = 0,
) {
    public val pages: List<Component> = pages.toList()

    init {
        require(title.length <= MAX_TITLE) { "a book title has at most $MAX_TITLE characters, was ${title.length}" }
        require(author.length <= MAX_PAGE_JSON) { "author must be at most $MAX_PAGE_JSON characters" }
        require(generation in 0..3) { "generation must be 0 to 3, was $generation" }
        requirePages(this.pages.size)
        var total = 0
        this.pages.forEachIndexed { index, page ->
            val json = GsonComponentSerializer.gson().serialize(page).length
            require(json <= MAX_PAGE_JSON) { "page ${index + 1} is $json characters as JSON, above $MAX_PAGE_JSON" }
            total += json
        }
        require(total <= MAX_BOOK_JSON) { "the book is $total characters as JSON, above $MAX_BOOK_JSON" }
    }

    override fun equals(other: Any?): Boolean =
        other is WrittenBook && other.title == title && other.author == author && other.generation == generation && other.pages == pages

    override fun hashCode(): Int = listOf(title, author, pages, generation).hashCode()

    override fun toString(): String = "WrittenBook(title=$title, author=$author, pages=${pages.size}, generation=$generation)"

    @SculkExperimental
    public companion object {
        /** Minecraft's page limit for books. */
        public const val MAX_PAGES: Int = 100

        /** Minecraft's limit for one written page. */
        public const val MAX_PAGE_JSON: Int = 32767

        /** Sculk's limit for a whole book, far below what a client can receive in one packet. */
        public const val MAX_BOOK_JSON: Int = 262_144

        /** Minecraft's limit for a book's title. */
        public const val MAX_TITLE: Int = 32
    }
}

/**
 * An unsigned book and quill's pages (`minecraft:writable_book_content`), as plain text: at most
 * [WrittenBook.MAX_PAGES] pages of at most [MAX_PAGE] characters, the limits of the book editor.
 */
@SculkExperimental
public class WritableBook(pages: List<String>) {
    public val pages: List<String> = pages.toList()

    init {
        requirePages(this.pages.size)
        this.pages.forEachIndexed { index, page ->
            require(page.length <= MAX_PAGE) { "page ${index + 1} has ${page.length} characters, above $MAX_PAGE" }
        }
    }

    override fun equals(other: Any?): Boolean = other is WritableBook && other.pages == pages

    override fun hashCode(): Int = pages.hashCode()

    override fun toString(): String = "WritableBook(pages=${pages.size})"

    @SculkExperimental
    public companion object {
        /** Minecraft's limit for one page in the book editor. */
        public const val MAX_PAGE: Int = 1024
    }
}

private fun requirePages(count: Int) {
    require(count <= WrittenBook.MAX_PAGES) { "a book has at most ${WrittenBook.MAX_PAGES} pages, was $count" }
}
