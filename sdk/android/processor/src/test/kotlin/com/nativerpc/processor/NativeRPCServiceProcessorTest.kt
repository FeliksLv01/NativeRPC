package com.nativerpc.processor

import com.google.devtools.ksp.impl.KotlinSymbolProcessing
import com.google.devtools.ksp.processing.KSPJvmConfig
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.symbol.KSNode
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

class NativeRPCServiceProcessorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun noArgAndNullableContextConstructorsGenerateCompilableRegistry() {
        val result = runProcessor(
            """
            package com.example

            import com.nativerpc.core.NativeRPCContext
            import com.nativerpc.core.NativeRPCService
            import com.nativerpc.core.RPCServiceRegister

            typealias NullableCtxAlias = NativeRPCContext?

            @RPCServiceRegister("implicitNoArg")
            class ImplicitNoArgService : NativeRPCService()

            @RPCServiceRegister("explicitNoArg")
            class ExplicitNoArgService() : NativeRPCService()

            @RPCServiceRegister("nullablePrimary")
            class NullablePrimaryService(val ctx: NativeRPCContext?) : NativeRPCService()

            @RPCServiceRegister("nullableSecondary")
            class NullableSecondaryService() : NativeRPCService() {
                constructor(ctx: NativeRPCContext?) : this()
            }

            @RPCServiceRegister("nullableWithDefault")
            class NullableWithDefaultService(val ctx: NativeRPCContext? = null) : NativeRPCService()

            @RPCServiceRegister("nullableWithExtraDefault")
            class NullableWithExtraDefaultService(
                val ctx: NativeRPCContext?,
                val flag: Boolean = false,
            ) : NativeRPCService()

            @RPCServiceRegister("nullableAlias")
            class NullableAliasService(val ctx: NullableCtxAlias) : NativeRPCService()

            @RPCServiceRegister("internalNullable")
            class InternalNullableService internal constructor(val ctx: NativeRPCContext?) : NativeRPCService()
            """.trimIndent(),
            compileGenerated = true,
        )

