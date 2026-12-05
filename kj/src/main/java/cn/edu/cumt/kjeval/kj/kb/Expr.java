package cn.edu.cumt.kjeval.kj.kb;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 规则条件表达式。语法（递归下降解析）：
 * <pre>
 *   expr    := or
 *   or      := and ("or" and)*
 *   and     := not ("and" not)*
 *   not     := "not" not | cmp
 *   cmp     := sum (("&gt;=" | "&gt;" | "&lt;=" | "&lt;" | "==" | "!=") sum)?
 *   sum     := prod (("+" | "-") prod)*
 *   prod    := unary (("*" | "/") unary)*
 *   unary   := "-" unary | atom
 *   atom    := 数字 | 时长(如 60s、5m、2h，按秒计) | "(" expr ")" | 角色 "." 特征 ["(" 参数 {"," 参数} ")"]
 * </pre>
 * 例：{@code corner.slope(5m) >= 0.1 and shearer.avg(5m) >= 0.5}。
 * 布尔值按 1/0 参与运算；数据不足时特征为 NaN，任何与 NaN 的比较都为假。
 */
public final class Expr {
    /** 特征求值接口：按角色、特征名与参数求值。 */
    public interface Env {
        double feature(String role, String name, double[] args);
    }

    /** 表达式语法树节点。 */
    public sealed interface Node permits Num, Feature, Unary, Binary {
        double eval(Env env);
    }

    /** 常量。 */
    public record Num(double v) implements Node {
        @Override
        public double eval(Env env) {
            return v;
        }

        @Override
        public String toString() {
            return Math.abs(v - Math.rint(v)) < 1e-9 ? String.valueOf((long) Math.rint(v)) : String.valueOf(v);
        }
    }

    /** 特征引用，例如 corner.avg(60)；参数可以是表达式，如 self.timeTo(self.alarmTh, 300)。 */
    public record Feature(String role, String name, List<Node> args) implements Node {
        @Override
        public double eval(Env env) {
            double[] a = new double[args.size()];
            for (int i = 0; i < a.length; i++) {
                a[i] = args.get(i).eval(env);
            }
            return env.feature(role, name, a);
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder(role + "." + name);
            if (!args.isEmpty()) {
                sb.append('(');
                for (int i = 0; i < args.size(); i++) {
                    sb.append(i > 0 ? "," : "").append(args.get(i));
                }
                sb.append(')');
            }
            return sb.toString();
        }
    }

    /** 一元运算：取负、逻辑非。 */
    public record Unary(String op, Node a) implements Node {
        @Override
        public double eval(Env env) {
            double x = a.eval(env);
            return op.equals("not") ? (truth(x) ? 0 : 1) : -x;
        }

        @Override
        public String toString() {
            return op.equals("not") ? "not " + a : "-" + a;
        }
    }

    /** 二元运算。 */
    public record Binary(String op, Node a, Node b) implements Node {
        @Override
        public double eval(Env env) {
            if (op.equals("and")) {
                return truth(a.eval(env)) && truth(b.eval(env)) ? 1 : 0;
            }
            if (op.equals("or")) {
                return truth(a.eval(env)) || truth(b.eval(env)) ? 1 : 0;
            }
            double x = a.eval(env);
            double y = b.eval(env);
            return switch (op) {
                case "+" -> x + y;
                case "-" -> x - y;
                case "*" -> x * y;
                case "/" -> x / y;
                case ">=" -> x >= y ? 1 : 0;
                case ">" -> x > y ? 1 : 0;
                case "<=" -> x <= y ? 1 : 0;
                case "<" -> x < y ? 1 : 0;
                case "==" -> x == y ? 1 : 0;
                case "!=" -> !Double.isNaN(x) && !Double.isNaN(y) && x != y ? 1 : 0;
                default -> throw new IllegalStateException(op);
            };
        }

        @Override
        public String toString() {
            return "(" + a + " " + op + " " + b + ")";
        }
    }

    /** NaN 与 0 为假，其余为真。 */
    public static boolean truth(double v) {
        return !Double.isNaN(v) && v != 0;
    }

    private final String src;
    private final List<String> tokens;
    private int pos;

    private Expr(String src) {
        this.src = src;
        this.tokens = tokenize(src);
    }

    /** 解析表达式；语法错误时抛出 IllegalArgumentException 并指明位置。 */
    public static Node parse(String src) {
        Expr p = new Expr(src);
        Node n = p.or();
        if (p.pos < p.tokens.size()) {
            throw p.error("多余的内容“" + p.tokens.get(p.pos) + "”");
        }
        return n;
    }

