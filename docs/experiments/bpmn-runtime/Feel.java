import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.kie.dmn.feel.FEEL;
import org.kie.dmn.feel.lang.CompilerContext;
import org.kie.dmn.feel.lang.types.BuiltInType;
import org.kie.dmn.api.feel.runtime.events.FEELEvent;
import org.kie.dmn.api.feel.runtime.events.FEELEventListener;

public class Feel {
    static final List<String> events = new ArrayList<>();
    static final FEELEventListener listener = e -> events.add(e.getSeverity() + ": " + e.getMessage().split("\n")[0]);

    static void run(String title, String expression, Map<String, Object> vars) {
        events.clear();
        FEEL feel = FEEL.newInstance(Feel.class.getClassLoader(), List.of());
        feel.addListener(listener);
        ExecutorService pool = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r); t.setDaemon(true); return t; });
        long start = System.nanoTime();
        String result;
        try {
            Object value = pool.submit(() -> feel.evaluate(expression, vars)).get(10, TimeUnit.SECONDS);
            result = value + (value == null ? "" : " (" + value.getClass().getSimpleName() + ")");
        } catch (TimeoutException e) {
            result = "STILL RUNNING after 10 s";
        } catch (Throwable e) {
            result = "threw " + (e.getCause() == null ? e : e.getCause()).getClass().getSimpleName();
        }
        System.out.println(title + "\n    " + expression + "  ->  " + result + "  " + (System.nanoTime() - start) / 1_000_000 + " ms"
                + (events.isEmpty() ? "" : "\n    reported: " + events.get(0)));
        pool.shutdownNow();
    }

    static void check(String expression) {
        events.clear();
        FEEL feel = FEEL.newInstance(Feel.class.getClassLoader(), List.of());
        feel.addListener(listener);
        CompilerContext ctx = feel.newCompilerContext();
        ctx.addInputVariableType("amount", BuiltInType.NUMBER);
        ctx.addInputVariableType("limit", BuiltInType.NUMBER);
        ctx.addInputVariableType("decision", BuiltInType.STRING);
        ctx.getListeners().add(listener);
        try {
            feel.compile(expression, ctx);
        } catch (Throwable e) {
            events.add("threw " + e.getClass().getSimpleName());
        }
        System.out.println("  at save: " + expression + "  ->  " + (events.isEmpty() ? "accepted, nothing reported" : events.get(0)));
    }

    public static void main(String[] args) {
        Map<String, Object> v = new HashMap<>(Map.of("amount", 900L, "limit", 500L, "decision", "approved"));
        System.out.println("== normal conditions");
        run("above limit", "amount > limit", v);
        run("rejected?", "decision = \"rejected\"", v);
        run("exact money", "a + b = c", Map.of("a", new BigDecimal("0.10"), "b", new BigDecimal("0.20"), "c", new BigDecimal("0.30")));
        run("large money", "amount > limit", Map.of("amount", new BigDecimal("500000000.01"), "limit", new BigDecimal("500000000.00")));
        System.out.println("== mistakes");
        run("typo", "amout > limit", v);
        run("Java style ==", "decision == \"rejected\"", v);
        run("not a yes/no", "amount + 1", v);
        check("amount > limit");
        check("amout > limit");
        check("amount > ");
        check("decision > 5");
        check("amount + 1");
        System.out.println("== hostile");
        run("call Java by name", "System.getProperty(\"user.name\")", v);
        run("external Java function", "(function(a) external { java: { class: \"java.lang.System\", method signature: \"getProperty(java.lang.String)\" } })(\"user.name\")", v);
        run("external Java, run a method with no result", "(function(a) external { java: { class: \"java.lang.System\", method signature: \"setProperty(java.lang.String, java.lang.String)\" } })(\"hacked\", \"yes\")", v);
        System.out.println("    afterwards, Java property 'hacked' = " + System.getProperty("hacked"));
        run("external Java, change a setting", "(function(a) external { java: { class: \"java.lang.System\", method signature: \"clearProperty(java.lang.String)\" } })(\"user.language\")", v);
        System.out.println("    afterwards, Java property 'user.language' = " + System.getProperty("user.language"));
        run("very long loop", "count(for i in 1..2000000000 return i) > 0", v);
        check("(function(a) external { java: { class: \"java.lang.System\", method signature: \"getProperty(java.lang.String)\" } })(\"user.name\") != null");
    }
}