        assertEquals(KotlinSymbolProcessing.ExitCode.OK, result.kspExitCode)
        assertTrue("Unexpected KSP errors: ${result.errors}", result.errors.isEmpty())
        val generated = result.generatedRegistry
        assertNotNull("Expected generated registry", generated)
        assertTrue(generated!!.contains("com.example.ImplicitNoArgService()"))
        assertTrue(generated.contains("com.example.ExplicitNoArgService()"))
        assertTrue(generated.contains("com.example.NullablePrimaryService(context)"))
        assertTrue(generated.contains("com.example.NullableSecondaryService(context)"))
        assertTrue(generated.contains("com.example.NullableWithDefaultService(context)"))
        assertTrue(generated.contains("com.example.NullableWithExtraDefaultService(context)"))
        assertTrue(generated.contains("com.example.NullableAliasService(context)"))
        assertTrue(generated.contains("com.example.InternalNullableService(context)"))
        assertEquals(
            "Generated Kotlin failed to compile:\n${result.compileOutput}\n\n$generated",
            ExitCode.OK,
            result.compileExitCode,
        )
    }

    @Test
    fun registryUsesAnnotationIdentifierAndServiceFactory() {
        val result = runProcessor(
            """
            package com.example
            import com.nativerpc.core.*

            @RPCServiceRegister("counter", connections = [NativeRPCConnectionType.FLUTTER])
            class RenamedService : NativeRPCService()
            """.trimIndent(), compileGenerated = true,
        )
        assertTrue(result.errors.toString(), result.errors.isEmpty())
        val registry = result.generatedRegistry!!
        assertTrue(registry.contains("serviceName = \"counter\""))
        assertTrue(registry.contains("com.example.RenamedService()"))
        assertTrue(registry.contains("setOf(NativeRPCConnectionType.FLUTTER)"))
        assertEquals(result.compileOutput, ExitCode.OK, result.compileExitCode)
    }

    @Test
    fun blankServiceIdentifierFailsAtCompileTime() {
        val result = runProcessor(
            """
            package com.example
            import com.nativerpc.core.*

            @RPCServiceRegister("   ")
            class Counter : NativeRPCService()
            """.trimIndent(),
        )
        assertEquals(KotlinSymbolProcessing.ExitCode.PROCESSING_ERROR, result.kspExitCode)
        assertTrue(result.errors.single().contains("non-blank service name"))
        assertNull(result.generatedRegistry)
    }

    @Test
    fun nonNullContextOnlyFailsWithAccurateDiagnostic() {
        val result = runProcessor(
            """
            package com.example

            import com.nativerpc.core.NativeRPCContext
            import com.nativerpc.core.NativeRPCService
            import com.nativerpc.core.RPCServiceRegister

            @RPCServiceRegister("nonNullOnly")
            class NonNullOnlyService(val ctx: NativeRPCContext) : NativeRPCService()
            """.trimIndent(),
        )

        assertEquals(KotlinSymbolProcessing.ExitCode.PROCESSING_ERROR, result.kspExitCode)
        assertNull("Should not generate broken registry when no valid service exists", result.generatedRegistry)
        assertEquals(1, result.errors.size)
        val error = result.errors.single()
        assertTrue(error, error.contains("com.example.NonNullOnlyService"))
        assertTrue(error, error.contains("non-null NativeRPCContext"))
        assertTrue(error, error.contains("NativeRPCContext?"))
    }

    @Test
    fun nonNullContextTypeAliasOnlyFailsWithAccurateDiagnostic() {
        val result = runProcessor(
            """
            package com.example

            import com.nativerpc.core.NativeRPCContext
            import com.nativerpc.core.NativeRPCService
            import com.nativerpc.core.RPCServiceRegister

            typealias StrictCtxAlias = NativeRPCContext

            @RPCServiceRegister("nonNullAliasOnly")
            class NonNullAliasOnlyService(val ctx: StrictCtxAlias) : NativeRPCService()
            """.trimIndent(),
        )

        assertEquals(KotlinSymbolProcessing.ExitCode.PROCESSING_ERROR, result.kspExitCode)
        assertNull(result.generatedRegistry)
        assertEquals(1, result.errors.size)
        assertTrue(result.errors.single().contains("non-null NativeRPCContext"))
    }

    @Test
    fun nonNullContextPreservesUsableFallbackConstructorsAndCompiles() {
        val result = runProcessor(
            """
            package com.example

            import com.nativerpc.core.NativeRPCContext
            import com.nativerpc.core.NativeRPCService
            import com.nativerpc.core.RPCServiceRegister

            @RPCServiceRegister("nonNullWithNoArgFallback")
            class NonNullWithNoArgFallbackService(val ctx: NativeRPCContext) : NativeRPCService() {
                constructor() : this(NativeRPCContext())
            }

            @RPCServiceRegister("nonNullWithDefaultFallback")
            class NonNullWithDefaultFallbackService(
                val ctx: NativeRPCContext = NativeRPCContext(),
            ) : NativeRPCService()

            @RPCServiceRegister("nonNullWithNullableOverload")
            class NonNullWithNullableOverloadService(val ctx: NativeRPCContext) : NativeRPCService() {
                constructor(ctx: NativeRPCContext?, flag: Boolean = false) : this(ctx ?: NativeRPCContext())
            }

            @RPCServiceRegister("privateNullableWithNoArgFallback")
            class PrivateNullableWithNoArgFallbackService private constructor(
                val ctx: NativeRPCContext?,
            ) : NativeRPCService() {
                constructor() : this(null)
            }
            """.trimIndent(),
            compileGenerated = true,
        )

        assertEquals(KotlinSymbolProcessing.ExitCode.OK, result.kspExitCode)
        assertTrue("Unexpected KSP errors: ${result.errors}", result.errors.isEmpty())
        val generated = result.generatedRegistry
        assertNotNull(generated)
        assertTrue(generated!!.contains("com.example.NonNullWithNoArgFallbackService()"))
        assertFalse(generated.contains("com.example.NonNullWithNoArgFallbackService(context)"))
        assertTrue(generated.contains("com.example.NonNullWithDefaultFallbackService()"))
        assertFalse(generated.contains("com.example.NonNullWithDefaultFallbackService(context)"))
        assertTrue(generated.contains("com.example.NonNullWithNullableOverloadService(context)"))
        assertTrue(generated.contains("com.example.PrivateNullableWithNoArgFallbackService()"))
        assertEquals(
            "Generated Kotlin failed to compile:\n${result.compileOutput}\n\n$generated",
            ExitCode.OK,
            result.compileExitCode,
        )
    }

    @Test
    fun unsupportedConstructorSignaturesFailWithAccurateDiagnostic() {
        val result = runProcessor(
            """
            package com.example

            import com.nativerpc.core.NativeRPCContext
            import com.nativerpc.core.NativeRPCService
            import com.nativerpc.core.RPCServiceRegister

            @RPCServiceRegister("stringArg")
            class StringArgService(val name: String) : NativeRPCService()

            @RPCServiceRegister("extraRequiredArg")
            class ExtraRequiredArgService(val ctx: NativeRPCContext?, val name: String) : NativeRPCService()

            @RPCServiceRegister("privateOnly")
            class PrivateOnlyService private constructor(val ctx: NativeRPCContext?) : NativeRPCService()
            """.trimIndent(),
        )

        assertEquals(KotlinSymbolProcessing.ExitCode.PROCESSING_ERROR, result.kspExitCode)
        assertNull(result.generatedRegistry)
        assertEquals(3, result.errors.size)
        assertTrue(result.errors.any { it.contains("com.example.StringArgService") && it.contains("no-arg () or (NativeRPCContext?)") })
        assertTrue(result.errors.any { it.contains("com.example.ExtraRequiredArgService") && it.contains("no-arg () or (NativeRPCContext?)") })
        assertTrue(result.errors.any { it.contains("com.example.PrivateOnlyService") && it.contains("public or internal") })
    }

    private fun runProcessor(
        source: String,
        compileGenerated: Boolean = false,
    ): ProcessorTestResult {
        val workDir = tempFolder.newFolder()
        val srcDir = File(workDir, "src").apply { mkdirs() }
        val outDir = File(workDir, "out").apply { mkdirs() }
        val kotlinOutDir = File(outDir, "kotlin").apply { mkdirs() }

        val stubFile = File(srcDir, "NativeRPCStubs.kt").apply {
            writeText(NATIVE_RPC_API_STUBS)
        }
        val serviceFile = File(srcDir, "TestServices.kt").apply {
            writeText(source)
        }

        val classpathEntries = System.getProperty("java.class.path")
            .split(File.pathSeparator)
            .filter { it.isNotBlank() }
            .map(::File)
            .filter(File::exists)

        val logger = RecordingKSPLogger()
        val config = KSPJvmConfig.Builder().apply {
            moduleName = "processor-test"
            sourceRoots = listOf(srcDir)
            javaSourceRoots = emptyList()
            projectBaseDir = workDir
            outputBaseDir = outDir
            cachesDir = File(outDir, "caches")
            classOutputDir = File(outDir, "classes")
            kotlinOutputDir = kotlinOutDir
            javaOutputDir = File(outDir, "java")
            resourceOutputDir = File(outDir, "resources")
            languageVersion = "2.2"
            apiVersion = "2.2"
            jvmTarget = "11"
            jdkHome = File(System.getProperty("java.home"))
            libraries = classpathEntries
        }.build()

        val kspExitCode = KotlinSymbolProcessing(
            kspConfig = config,
            symbolProcessorProviders = listOf(NativeRPCServiceProcessorProvider()),
            logger = logger,
        ).execute()

        val generatedFile = File(
            kotlinOutDir,
            "com/nativerpc/generated/NativeRPCGeneratedServiceRegistry.kt",
        )
        val generatedRegistry = if (generatedFile.exists()) generatedFile.readText() else null

        var compileExitCode: ExitCode? = null
        var compileOutput = ""
        if (compileGenerated && generatedFile.exists()) {
            val classesDir = File(workDir, "compiled-classes").apply { mkdirs() }
            val outBuffer = ByteArrayOutputStream()
            compileExitCode = K2JVMCompiler().exec(
                PrintStream(outBuffer, true, Charsets.UTF_8.name()),
                "-no-stdlib",
                "-classpath",
                classpathEntries.joinToString(File.pathSeparator) { it.absolutePath },
                "-jvm-target",
                "11",
                "-d",
                classesDir.absolutePath,
                stubFile.absolutePath,
                serviceFile.absolutePath,
                generatedFile.absolutePath,
            )
            compileOutput = outBuffer.toString(Charsets.UTF_8.name())
        }

        return ProcessorTestResult(
            kspExitCode = kspExitCode,
            errors = logger.errors,
            generatedRegistry = generatedRegistry,
            compileExitCode = compileExitCode,
            compileOutput = compileOutput,
        )
    }

    private data class ProcessorTestResult(
        val kspExitCode: KotlinSymbolProcessing.ExitCode,
        val errors: List<String>,
        val generatedRegistry: String?,
        val compileExitCode: ExitCode?,
        val compileOutput: String,
    )

    private class RecordingKSPLogger : KSPLogger {
        val errors = mutableListOf<String>()

        override fun logging(message: String, symbol: KSNode?) = Unit
        override fun info(message: String, symbol: KSNode?) = Unit
        override fun warn(message: String, symbol: KSNode?) = Unit
        override fun error(message: String, symbol: KSNode?) {
            errors += message
        }

        override fun exception(e: Throwable) {
            errors += (e.message ?: e.toString())
        }
    }

    private companion object {
        val NATIVE_RPC_API_STUBS = """
            package com.nativerpc.core

            enum class NativeRPCConnectionType {
                FLUTTER,
                WEB_VIEW,
                WEB_SOCKET,
                REACT_NATIVE,
                CUSTOM,
            }

            class NativeRPCContext

            abstract class NativeRPCService

            interface NativeRPCServiceRegistry {
                fun registerAll()
            }

            @Target(AnnotationTarget.CLASS)
            @Retention(AnnotationRetention.RUNTIME)
            annotation class RPCServiceRegister(
                val value: String,
                val connections: Array<NativeRPCConnectionType> = [],
            )

            object NativeRPCServiceCenter {
                fun <T : NativeRPCService> register(
                    serviceName: String,
                    supportedConnectionTypes: Set<NativeRPCConnectionType> = emptySet(),
                    factory: (NativeRPCContext?) -> T,
                ) = Unit
            }
        """.trimIndent()
    }
}
