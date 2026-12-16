package studio.sculk.itest.loader

import studio.sculk.annotation.SculkInternal
import studio.sculk.tooling.PaperLoaderSource
import java.io.File

/** Writes the loader of this suite's plugin: the output folder, then the libraries it loads. */
@OptIn(SculkInternal::class)
fun main(args: Array<String>) {
    val file = File(args.first(), "studio/sculk/itest/loader/SculkLibraryLoader.java")
    file.parentFile.mkdirs()
    file.writeText(PaperLoaderSource.write("studio.sculk.itest.loader.SculkLibraryLoader", args.drop(1)))
}
