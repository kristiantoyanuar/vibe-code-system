package dev.superengineer.platform;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A condition on a process fork, such as {@code decision = "rejected"} or {@code amount > limit and urgent = false}.
 *
 * <p>This is deliberately very small. It compares named values and joins comparisons with and, or, not and
 * brackets. It has no function calls, arithmetic or loops and never hands the text to Java or another language,
 * because whoever can save a process writes this text. Keep it that way.
 *
 * <pre>
 * or         = and { "or" and }
 * and        = not { "and" not }
 * not        = [ "not" ] ( "(" or ")" | comparison )
 * comparison = name ( "=" | "!=" | "&lt;" | "&lt;=" | "&gt;" | "&gt;=" ) ( name | number | "text" | true | false )
 * </pre>
 */
final class Condition {

    enum Type { NUMBER, TEXT, BOOLEAN }

    /** Why a condition was refused, or could not be answered. */
    static final class Refused extends IllegalArgumentException {
        Refused(String message) {
            super(message);
        }
    }

    private static final int MAX_LENGTH = 1_000;
    private static final int MAX_BRACKETS = 20;
    private static final Set<String> WORDS = Set.of("and", "or", "not", "true", "false");

    // A text value has no escapes: it cannot contain a quote or a backslash.
    private static final Pattern TOKEN = Pattern.compile(
            "\\s*(?:(?<name>[A-Za-z][A-Za-z0-9_]*)"
                    + "|(?<number>-?[0-9]+(?:\\.[0-9]+)?)(?![A-Za-z0-9_.])"
                    + "|(?<text>\"[^\"\\\\]*\")"
                    + "|(?<symbol>!=|<=|>=|=|<|>|\\(|\\)))");

    private record Token(String kind, String text, int position) {}

    private final String source;
    private final Map<String, Type> used;
    private final Predicate<Map<String, Object>> question;

    private Condition(String source, Map<String, Type> used, Predicate<Map<String, Object>> question) {
        this.source = source;
        this.used = used;
        this.question = question;
    }

    /** Reads the text, checking every name and type against the values the process declares. */
    static Condition parse(String source, Map<String, Type> declared) {
        if (source == null || source.isBlank()) {
            throw new Refused("the condition is empty");
        }
        if (source.length() > MAX_LENGTH) {
            throw new Refused("the condition is longer than " + MAX_LENGTH + " characters");
        }
        Parser parser = new Parser(tokens(source), declared);
        Predicate<Map<String, Object>> question = parser.or();
        if (parser.next() != null) {
            throw parser.refused("expected 'and', 'or' or the end");
        }
        return new Condition(source, parser.used, question);
    }

    /** Yes or no. Every value the condition names must be given, even if the answer would not need it. */
    boolean test(Map<String, ?> values) {
        Map<String, Object> checked = new LinkedHashMap<>();
        used.forEach((name, type) -> checked.put(name, value(name, type, values.get(name))));
        return question.test(checked);
    }

    @Override
    public String toString() {
        return source;
    }

    private static Object value(String name, Type type, Object given) {
        if (given == null) {
            throw new Refused("there is no value for '" + name + "'");
        }
        Object value = switch (type) {
            case TEXT -> given instanceof String text ? text : null;
            case BOOLEAN -> given instanceof Boolean flag ? flag : null;
            // No float or double: money must be exact.
            case NUMBER -> switch (given) {
                case BigDecimal number -> number;
                case BigInteger number -> new BigDecimal(number);
                case Long number -> BigDecimal.valueOf(number);
                case Integer number -> BigDecimal.valueOf(number);
                default -> null;
            };
        };
        if (value == null) {
            throw new Refused("'" + name + "' should be " + type.name().toLowerCase() + " but is "
                    + given.getClass().getSimpleName());
        }
        return value;
    }

    private static List<Token> tokens(String source) {
        List<Token> tokens = new ArrayList<>();
        Matcher matcher = TOKEN.matcher(source);
        int end = source.stripTrailing().length();
        int position = 0;
        while (position < end) {
            if (!matcher.region(position, end).lookingAt()) {
                int bad = position;
                while (Character.isWhitespace(source.charAt(bad))) {
                    bad++;
                }
                throw new Refused("cannot read '" + source.substring(bad, Math.min(end, bad + 10))
                        + "' at position " + (bad + 1));
            }
            for (String kind : List.of("name", "number", "text", "symbol")) {
                String text = matcher.group(kind);
                if (text != null) {
                    String actual = kind.equals("name") && WORDS.contains(text) ? "word" : kind;
                    tokens.add(new Token(actual, text, matcher.start(kind) + 1));
                }
            }
            position = matcher.end();
        }
        return tokens;
    }

