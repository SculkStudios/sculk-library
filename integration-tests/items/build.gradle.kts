import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":sculk-items"))
}

// Item components changed shape at 1.21.5 and again since, so items run on every Paper anchor as
// well as Folia and Canvas.
val matrix = serverMatrix()
registerServerSuite(
    "verifyItems",
    "Builds item specs on every Paper anchor, Folia and Canvas and checks the stacks through version-neutral API, " +
        "the combat components where the server has them, and every other modelled component, the raw hatch and the stack round trip.",
    matrix.paper + matrix.folia + matrix.canvas,
    runPrefix = "items",
    firstPort = 25631,
    resultsPath = "plugins/SculkItems/results.properties",
    required = listOf(
        "name-and-lore",
        "uncoloured-lore-is-gray",
        "a-name-shows-over-the-items-own",
        "values-are-plain-text",
        "a-component-value-keeps-its-colour",
        "an-items-own-value-wins-over-a-resolver",
        "unbreakable",
        "hidden-parts",
        "persistent-data-survives-bytes",
        "item-stack-and-location-codecs",
        "custom-items",
        // Written and read back from 1.21.11; refused as an UnsupportedCapability on 1.21.4.
        "weapon",
        "blocks-attacks",
        "blocks-attacks-checks-damage-types",
        "attack-range",
        "swing-animation",
        "use-effects",
        "piercing-weapon",
        "kinetic-weapon",
        "minimum-attack-charge",
        "combat-specs-from-configuration",
        // Written and read back on every anchor; the newer fields are refused on 1.21.4, map colour on 26.3.
        "consumable-and-food",
        "use-cooldown-and-remainder",
        "death-protection",
        "equippable-with-a-vanilla-model",
        "equippable-newer-fields",
        "glider",
        "tool-rules",
        "tool-creative-breaking",
        "attribute-modifiers",
        "damage-resistant-repairable-enchantable",
        "repairable-by-items",
        "profile-heads",
        "potion-contents",
        "written-and-writable-books",
        "container-bundle-and-crossbow",
        "custom-name-and-item-name",
        "tooltip-style",
        "hidden-components",
        "trident-and-spear-animations",
        "map-colour",
        "tooltip-lines-split-or-unsupported",
        "vanilla-lines-hide-and-lore-stays",
        "vanilla-lines-hide-and-a-copied-stack-shows-its-text-again",
        "vanilla-lines-hide-on-a-copied-map",
        "what-still-shows-of-a-hidden-tooltip",
        "a-neutral-material-with-a-model-shows-only-its-text",
        "unbreakable-reads-the-same-everywhere",
        "raw-components",
        "registry-entries-are-checked",
        "round-trip-keeps-every-component",
        "round-trip-keeps-what-paper-does-not-expose",
        "from-refuses-empty-stacks",
        "read-side-matches-the-spec",
        "spec-from-configuration-with-a-newer-field",
        "item-config-reads-xitemstack-names",
        "item-config-round-trip",
        "item-config-suggests-names",
        "status-effects-from-text",
        "inventories-count-take-and-match",
    ),
)
