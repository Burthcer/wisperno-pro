package androidx.test.platform.app;
import android.app.Instrumentation;
import android.os.Bundle;
public final class InstrumentationRegistry {
    private static Instrumentation instrumentation;
    private static Bundle args = new Bundle();
    public static void registerInstance(Instrumentation i, Bundle a) { instrumentation = i; args = a; }
    public static Instrumentation getInstrumentation() { return instrumentation; }
    public static Bundle getArguments() { return args; }
}
