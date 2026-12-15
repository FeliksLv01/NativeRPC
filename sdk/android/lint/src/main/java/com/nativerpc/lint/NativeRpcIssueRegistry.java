package com.nativerpc.lint;

import com.android.tools.lint.client.api.IssueRegistry;
import com.android.tools.lint.client.api.Vendor;
import com.android.tools.lint.detector.api.ApiKt;
import com.android.tools.lint.detector.api.Issue;
import java.util.List;

public final class NativeRpcIssueRegistry extends IssueRegistry {
    @Override public int getApi() { return ApiKt.CURRENT_API; }
    @Override public int getMinApi() { return 16; }

    @Override public List<Issue> getIssues() {
        return List.of(SyncFunctionThreadDetector.ISSUE);
    }

    @Override public Vendor getVendor() {
        return new Vendor("NativeRPC", "com.nativerpc", "https://github.com/FeliksLv01/NativeRPC/issues");
    }
}
