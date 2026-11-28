package org.jgroups.compatibility.internal.logging;

import org.testng.IConfigurationListener;
import org.testng.ITestListener;
import org.testng.ITestResult;

/**
 * Names the test class running for {@link TestNameLookup}, from its first {@code @BeforeClass} on.
 */
public final class TestNameListener implements ITestListener, IConfigurationListener {

    @Override
    public void beforeConfiguration(ITestResult tr) {
        TestNameLookup.set(tr.getTestClass().getName());
    }

    @Override
    public void onTestStart(ITestResult result) {
        TestNameLookup.set(result.getTestClass().getName());
    }
}