    private static final class Parser {
        private final List<Token> tokens;
        private final Map<String, Type> declared;
        private final Map<String, Type> used = new LinkedHashMap<>();
        private int index;
        private int brackets;

        Parser(List<Token> tokens, Map<String, Type> declared) {
            this.tokens = tokens;
            this.declared = declared;
        }

        Token next() {
            return index < tokens.size() ? tokens.get(index) : null;
        }

        private boolean take(String text) {
            Token token = next();
            if (token != null && !token.kind().equals("text") && token.text().equals(text)) {
                index++;
                return true;
            }
            return false;
        }

        Refused refused(String expected) {
            Token token = next();
            return new Refused(token == null ? expected + " but the condition ended"
                    : expected + " but found '" + token.text() + "' at position " + token.position());
        }

        Predicate<Map<String, Object>> or() {
            List<Predicate<Map<String, Object>>> parts = new ArrayList<>(List.of(and()));
            while (take("or")) {
                parts.add(and());
            }
            // A list, not a chain of lambdas, so a long condition cannot overflow the stack.
            return values -> parts.stream().anyMatch(part -> part.test(values));
        }

        private Predicate<Map<String, Object>> and() {
            List<Predicate<Map<String, Object>>> parts = new ArrayList<>(List.of(not()));
            while (take("and")) {
                parts.add(not());
            }
            return values -> parts.stream().allMatch(part -> part.test(values));
        }

        private Predicate<Map<String, Object>> not() {
            boolean negated = take("not");
            Predicate<Map<String, Object>> inner;
            if (take("(")) {
                if (++brackets > MAX_BRACKETS) {
                    throw new Refused("more than " + MAX_BRACKETS + " brackets inside each other");
                }
                inner = or();
                if (!take(")")) {
                    throw refused("expected ')'");
                }
                brackets--;
            } else {
                inner = comparison();
            }
            return negated ? inner.negate() : inner;
        }

        private Predicate<Map<String, Object>> comparison() {
            Token left = next();
            if (left == null || !left.kind().equals("name")) {
                throw refused("expected the name of a value");
            }
            index++;
            Type type = type(left);

            Token operator = next();
            if (operator == null || !List.of("=", "!=", "<", "<=", ">", ">=").contains(operator.text())
                    || !operator.kind().equals("symbol")) {
                throw refused("expected =, !=, <, <=, > or >= after '" + left.text() + "'");
            }
            index++;
            String symbol = operator.text();
            if (type != Type.NUMBER && !symbol.equals("=") && !symbol.equals("!=")) {
                throw new Refused("'" + symbol + "' only compares numbers, and '" + left.text() + "' is "
                        + type.name().toLowerCase());
            }

            Function<Map<String, Object>, Object> right = right(type, left.text());
            String name = left.text();
            return values -> {
                Object a = values.get(name);
                Object b = right.apply(values);
                // compareTo, so that 5 and 5.00 are equal.
                int order = type == Type.NUMBER ? ((BigDecimal) a).compareTo((BigDecimal) b) : a.equals(b) ? 0 : 1;
                return switch (symbol) {
                    case "=" -> order == 0;
                    case "!=" -> order != 0;
                    case "<" -> order < 0;
                    case "<=" -> order <= 0;
                    case ">" -> order > 0;
                    default -> order >= 0;
                };
            };
        }

        private Function<Map<String, Object>, Object> right(Type expected, String leftName) {
            Token token = next();
            if (token != null && token.text().equals("=")) {
                throw new Refused("use a single = to compare, not ==, at position " + token.position());
            }
            if (token == null || token.kind().equals("symbol")
                    || token.kind().equals("word") && !token.text().equals("true") && !token.text().equals("false")) {
                throw refused("expected a value to compare '" + leftName + "' with");
            }
            index++;
            Type actual = switch (token.kind()) {
                case "name" -> type(token);
                case "number" -> Type.NUMBER;
                case "text" -> Type.TEXT;
                default -> Type.BOOLEAN;
            };
            if (actual != expected) {
                throw new Refused("'" + leftName + "' is " + expected.name().toLowerCase() + " and cannot be compared with "
                        + token.text() + ", which is " + actual.name().toLowerCase());
            }
            if (token.kind().equals("name")) {
                return values -> values.get(token.text());
            }
            Object fixed = switch (actual) {
                case NUMBER -> new BigDecimal(token.text());
                case TEXT -> token.text().substring(1, token.text().length() - 1);
                case BOOLEAN -> Boolean.valueOf(token.text());
            };
            return values -> fixed;
        }

        private Type type(Token name) {
            Type type = declared.get(name.text());
            if (type == null) {
                throw new Refused("unknown value '" + name.text() + "' at position " + name.position()
                        + "; the values are " + declared.keySet().stream().sorted().toList());
            }
            used.put(name.text(), type);
            return type;
        }
    }
}
