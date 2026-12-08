// The aggregate as a plain dependency, through the catalog with the BOM aligning it.
dependencies {
    "implementation"(platform(sculkLibs.bom))
    "implementation"(sculkLibs.paperAll)
}
