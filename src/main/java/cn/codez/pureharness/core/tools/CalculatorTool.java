package cn.codez.pureharness.core.tools;

import cn.codez.pureharness.core.Schema;
import cn.codez.pureharness.core.Tool;

import java.util.Map;

/**
 * 四则运算计算器。支持 + - * / 、括号、小数、正负号。
 * <p>
 * 实现是递归下降：expression 处理加减，term 处理乘除，factor 处理括号和数字。
 * 三层互相调用，一个表达式就能算完。这跟 JSON 解析器是同一套思路——
 * 都是"按优先级一层层往下剥"。
 * <p>
 * 为什么模型需要这个：LLM 算 365*24*3600 经常算错。给它一个计算器，
 * 它会老老实实调工具，答案就准了。
 *
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-10
 */
public final class CalculatorTool implements Tool {

    @Override
    public String name() {
        return "calculator";
    }

    @Override
    public String description() {
        return "计算一个数学表达式，支持 + - * / 和括号、小数。涉及具体数字运算时使用，不要自己心算。";
    }

    @Override
    public Map<String, Object> parameters() {
        return Schema.object()
                .string("expression", "要计算的表达式，例如 (365*24*3600)/10000", true)
                .build();
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        Object raw = arguments.get("expression");
        if (!(raw instanceof String expression) || expression.isBlank()) {
            throw new IllegalArgumentException("缺少 expression 参数");
        }
        double value = evaluate(expression);
        // 整数结果不显示 .0，看起来干净
        if (value == Math.rint(value) && Math.abs(value) < 1e15) {
            return String.valueOf((long) value);
        }
        return String.valueOf(value);
    }

    private static double evaluate(String expression) {
        Parser parser = new Parser(expression);
        double value = parser.expression();
        parser.skipSpaces();
        if (!parser.eof()) {
            throw new IllegalArgumentException("表达式有多余字符：" + expression);
        }
        return value;
    }

    /** 递归下降：expression → term → factor。 */
    private static final class Parser {

        private final String source;
        private int pos;

        Parser(String source) {
            this.source = source;
        }

        boolean eof() {
            return pos >= source.length();
        }

        void skipSpaces() {
            while (!eof() && Character.isWhitespace(source.charAt(pos))) {
                pos++;
            }
        }

        /** 加减：最低优先级，最后算。 */
        double expression() {
            double value = term();
            while (true) {
                skipSpaces();
                if (eof()) {
                    return value;
                }
                char c = source.charAt(pos);
                if (c == '+') {
                    pos++;
                    value += term();
                } else if (c == '-') {
                    pos++;
                    value -= term();
                } else {
                    return value;
                }
            }
        }

        /** 乘除：比加减高一级。 */
        double term() {
            double value = factor();
            while (true) {
                skipSpaces();
                if (eof()) {
                    return value;
                }
                char c = source.charAt(pos);
                if (c == '*') {
                    pos++;
                    value *= factor();
                } else if (c == '/') {
                    pos++;
                    double divisor = factor();
                    if (divisor == 0) {
                        throw new IllegalArgumentException("除数为 0");
                    }
                    value /= divisor;
                } else {
                    return value;
                }
            }
        }

        /** 括号、正负号、数字：最高优先级。 */
        double factor() {
            skipSpaces();
            if (eof()) {
                throw new IllegalArgumentException("表达式意外结束");
            }
            char c = source.charAt(pos);

            if (c == '(') {
                pos++;
                double value = expression();
                skipSpaces();
                if (eof() || source.charAt(pos) != ')') {
                    throw new IllegalArgumentException("缺少右括号");
                }
                pos++;
                return value;
            }
            if (c == '-') {
                pos++;
                return -factor();
            }
            if (c == '+') {
                pos++;
                return factor();
            }

            int start = pos;
            while (!eof() && (Character.isDigit(source.charAt(pos)) || source.charAt(pos) == '.')) {
                pos++;
            }
            if (start == pos) {
                throw new IllegalArgumentException("不认识的字符：'" + c + "'");
            }
            return Double.parseDouble(source.substring(start, pos));
        }
    }
}
