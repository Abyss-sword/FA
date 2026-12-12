import java.io.PrintWriter;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import org.junit.platform.launcher.listeners.TestExecutionSummary;

/** 运行 e2e 包下全部真实端到端测试，打印 JUnit 摘要；失败时退出码非 0。 */
public final class E2ERunner {

    public static void main(String[] args) {
        LauncherDiscoveryRequestBuilder builder = LauncherDiscoveryRequestBuilder.request();
        if (args == null || args.length == 0) {
            builder.selectors(DiscoverySelectors.selectPackage("e2e"));
        } else {
            // 3.4-C：允许只运行指定测试类，便于浏览器/账号/设备分段取证。
            for (String className : args) {
                builder.selectors(DiscoverySelectors.selectClass(className.trim()));
            }
        }
        LauncherDiscoveryRequest request = builder.build();
        SummaryGeneratingListener listener = new SummaryGeneratingListener();
        Launcher launcher = LauncherFactory.create();
        launcher.execute(request, listener);
        TestExecutionSummary summary = listener.getSummary();
        PrintWriter out = new PrintWriter(System.out, true);
        summary.printTo(out);
        summary.printFailuresTo(out);
        System.out.println("E2E_RESULT testsFound=" + summary.getTestsFoundCount()
                + " started=" + summary.getTestsStartedCount()
                + " succeeded=" + summary.getTestsSucceededCount()
                + " failed=" + summary.getTestsFailedCount()
                + " skipped=" + summary.getTestsSkippedCount());
        int exitCode = summary.getTotalFailureCount() == 0 && summary.getTestsSucceededCount() > 0 ? 0 : 1;
        System.out.println("E2E_EXIT totalFailures=" + summary.getTotalFailureCount()
                + " exitCode=" + exitCode);
        System.exit(exitCode);
    }
}
