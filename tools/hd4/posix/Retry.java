import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.runner.JUnitCore;
import org.junit.runner.Request;
import org.junit.runner.Result;
import org.junit.runner.notification.Failure;

public final class Retry {
    public static void main(String[] args) throws Exception {
        int count = 0, errors = 0;
        for (String spec : Files.readAllLines(Path.of("/tests"))) {
            String[] test = spec.split("#");
            Result result = new JUnitCore().run(Request.method(Class.forName(test[0]), test[1]));
            if (result.getRunCount() != 1 || !result.wasSuccessful() || result.getIgnoreCount() != 0 ||
                result.getAssumptionFailureCount() != 0) {
                errors++;
                for (Failure f : result.getFailures()) {
                    System.out.println("FAILED " + spec + " " + f.getException());
                }
            } else {
                System.out.println("PASSED " + spec);
            }
            count++;
        }
        System.out.println("JUNIT_TOTAL " + count + " FAILED " + errors);
        if (errors > 0 || count == 0) System.exit(1);
    }
}
