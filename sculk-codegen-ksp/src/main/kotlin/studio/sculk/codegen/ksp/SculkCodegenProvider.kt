package studio.sculk.codegen.ksp

import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import studio.sculk.annotation.SculkInternal

/**
 * KSP's entry point, found through `META-INF/services`. Options: `sculk.codegen.package` names the
 * package of `generatedCommands` and `generatedListeners` (the annotated classes' common package by
 * default); `sculk.codegen.requirePermission=true` makes a command without `@Permission` an error.
 */
@SculkInternal
public class SculkCodegenProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor = SculkCodegenProcessor(
        environment.codeGenerator,
        environment.logger,
        CodegenOptions.from(environment.options),
    )
}

internal class CodegenOptions(val aggregatePackage: String?, val requirePermission: Boolean, val problems: List<String>) {
    companion object {
        const val PACKAGE = "sculk.codegen.package"
        const val REQUIRE_PERMISSION = "sculk.codegen.requirePermission"
        private val PACKAGE_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*")

        fun from(options: Map<String, String>): CodegenOptions {
            val problems = mutableListOf<String>()
            val aggregatePackage = options[PACKAGE]?.takeIf(String::isNotBlank)
            if (aggregatePackage != null && !PACKAGE_NAME.matches(aggregatePackage)) {
                problems += "KSP option $PACKAGE is '$aggregatePackage', which is not a package name."
            }
            val raw = options[REQUIRE_PERMISSION]
            val requirePermission = raw?.toBooleanStrictOrNull()
            if (raw != null && requirePermission == null) problems += "KSP option $REQUIRE_PERMISSION is '$raw'; use true or false."
            return CodegenOptions(aggregatePackage, requirePermission ?: false, problems)
        }
    }
}
