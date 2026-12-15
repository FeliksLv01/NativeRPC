package com.nativerpc.lint;

import static com.android.tools.lint.checks.infrastructure.TestFiles.kotlin;
import static com.android.tools.lint.checks.infrastructure.TestLintTask.lint;

import com.android.tools.lint.checks.infrastructure.TestLintResult;
import com.android.tools.lint.checks.infrastructure.TestMode;
import org.junit.Test;

public class SyncFunctionThreadDetectorTest {
    private TestLintResult check(String code) {
        return lint().allowMissingSdk().testModes(TestMode.DEFAULT)
                .issues(SyncFunctionThreadDetector.ISSUE)
                .files(
                    kotlin("src/androidx/annotation/Threads.kt", """
                        package androidx.annotation
                        annotation class MainThread
                        annotation class UiThread
                        annotation class AnyThread
                        """),
                    kotlin("src/com/nativerpc/dsl/ServiceDefinitionBuilder.kt", """
                        package com.nativerpc.dsl
                        class ServiceDefinitionBuilder {
                            fun Function(name: String, body: () -> Unit) {}
                            fun <A, B, R> Function(name: String, body: (A, B) -> R) {}
                            fun CallerFunction(name: String, body: () -> Unit) {}
                            fun AsyncFunction(name: String, body: suspend () -> Unit) {}
                        }
                        """),
                    kotlin("src/example/Service.kt", """
                        package example
                        import androidx.annotation.*
                        import com.nativerpc.dsl.ServiceDefinitionBuilder

                        @MainThread fun refresh() {}
                        @UiThread fun draw() {}
                        @UiThread class Screen {
                            fun show() {}
                            @AnyThread fun cached() {}
                        }
                        fun post(body: () -> Unit) {}
                        class Other { fun Function(name: String, body: () -> Unit) {} }
                        fun ServiceDefinitionBuilder.register(screen: Screen) {
                        """ + code + "\n}"))
                .run();
    }

    @Test public void checksOnlySynchronousNativeRpcCallbacks() {
        check("""
            Function("refresh") { refresh() }
            Function("draw", body = { draw() })
            Function("sum") { a: Int, b: Int -> screen.show(); a + b }
            CallerFunction("legacy") { refresh() }
            """).expectErrorCount(4).expectContains("[NativeRpcSyncMainThread]").expectContains("AsyncFunction");
    }

    @Test public void respectsAsyncBoundariesAndUnrelatedApis() {
        check("""
            AsyncFunction("refresh") { refresh(); screen.show() }
            Function("cached") { screen.cached() }
            Function("post") { post { draw() } }
            Other().Function("other") { refresh() }
            """).expectClean();
    }
}
