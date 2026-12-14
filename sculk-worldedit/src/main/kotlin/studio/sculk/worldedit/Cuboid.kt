package studio.sculk.worldedit

/** The blocks from the minimum to the maximum corner of a world, both included: the cuboid of `sculk-regions`, which this module shares. */
@Deprecated("The cuboid is sculk-regions' own, shared with regions and selections.", ReplaceWith("Cuboid", "studio.sculk.region.Cuboid"))
public typealias Cuboid = studio.sculk.region.Cuboid
