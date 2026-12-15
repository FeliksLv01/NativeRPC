package com.nativerpc.processor

import com.google.devtools.ksp.KspExperimental
import com.google.devtools.ksp.getConstructors
import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFile
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeAlias
import com.google.devtools.ksp.symbol.KSValueArgument
import com.google.devtools.ksp.symbol.KSValueParameter
import com.google.devtools.ksp.symbol.Nullability
import com.google.devtools.ksp.symbol.Visibility
import com.google.devtools.ksp.validate
import java.io.OutputStream

class NativeRPCServiceProcessorProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor {
        return NativeRPCServiceProcessor(
            codeGenerator = environment.codeGenerator,
            logger = environment.logger,
            registryClassName = environment.options["nativeRpc.registryClassName"]
                ?: "NativeRPCGeneratedServiceRegistry",
        )
    }
}

private class NativeRPCServiceProcessor(
    private val codeGenerator: CodeGenerator,
    private val logger: KSPLogger,
    private val registryClassName: String,
) : SymbolProcessor {
    private var generated = false

    override fun process(resolver: Resolver): List<KSAnnotated> {
        if (generated) {
            return emptyList()
        }
        if (!registryClassName.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) {
            logger.error("nativeRpc.registryClassName must be a valid Kotlin class name")
            generated = true
            return emptyList()
        }
        val symbols = resolver.getSymbolsWithAnnotation(ANNOTATION_QUALIFIED_NAME).toList()
        val roots = resolver.getSymbolsWithAnnotation(ROOT_QUALIFIED_NAME).filterIsInstance<KSClassDeclaration>().toList()
        val invalidSymbols = symbols.filterNot { it.validate() }
        if (invalidSymbols.isNotEmpty()) {
            return invalidSymbols
        }
        val declarations = symbols.filterIsInstance<KSClassDeclaration>()
        val services = declarations
            .mapNotNull { declaration -> declaration.toServiceMetadata() }
            .sortedBy { it.qualifiedName }
        // Skip empty source sets (such as unit test source sets without services)
        // so we do not shadow the main registry with an empty generated object.
        if (services.isEmpty() && roots.isEmpty()) {
            return emptyList()
        }
        val registries = if (roots.isEmpty()) emptyList() else dependencyRegistries(resolver)
        generateRegistry(
            services = services,
            registries = registries,
            sourceFiles = (declarations + roots).mapNotNull { it.containingFile }.distinctBy { it.filePath },
        )
        generated = true
        return emptyList()
    }

    private fun KSClassDeclaration.toServiceMetadata(): ServiceMetadata? {
        if (classKind != ClassKind.CLASS) {
            logger.error("@RPCServiceRegister can only be applied to a class", this)
            return null
        }
        val qualifiedName = qualifiedName?.asString()
        if (qualifiedName.isNullOrBlank()) {
            logger.error("@RPCServiceRegister requires a qualified class name", this)
            return null
        }
        if (!isNativeRPCService()) {
            logger.error("@RPCServiceRegister class must inherit NativeRPCService", this)
            return null
        }
        val annotation = annotations.firstOrNull {
            it.annotationType.resolve().declaration.qualifiedName?.asString() == ANNOTATION_QUALIFIED_NAME
        } ?: return null
        val serviceName = annotation.argumentValue<String>("value")
            ?: annotation.argumentValue<String>("serviceName")
        if (serviceName.isNullOrBlank()) {
            logger.error("@RPCServiceRegister requires a non-blank service name", this)
            return null
        }
        val supportedConnectionTypes = annotation.argumentValue<List<Any?>>("connections")
            ?: annotation.argumentValue<List<Any?>>("supportedConnectionTypes")
            ?: emptyList()
        val constructorMode = resolveConstructorMode(qualifiedName) ?: return null
        return ServiceMetadata(
            qualifiedName = qualifiedName,
            serviceName = serviceName,
            supportedConnectionTypes = supportedConnectionTypes,
            constructorMode = constructorMode,
        )
    }

    private fun KSClassDeclaration.isNativeRPCService(): Boolean {
        return superTypes.any { typeReference ->
            val declaration = typeReference.resolve().declaration
            declaration.qualifiedName?.asString() == SERVICE_QUALIFIED_NAME ||
                (declaration as? KSClassDeclaration)?.isNativeRPCService() == true
        }
    }

    private fun KSClassDeclaration.resolveConstructorMode(qualifiedName: String): ConstructorMode? {
        val accessibleConstructors = getConstructors()
            .filter { it.isAccessibleFromGeneratedRegistry(this) }
            .toList()

        val hasExactNullableContextConstructor = accessibleConstructors.any { constructor ->
            val parameters = constructor.parameters
            parameters.size == 1 &&
                parameters.first().resolveContextParameter() == ContextParameterKind.NULLABLE_CONTEXT
        }
        if (hasExactNullableContextConstructor) {
            return ConstructorMode.CONTEXT
        }

        val defaultedNullableContextConstructors = accessibleConstructors.filter { constructor ->
            val parameters = constructor.parameters
            parameters.size > 1 &&
                parameters.first().resolveContextParameter() == ContextParameterKind.NULLABLE_CONTEXT &&
                parameters.drop(1).all { it.hasDefault }
        }
        if (defaultedNullableContextConstructors.size == 1) {
            return ConstructorMode.CONTEXT
        }

        val hasExactNoArgConstructor = accessibleConstructors.any { constructor ->
            constructor.parameters.isEmpty()
        }
        if (hasExactNoArgConstructor) {
            return ConstructorMode.NO_ARG
        }

        val defaultedNoArgConstructors = accessibleConstructors.filter { constructor ->
            val parameters = constructor.parameters
            parameters.isNotEmpty() && parameters.all { it.hasDefault }
        }
        if (defaultedNoArgConstructors.size == 1) {
            return ConstructorMode.NO_ARG
        }

        val hasNonNullContextConstructor = accessibleConstructors.any { constructor ->
            val parameters = constructor.parameters
            parameters.isNotEmpty() &&
                parameters.first().resolveContextParameter() == ContextParameterKind.NON_NULL_CONTEXT &&
                parameters.drop(1).all { it.hasDefault }
        }

        val diagnostic = when {
            defaultedNullableContextConstructors.size > 1 ->
                "@RPCServiceRegister class $qualifiedName has ambiguous (NativeRPCContext?) constructors; declare an unambiguous public or internal (NativeRPCContext?) or no-arg () constructor"
            defaultedNoArgConstructors.size > 1 ->
                "@RPCServiceRegister class $qualifiedName has ambiguous no-arg constructors; declare an unambiguous public or internal (NativeRPCContext?) or no-arg () constructor"
            hasNonNullContextConstructor ->
                "@RPCServiceRegister class $qualifiedName cannot use a non-null NativeRPCContext constructor because NativeRPCServiceCenter passes NativeRPCContext?; declare a public or internal (NativeRPCContext?) or no-arg () constructor"
            else ->
                "@RPCServiceRegister class $qualifiedName must declare a public or internal no-arg () or (NativeRPCContext?) constructor"
        }
        logger.error(diagnostic, this)
        return null
    }

    private fun KSFunctionDeclaration.isAccessibleFromGeneratedRegistry(owner: KSClassDeclaration): Boolean {
        return when (getVisibility()) {
            Visibility.PUBLIC, Visibility.INTERNAL -> true
            Visibility.JAVA_PACKAGE -> owner.packageName.asString() == GENERATED_PACKAGE
            Visibility.PRIVATE, Visibility.PROTECTED, Visibility.LOCAL -> false
        }
    }

    private fun KSValueParameter.resolveContextParameter(): ContextParameterKind {
        if (isVararg) {
            return ContextParameterKind.OTHER
        }
        var currentType = type.resolve()
        var isNullable = currentType.nullability == Nullability.NULLABLE
        val visitedAliases = mutableSetOf<String>()
        while (currentType.declaration is KSTypeAlias) {
            val alias = currentType.declaration as KSTypeAlias
            val aliasName = alias.qualifiedName?.asString() ?: alias.simpleName.asString()
            if (!visitedAliases.add(aliasName)) {
                break
            }
            currentType = alias.type.resolve()
            if (currentType.nullability == Nullability.NULLABLE) {
                isNullable = true
            }
        }
        if (currentType.declaration.qualifiedName?.asString() != CONTEXT_QUALIFIED_NAME) {
            return ContextParameterKind.OTHER
        }
        return if (isNullable) {
            ContextParameterKind.NULLABLE_CONTEXT
        } else {
            ContextParameterKind.NON_NULL_CONTEXT
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> com.google.devtools.ksp.symbol.KSAnnotation.argumentValue(name: String): T? {
        return arguments.firstOrNull { argument: KSValueArgument ->
            argument.name?.asString() == name
        }?.value as? T
    }

    @OptIn(KspExperimental::class)
    private fun dependencyRegistries(resolver: Resolver): List<String> =
        resolver.getDeclarationsFromPackage(GENERATED_PACKAGE)
            .filterIsInstance<KSClassDeclaration>()
            .filter { declaration ->
                declaration.simpleName.asString() != registryClassName && declaration.superTypes.any {
                    it.resolve().declaration.qualifiedName?.asString() == REGISTRY_QUALIFIED_NAME
                }
            }
            .mapNotNull { it.qualifiedName?.asString() }
            .distinct()
            .sorted()
            .toList()

    private fun generateRegistry(
        services: List<ServiceMetadata>,
        registries: List<String>,
        sourceFiles: List<KSFile>,
    ) {
        val dependencies = Dependencies(
            aggregating = true,
            sources = sourceFiles.toTypedArray(),
        )
        codeGenerator.createNewFile(
            dependencies = dependencies,
            packageName = GENERATED_PACKAGE,
            fileName = registryClassName,
            extensionName = "kt",
        ).use { output ->
            output.writeUtf8(buildRegistrySource(services, registries))
        }
    }

    private fun buildRegistrySource(services: List<ServiceMetadata>, registries: List<String>): String {
        return buildString {
            appendLine("package $GENERATED_PACKAGE")
            appendLine()
            appendLine("import com.nativerpc.core.NativeRPCConnectionType")
            appendLine("import com.nativerpc.core.NativeRPCServiceCenter")
            appendLine()
            appendLine("object $registryClassName : com.nativerpc.core.NativeRPCServiceRegistry {")
            appendLine("    override fun registerAll() {")
            registries.forEach { appendLine("        $it.registerAll()") }
            services.forEach { service ->
                appendLine("        NativeRPCServiceCenter.register(")
                appendLine("            serviceName = ${service.serviceName.kotlinStringLiteral()},")
                appendLine("            supportedConnectionTypes = ${service.supportedConnectionTypesExpression()},")
                appendLine("        ) { context ->")
                appendLine("            ${service.constructorExpression()}")
                appendLine("        }")
            }
            appendLine("    }")
            appendLine("}")
        }
    }

    private fun ServiceMetadata.supportedConnectionTypesExpression(): String {
        if (supportedConnectionTypes.isEmpty()) {
            return "setOf(NativeRPCConnectionType.FLUTTER, NativeRPCConnectionType.WEB_VIEW, NativeRPCConnectionType.WEB_SOCKET, NativeRPCConnectionType.REACT_NATIVE, NativeRPCConnectionType.CUSTOM)"
        }
        val values = supportedConnectionTypes
            .mapNotNull { value -> value.toConnectionTypeNameOrNull() }
            .distinct()
        if (values.isEmpty()) {
            return "setOf(NativeRPCConnectionType.FLUTTER, NativeRPCConnectionType.WEB_VIEW, NativeRPCConnectionType.WEB_SOCKET, NativeRPCConnectionType.REACT_NATIVE, NativeRPCConnectionType.CUSTOM)"
        }
        return values.joinToString(
            prefix = "setOf(",
            postfix = ")",
        ) { name -> "NativeRPCConnectionType.$name" }
    }

    private fun ServiceMetadata.constructorExpression(): String {
        return when (constructorMode) {
            ConstructorMode.CONTEXT -> "$qualifiedName(context)"
            ConstructorMode.NO_ARG -> "$qualifiedName()"
        }
    }

    private fun Any?.toConnectionTypeNameOrNull(): String? {
        val rawName = when (this) {
            is KSType -> declaration.simpleName.asString()
            is String -> substringAfterLast(".")
            else -> toString().substringAfterLast(".")
        }
        return when {
            rawName.equals("flutter", ignoreCase = true) || rawName.equals("FLUTTER", ignoreCase = true) -> "FLUTTER"
            rawName.equals("webView", ignoreCase = true) || rawName.equals("WEB_VIEW", ignoreCase = true) -> "WEB_VIEW"
            rawName.equals("webSocket", ignoreCase = true) || rawName.equals("WEB_SOCKET", ignoreCase = true) -> "WEB_SOCKET"
            rawName.equals("reactNative", ignoreCase = true) || rawName.equals("REACT_NATIVE", ignoreCase = true) -> "REACT_NATIVE"
            rawName.equals("custom", ignoreCase = true) || rawName.equals("CUSTOM", ignoreCase = true) -> "CUSTOM"
            else -> null
        }
    }

    private fun String.kotlinStringLiteral(): String {
        return buildString {
            append('"')
            this@kotlinStringLiteral.forEach { char ->
                when (char) {
                    '$' -> append("\\$")
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(char)
                }
            }
            append('"')
        }
    }

    private fun OutputStream.writeUtf8(value: String) {
        write(value.toByteArray(Charsets.UTF_8))
    }

    private data class ServiceMetadata(
        val qualifiedName: String,
        val serviceName: String,
        val supportedConnectionTypes: List<Any?>,
        val constructorMode: ConstructorMode,
    )

    private enum class ConstructorMode {
        CONTEXT,
        NO_ARG,
    }

    private enum class ContextParameterKind {
        NULLABLE_CONTEXT,
        NON_NULL_CONTEXT,
        OTHER,
    }

    private companion object {
        const val ANNOTATION_QUALIFIED_NAME = "com.nativerpc.core.RPCServiceRegister"
        const val ROOT_QUALIFIED_NAME = "com.nativerpc.core.RPCServiceRegistryRoot"
        const val REGISTRY_QUALIFIED_NAME = "com.nativerpc.core.NativeRPCServiceRegistry"
        const val SERVICE_QUALIFIED_NAME = "com.nativerpc.core.NativeRPCService"
        const val CONTEXT_QUALIFIED_NAME = "com.nativerpc.core.NativeRPCContext"
        const val GENERATED_PACKAGE = "com.nativerpc.generated"
    }
}
