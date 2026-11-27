package dev.superengineer.platform;

import dev.superengineer.platform.Condition.Type;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Self-checking test of Condition. The project has no test library yet, so this is a plain program:
 *
 * <pre>
 * mvn -q test-compile
 * java -cp target/classes:target/test-classes dev.superengineer.platform.ConditionCheck [condition ...]
 * </pre>
 *
 * With arguments it only says what the reader makes of each one.
 */
final class ConditionCheck {

    private static final Map<String, Type> DECLARED = Map.of(
            "amount", Type.NUMBER, "limit", Type.NUMBER, "decision", Type.TEXT, "secondNeeded", Type.BOOLEAN);

    private static final Map<String, Object> VALUES = Map.of(
            "amount", 800_000_000L, "limit", new BigDecimal("500000000.00"), "decision", "approved", "secondNeeded", true);

    private static int checked;
    private static int failed;

    public static void main(String[] args) {
        if (args.length > 0) {
            for (String text : args) {
                try {
                    System.out.println(text + "  ->  " + (Condition.parse(text, DECLARED).test(VALUES) ? "yes" : "no"));
                } catch (Condition.Refused refused) {
                    System.out.println(text + "  ->  REFUSED: " + refused.getMessage());
                }
            }
            return;
        }

        yes("secondNeeded = true");
        yes("secondNeeded != false");
        yes("decision = \"approved\"");
        no("decision = \"rejected\"");
        no("decision = \"Approved\"");
        yes("amount > limit");
        no("amount <= limit");
        yes("amount >= 800000000");
        yes("amount = 800000000.00");
        yes("amount > -1");
        // Every operator just below, at and just above the value.
        String[] operators = {"=", "!=", "<", "<=", ">", ">="};
        boolean[][] expected = {{false, true, false}, {true, false, true}, {true, false, false},
                {true, true, false}, {false, false, true}, {false, true, true}};
        for (int op = 0; op < operators.length; op++) {
            for (int side = 0; side < 3; side++) {
                answer("amount " + operators[op] + " 100", Map.of("amount", 99L + side), expected[op][side]);
            }
        }
        yes("  amount>limit  ");
        yes("amount > limit and decision = \"approved\"");
        no("amount > limit and decision = \"rejected\"");
        yes("amount < limit or secondNeeded = true");
        no("not secondNeeded = true");
        yes("not (decision = \"rejected\" or amount < 100)");
        // and binds tighter than or
        yes("secondNeeded = true or amount < 1 and decision = \"rejected\"");
        no("(secondNeeded = true or amount < 1) and decision = \"rejected\"");
        yes("decision != \"and ( or ) = true\"");

        // Money is exact, also where a double would not be.
        answer("amount > limit", Map.of("amount", new BigDecimal("500000000.01"), "limit", new BigDecimal("500000000.00")), true);
        answer("amount > limit", Map.of("amount", new BigDecimal("500000000.00"), "limit", 500_000_000L), false);
        answer("amount > 9007199254740992", Map.of("amount", new BigDecimal("9007199254740993")), true);

        // Mistakes a person or an AI is likely to make.
        refused("amout > limit");
        refused("amount == limit");
        refused("decision == \"x\"");
        refused("amount > ");
        refused("amount limit");
        refused("amount > limit and");
        refused("(amount > limit");
        refused("amount > limit)");
        refused("secondNeeded");
        refused("true = secondNeeded");
        refused("500 < amount");
        refused("decision > 5");
        refused("decision > \"a\"");
        refused("amount = \"800000000\"");
        refused("secondNeeded = \"true\"");
        refused("secondNeeded < true");
        refused("decision = 'rejected'");
        refused("decision = \"rejected");
        refused("decision = approved");
        refused("amount > limit && secondNeeded = true");
        refused("amount > limit AND secondNeeded = true");
        refused("amount > 500,000,000");
        refused("amount > 500_000_000");
        refused("amount > 5e8");
        refused("amount > limit + 1");
        refused("amount * 2 > limit");
        refused("not not secondNeeded = true");
        refused("amount > limit secondNeeded = true");
        refused("");
        refused("   ");
        refused(null);

        // Attempts to run or reach something else.
        refused("System.getProperty(\"user.name\") != \"\"");
        refused("amount.getClass() = 1");
        refused("exit(0) = 1");
        refused("decision = \"a\"; System.exit(0)");
        refused("(function(a) external { java: {} })(\"x\") = \"y\"");
        refused("count(for i in 1..2000000000 return i) > 0");
        refused("amount = ${limit}");
        refused("#{amount} > 1");
        refused("T(java.lang.Runtime).getRuntime() = 1");
        refused("amount = new java.util.Date()");
        refused("decision = \"a\\\"b\"");

        // Size limits.
        refused("(".repeat(21) + "amount > 1" + ")".repeat(21));
        yes("(".repeat(20) + "amount > 1" + ")".repeat(20));
        refused("amount > 1 or ".repeat(100) + "amount > 1");
        yes("amount>1 or ".repeat(80) + "amount>1");

        // Values the application did not supply, or supplied wrongly, are an error and never just "no".
        cannotAnswer("amount > limit", Map.of("amount", 1L));
        cannotAnswer("secondNeeded = true or amount > 1", Map.of("secondNeeded", true));
        cannotAnswer("amount > 1", Map.of("amount", "5"));
        cannotAnswer("amount > 1", Map.of("amount", 5.0));
        cannotAnswer("secondNeeded = true", Map.of("secondNeeded", "true"));
        Map<String, Object> withNull = new HashMap<>();
        withNull.put("decision", null);
        cannotAnswer("decision = \"x\"", withNull);

        random();

        System.out.println(checked + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    /** Junk made of the reader's own pieces must be answered or refused, never crash it. */
    private static void random() {
        List<String> pieces = List.of("amount", "limit", "decision", "secondNeeded", "x", "and", "or", "not", "true",
                "false", "=", "!=", "<", ">=", "(", ")", "5", "-1.5", "\"a\"", "\"", "\\", ".", "!", " ", "é", "\n", "\0");
        Random random = new Random(1);
        int accepted = 0;
        for (int n = 0; n < 300_000; n++) {
            StringBuilder text = new StringBuilder();
            for (int length = 1 + random.nextInt(12); length > 0; length--) {
                text.append(pieces.get(random.nextInt(pieces.size()))).append(random.nextBoolean() ? " " : "");
            }
            try {
                Condition.parse(text.toString(), DECLARED).test(VALUES);
                accepted++;
            } catch (Condition.Refused refused) {
                // expected for almost all of them
            } catch (Throwable other) {
                check(false, "crashed on [" + text + "]: " + other);
                return;
            }
        }
        check(accepted > 0, "none of the random texts was accepted, so the test proves little");
        System.out.println("random texts: 300000 tried, " + accepted + " were valid conditions, no crash");
    }

    private static void yes(String text) {
        answer(text, VALUES, true);
    }

    private static void no(String text) {
        answer(text, VALUES, false);
    }

    private static void answer(String text, Map<String, Object> values, boolean expected) {
        try {
            check(Condition.parse(text, DECLARED).test(values) == expected, "expected " + expected + " from: " + text);
        } catch (RuntimeException e) {
            check(false, text + " threw " + e.getMessage());
        }
    }

    private static void refused(String text) {
        try {
            Condition.parse(text, DECLARED);
            check(false, "should be refused: " + text);
        } catch (Condition.Refused refused) {
            check(true, "");
        } catch (Throwable other) {
            check(false, text + " crashed: " + other);
        }
    }

    private static void cannotAnswer(String text, Map<String, Object> values) {
        Condition condition = Condition.parse(text, DECLARED);
        try {
            condition.test(values);
            check(false, "should not answer: " + text + " with " + values);
        } catch (Condition.Refused refused) {
            check(true, "");
        }
    }

    private static void check(boolean ok, String message) {
        checked++;
        if (!ok) {
            failed++;
            System.out.println("FAILED " + message);
        }
    }
}