    /** 收集表达式中引用的角色名。 */
    public static void roles(Node n, Set<String> out) {
        switch (n) {
            case Feature f -> {
                out.add(f.role());
                f.args().forEach(x -> roles(x, out));
            }
            case Unary u -> roles(u.a(), out);
            case Binary b -> {
                roles(b.a(), out);
                roles(b.b(), out);
            }
            default -> {
            }
        }
    }

    private static List<String> tokenize(String s) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (Character.isDigit(c) || (c == '.' && i + 1 < s.length() && Character.isDigit(s.charAt(i + 1)))) {
                int j = i;
                while (j < s.length() && (Character.isDigit(s.charAt(j)) || s.charAt(j) == '.')) {
                    j++;
                }
                while (j < s.length() && Character.isLetter(s.charAt(j))) {
                    j++;
                }
                out.add(s.substring(i, j));
                i = j;
            } else if (Character.isLetter(c) || c == '_') {
                int j = i;
                while (j < s.length() && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '_')) {
                    j++;
                }
                out.add(s.substring(i, j));
                i = j;
            } else if ((c == '>' || c == '<' || c == '=' || c == '!') && i + 1 < s.length() && s.charAt(i + 1) == '=') {
                out.add(s.substring(i, i + 2));
                i += 2;
            } else if ("><+-*/().,".indexOf(c) >= 0) {
                out.add(String.valueOf(c));
                i++;
            } else {
                throw new IllegalArgumentException("表达式“" + s + "”中有无法识别的字符“" + c + "”");
            }
        }
        return out;
    }

    private String peek() {
        return pos < tokens.size() ? tokens.get(pos) : "";
    }

    private boolean accept(String t) {
        if (peek().equals(t)) {
            pos++;
            return true;
        }
        return false;
    }

    private void expect(String t) {
        if (!accept(t)) {
            throw error("此处应为“" + t + "”");
        }
    }

    private IllegalArgumentException error(String why) {
        return new IllegalArgumentException("表达式“" + src + "”第 " + (pos + 1) + " 个记号处：" + why);
    }

    private Node or() {
        Node n = and();
        while (accept("or")) {
            n = new Binary("or", n, and());
        }
        return n;
    }

    private Node and() {
        Node n = not();
        while (accept("and")) {
            n = new Binary("and", n, not());
        }
        return n;
    }

    private Node not() {
        if (accept("not")) {
            return new Unary("not", not());
        }
        return cmp();
    }

    private Node cmp() {
        Node n = sum();
        for (String op : List.of(">=", "<=", "==", "!=", ">", "<")) {
            if (accept(op)) {
                return new Binary(op, n, sum());
            }
        }
        return n;
    }

    private Node sum() {
        Node n = prod();
        while (true) {
            if (accept("+")) {
                n = new Binary("+", n, prod());
            } else if (accept("-")) {
                n = new Binary("-", n, prod());
            } else {
                return n;
            }
        }
    }

    private Node prod() {
        Node n = unary();
        while (true) {
            if (accept("*")) {
                n = new Binary("*", n, unary());
            } else if (accept("/")) {
                n = new Binary("/", n, unary());
            } else {
                return n;
            }
        }
    }

    private Node unary() {
        if (accept("-")) {
            return new Unary("-", unary());
        }
        return atom();
    }

    private Node atom() {
        String t = peek();
        if (t.isEmpty()) {
            throw error("表达式不完整");
        }
        if (accept("(")) {
            Node n = or();
            expect(")");
            return n;
        }
        if (Character.isDigit(t.charAt(0)) || t.charAt(0) == '.') {
            pos++;
            return new Num(number(t));
        }
        if (Character.isLetter(t.charAt(0)) || t.charAt(0) == '_') {
            pos++;
            if (t.equals("true")) {
                return new Num(1);
            }
            if (t.equals("false")) {
                return new Num(0);
            }
            expect(".");
            String name = peek();
            if (name.isEmpty() || !Character.isLetter(name.charAt(0))) {
                throw error("“" + t + ".”后应为特征名");
            }
            pos++;
            List<Node> args = new ArrayList<>();
            if (accept("(")) {
                if (!accept(")")) {
                    do {
                        args.add(sum());
                    } while (accept(","));
                    expect(")");
                }
            }
            return new Feature(t, name, List.copyOf(args));
        }
        throw error("意外的“" + t + "”");
    }

    /** 数字或时长：60s、5m、2h、1d 换算为秒，其余按数值。 */
    static double number(String t) {
        String unit = t.replaceAll("^[0-9.]+", "");
        double v = Double.parseDouble(t.substring(0, t.length() - unit.length()));
        return switch (unit) {
            case "" -> v;
            case "s" -> v;
            case "m" -> v * 60;
            case "h" -> v * 3600;
            case "d" -> v * 86400;
            default -> throw new IllegalArgumentException("无法识别的单位“" + unit + "”（可用 s/m/h/d）");
        };
    }
}
