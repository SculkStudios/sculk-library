// The aggregate as a plain dependency, through the catalog with the BOM aligning it.
dependencies {
    "implementation"(platform(sculk.bom))
    "implementation"(sculk.paperAll)
}
