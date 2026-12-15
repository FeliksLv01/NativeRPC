package com.nativerpc.lint;

import com.android.tools.lint.detector.api.AnnotationInfo;
import com.android.tools.lint.detector.api.AnnotationUsageInfo;
import com.android.tools.lint.detector.api.AnnotationUsageType;
import com.android.tools.lint.detector.api.Category;
import com.android.tools.lint.detector.api.Detector;
import com.android.tools.lint.detector.api.Implementation;
import com.android.tools.lint.detector.api.Issue;
import com.android.tools.lint.detector.api.JavaContext;
import com.android.tools.lint.detector.api.Scope;
import com.android.tools.lint.detector.api.Severity;
import com.android.tools.lint.detector.api.SourceCodeScanner;
import com.intellij.psi.PsiMethod;
import java.util.List;
import java.util.Set;
import org.jetbrains.uast.UCallExpression;
import org.jetbrains.uast.UClass;
import org.jetbrains.uast.UElement;
import org.jetbrains.uast.ULambdaExpression;
import org.jetbrains.uast.UMethod;
import org.jetbrains.uast.UNamedExpression;
import org.jetbrains.uast.UParenthesizedExpression;

public final class SyncFunctionThreadDetector extends Detector implements SourceCodeScanner {
    public static final Issue ISSUE = Issue.create(
            "NativeRpcSyncMainThread",
            "Main-thread call in a synchronous NativeRPC function",
            "NativeRPC synchronous functions execute on the caller's thread, which may be a "
                    + "JavaScript or Flutter thread. Use AsyncFunction for UI work or read a "
                    + "thread-safe snapshot when a synchronous result is required.",
            Category.CORRECTNESS, 7, Severity.ERROR,
            new Implementation(SyncFunctionThreadDetector.class, Scope.JAVA_FILE_SCOPE));

    private static final String BUILDER = "com.nativerpc.dsl.ServiceDefinitionBuilder";
    private static final List<String> THREAD_ANNOTATIONS = List.of(
            "androidx.annotation.MainThread", "androidx.annotation.UiThread",
            "android.support.annotation.MainThread", "android.support.annotation.UiThread",
            "android.annotation.MainThread", "android.annotation.UiThread",
            "androidx.annotation.AnyThread", "android.support.annotation.AnyThread", "android.annotation.AnyThread");
    private static final Set<String> SYNC = Set.of("Function", "CallerFunction");

    @Override public List<String> applicableAnnotations() { return THREAD_ANNOTATIONS; }

    @Override public boolean isApplicableAnnotationUsage(AnnotationUsageType type) {
        return type == AnnotationUsageType.METHOD_CALL;
    }

    @Override public void visitAnnotationUsage(JavaContext context, UElement usage,
                                               AnnotationInfo annotation, AnnotationUsageInfo info) {
        // Include AnyThread in applicableAnnotations so Lint supplies method-level
        // overrides when it visits a class-level UiThread or MainThread annotation.
        if (annotation.getQualifiedName().endsWith(".AnyThread")
                || info.anyCloser(a -> THREAD_ANNOTATIONS.contains(a.getQualifiedName()))) return;

        for (UElement parent = usage.getUastParent(); parent != null; parent = parent.getUastParent()) {
            if (parent instanceof UMethod || parent instanceof UClass) return;
            if (!(parent instanceof ULambdaExpression)) continue;

            // A nested callback may switch threads (for example View.post).
            UElement owner = parent.getUastParent();
            while (owner instanceof UNamedExpression || owner instanceof UParenthesizedExpression) {
                owner = owner.getUastParent();
            }
            if (!(owner instanceof UCallExpression)) return;
            PsiMethod method = ((UCallExpression) owner).resolve();
            if (method == null || !SYNC.contains(method.getName())
                    || !context.getEvaluator().isMemberInClass(method, BUILDER)) return;

            context.report(ISSUE, usage, context.getNameLocation(usage),
                    method.getName() + " runs on the caller's thread. Use AsyncFunction for this main-thread call.");
            return;
        }
    }
}
