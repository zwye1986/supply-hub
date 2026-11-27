package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import com.alibaba.qlexpress4.Express4Runner;
import com.alibaba.qlexpress4.aparser.InterpolationMode;
import com.alibaba.qlexpress4.aparser.QLParser;
import com.alibaba.qlexpress4.aparser.QLexer;
import com.alibaba.qlexpress4.aparser.Token;
import com.alibaba.qlexpress4.utils.QLStringUtils;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 对锁定版本的 QLExpress 解析树正向授权，所有分支（包括不可达分支）都须通过。
 * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md §3.5。
 */
final class PricingExpressionCompiler {
    static final String DIVIDE_MONEY = "divideMoney";
    /** 文本查找的唯一注册函数名，叶子编译与运行器共同引用。 */
    static final String CONTAINS_TEXT = "containsText";
    private static final Set<String> BINARY = Set.of("+", "-", "*", "==", "!=", ">", ">=", "<", "<=", "&&", "||");
    private static final Set<String> UNARY = Set.of("-", "!");
    private static final Pattern DECIMAL = Pattern.compile("(?:(?:0|[1-9][0-9]*)(?:\\.[0-9]*)?|\\.[0-9]+)");
    private static final Pattern TRUE_LITERAL = Pattern.compile("\\(*true\\)*");

    /** 记录静态成本依赖，避免用实际求值去探测成本是否缺失。 */
    record Expression(String script, boolean usesSupplyPrice, boolean unconditional) {
    }

    private final Set<String> variables;
    /** 第一实参只能是这里声明的原始文本因子，不能使用任意表达式替代。 */
    private final Set<String> textVariables;
    private final Set<String> references = new HashSet<>();
    /** 4.1.4 将单变量分组误判为类型转换时，记录其位置以保留原始 AST 深度。 */
    private final Set<Integer> groupedVariables = new HashSet<>();

    /** 编译时每条表达式拥有独立引用集合，不跨规则复用。 */
    private PricingExpressionCompiler(Set<String> facts, Set<String> params, Set<String> textVariables) {
        variables = new HashSet<>(facts);
        variables.addAll(params);
        this.textVariables = textVariables;
    }

    /** 草稿校验与已发布版本装载共用相同的 AST 检查，通过后仅预编译，不试跑业务公式。 */
    static Expression compile(Express4Runner runner, String script, Set<String> facts, Set<String> params,
                              Set<String> textVariables, PricingEngineLimits limits) {
        if (script == null || script.isBlank() || script.length() > limits.maxExpressionLength()) {
            throw PricingRuleException.invalid("表达式为空或超出长度上限");
        }
        List<Token> tokens = guardParser(script, limits.maxAstDepth());
        PricingExpressionCompiler validator = new PricingExpressionCompiler(facts, params, textVariables);
        String unambiguous = validator.normalizeGroups(script, tokens);
        QLParser.ProgramContext tree = runner.parseToSyntaxTree(unambiguous);
        if (!tree.importDeclaration().isEmpty() || tree.blockStatements() == null
                || tree.blockStatements().blockStatement().size() != 1
                || !(tree.blockStatements().blockStatement().getFirst() instanceof QLParser.ExpressionStatementContext statement)) {
            throw PricingRuleException.invalid("只允许一个表达式");
        }
        if (validator.expressionDepth(statement.expression()) > limits.maxAstDepth()) {
            throw PricingRuleException.invalid("表达式超过嵌套深度上限");
        }
        String executable = exactDecimals(unambiguous, tokens);
        runner.parseToDefinitionWithCache(executable);
        return new Expression(executable, validator.references.contains(PricingSceneSchema.SUPPLY_PRICE),
                TRUE_LITERAL.matcher(statement.getText()).matches());
    }

    /**
     * 仅消除加减号前已授权单变量的分组歧义，组内换行也替换为等宽空格，避免生成额外语句。
     * 组外 token 保持原样，变量的原始位置继续用于恢复 AST 分组深度。
     * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#35-qlexpress-414-沙箱ast-静态校验纯函数与缓存。
     */
    private String normalizeGroups(String script, List<Token> tokens) {
        StringBuilder source = new StringBuilder(script);
        for (int i = 0; i < tokens.size(); i++) {
            Token opening = tokens.get(i);
            if (opening.getType() != QLexer.LPAREN
                    || i > 0 && tokens.get(i - 1).getType() == QLexer.ID) {
                continue;
            }
            int variableIndex = skipNewlines(tokens, i + 1);
            int closingIndex = skipNewlines(tokens, variableIndex + 1);
            if (closingIndex + 1 >= tokens.size()) {
                continue;
            }
            Token variable = tokens.get(variableIndex);
            Token closing = tokens.get(closingIndex);
            int operator = tokens.get(closingIndex + 1).getType();
            if (variable.getType() == QLexer.ID && variables.contains(variable.getText())
                    && closing.getType() == QLexer.RPAREN && (operator == QLexer.SUB || operator == QLexer.ADD)) {
                // 仅保留组内标识符，括号与原本受分组保护的换行都变为空格，字符串不参与转换。
                for (int offset = opening.getStartIndex(); offset <= closing.getStopIndex(); offset++) {
                    if (offset < variable.getStartIndex() || offset > variable.getStopIndex()) {
                        source.setCharAt(offset, ' ');
                    }
                }
                groupedVariables.add(variable.getStartIndex());
            }
        }
        return source.toString();
    }

    /** 仅在匹配单变量分组内部时跳过换行，不能跨越右括号后的语句边界。 */
    private static int skipNewlines(List<Token> tokens, int index) {
        while (index < tokens.size() && tokens.get(index).getType() == QLexer.NEWLINE) {
            index++;
        }
        return index;
    }

    /** 4.1.4 的 precise 仅控制算术，比较遇到 Double 会提升两侧。编译期保证小数操作数精确。 */
    private static String exactDecimals(String script, List<Token> tokens) {
        StringBuilder source = new StringBuilder(script);
        // 倒序替换，词法位置始终对应原始数字，不触碰字符串、参数与函数名。
        for (int i = tokens.size() - 1; i >= 0; i--) {
            Token token = tokens.get(i);
            if ((token.getType() != QLexer.IntegerOrFloatingLiteral && token.getType() != QLexer.FloatingPointLiteral)
                    || !token.getText().contains(".")) {
                continue;
            }
            BigDecimal literal = new BigDecimal(token.getText()).stripTrailingZeros();
            double binary = literal.doubleValue();
            if (!Double.isFinite(binary) || new BigDecimal(binary).compareTo(literal) != 0) {
                continue; // 这类小数已由 QL 原生编译为 BigDecimal。
            }
            String exact = literal.scale() <= 0 ? literal.toBigIntegerExact().toString()
                    : "(" + literal.unscaledValue() + " * 0." + "0".repeat(literal.scale() - 1) + "1)";
            source.replace(token.getStartIndex(), token.getStopIndex() + 1, exact);
        }
        return source.toString();
    }

    /**
     * QL 解析器递归处理括号、函数实参、三元的右支等。先用同版词法器限制递归输入，
     * 同时拦截解析树不保留的语句分号。完整语法和逻辑深度仍由下方 AST 校验。
     */
    private static List<Token> guardParser(String script, int maxDepth) {
        ArrayDeque<Integer> parentDepths = new ArrayDeque<>();
        int depth = 0;
        int previousEnd = 0;
        List<Token> tokens = QLexer.tokenize(script, null, InterpolationMode.DISABLE, "${", "}", true);
        for (Token token : tokens) {
            // QL 词法器静默丢弃注释；只允许空白出现在两个有效词法单元之间。
            if (!script.substring(previousEnd, token.getStartIndex()).isBlank()) {
                throw PricingRuleException.invalid("表达式只允许空白分隔符");
            }
            previousEnd = token.getStopIndex() + 1;
            switch (token.getType()) {
                case QLexer.LPAREN -> {
                    parentDepths.push(depth);
                    depth++;
                }
                case QLexer.RPAREN -> {
                    if (parentDepths.isEmpty()) {
                        throw PricingRuleException.invalid("表达式括号不匹配");
                    }
                    depth = parentDepths.pop();
                }
                case QLexer.QUESTION -> depth++;
                case QLexer.COMMA -> depth = parentDepths.isEmpty() ? 0 : parentDepths.peek() + 1;
                case QLexer.IntegerLiteral, QLexer.IntegerOrFloatingLiteral, QLexer.FloatingPointLiteral -> {
                    if (!DECIMAL.matcher(token.getText()).matches()) {
                        throw PricingRuleException.invalid("数值字面量须使用十进制整数或定点小数");
                    }
                }
                case QLexer.ID, QLexer.TRUE, QLexer.FALSE, QLexer.NULL, QLexer.QuoteStringLiteral,
                        QLexer.DOUBLE_QUOTE, QLexer.StaticStringCharacters, QLexer.COLON, QLexer.NEWLINE, Token.EOF -> {
                    // 字面量与标识符由解析树决定其实际用途。
                }
                default -> {
                    if (!BINARY.contains(token.getText()) && !UNARY.contains(token.getText())) {
                        throw PricingRuleException.invalid("表达式含未开放的符号或关键字");
                    }
                }
            }
            if (depth > maxDepth) {
                throw PricingRuleException.invalid("表达式超过嵌套深度上限");
            }
        }
        return tokens;
    }

    /** 赋值节点没有 ternaryExpr；逐支检查条件及三元两侧。 */
    private int expressionDepth(QLParser.ExpressionContext expression) {
        QLParser.TernaryExprContext ternary = expression.ternaryExpr();
        if (ternary == null) {
            throw PricingRuleException.invalid("不允许赋值");
        }
        int depth = baseDepth(ternary.condition);
        if (ternary.QUESTION() != null) {
            depth = 1 + Math.max(depth, Math.max(baseDepth(ternary.thenExpr), expressionDepth(ternary.elseExpr)));
        }
        return depth;
    }

    /** QL 将同优先级的左结合节点存为列表，按实际运算树累计深度。 */
    private int baseDepth(QLParser.BaseExprContext base) {
        int depth = primaryDepth(base.primary());
        for (var next : base.leftAsso()) {
            if (!BINARY.contains(next.binaryop().getText())) {
                throw PricingRuleException.invalid("未开放的二元运算符");
            }
            depth = 1 + Math.max(depth, baseDepth(next.baseExpr()));
        }
        return depth;
    }

    /** 仅放行字面量、变量、括号及受控二参函数；所有属性路径和后缀运算均拒绝。 */
    private int primaryDepth(QLParser.PrimaryContext primary) {
        if (!primary.pathPart().isEmpty() || primary.suffixExpress() != null) {
            throw PricingRuleException.invalid("不允许属性、方法、下标或后缀操作");
        }
        int prefixDepth = 0;
        if (primary.prefixExpress() != null) {
            if (!UNARY.contains(primary.prefixExpress().getText())) {
                throw PricingRuleException.invalid("未开放的一元运算符");
            }
            prefixDepth = 1;
        }
        var node = primary.primaryNoFixPathable();
        if (node instanceof QLParser.ConstExprContext) {
            return prefixDepth;
        }
        if (node instanceof QLParser.GroupExprContext group) {
            return prefixDepth + 1 + expressionDepth(group.expression());
        }
        if (node instanceof QLParser.VarIdExprContext variable) {
            String name = variable.varId().getText();
            if (variable.LPAREN() == null) {
                if (!variables.contains(name)) {
                    throw PricingRuleException.invalid("当前位置不允许变量：" + name);
                }
                references.add(name);
                return prefixDepth + (groupedVariables.contains(variable.getStart().getStartIndex()) ? 1 : 0);
            }
            if (DIVIDE_MONEY.equals(name) && variable.argumentList() != null) {
                var args = variable.argumentList().expression();
                if (args.size() == 2) {
                    return prefixDepth + 1 + Math.max(expressionDepth(args.get(0)), expressionDepth(args.get(1)));
                }
            }
            if (CONTAINS_TEXT.equals(name) && variable.argumentList() != null) {
                var args = variable.argumentList().expression();
                validateTextArguments(args);
                return prefixDepth + 1 + Math.max(expressionDepth(args.get(0)), expressionDepth(args.get(1)));
            }
            throw PricingRuleException.invalid("仅开放双参数 divideMoney 与 containsText 函数");
        }
        throw PricingRuleException.invalid("表达式包含未开放的语法节点");
    }

    /**
     * 所有分支在执行前验证文本参数，防止通过价格、cfg、三元或拼接绕过目录权限。
     * 字面量按同版 QL 转义规则解码，仅校验常量，不执行运营脚本。
     * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#movie-pricing-text-contains。
     */
    private void validateTextArguments(List<QLParser.ExpressionContext> args) {
        if (args.size() != 2) {
            throw PricingRuleException.invalid("containsText 需要两个实参");
        }
        var source = scalarNode(args.get(0));
        var keyword = scalarNode(args.get(1));
        if (!(source instanceof QLParser.VarIdExprContext field) || field.LPAREN() != null
                || !textVariables.contains(field.varId().getText())) {
            throw PricingRuleException.invalid("containsText 首参须为已开放的文本因子");
        }
        if (!(keyword instanceof QLParser.ConstExprContext constant)
                || constant.literal().QuoteStringLiteral() == null
                && constant.literal().doubleQuoteStringLiteral() == null) {
            throw PricingRuleException.invalid("containsText 关键词须为字符串字面量");
        }
        PricingTextOperator.validateKeyword(QLStringUtils.parseStringEscape(constant.getText()));
    }

    /** 实参必须直接引用一个原子；额外分组、运算、属性、前后缀及三元均拒绝。 */
    private static QLParser.PrimaryNoFixPathableContext scalarNode(QLParser.ExpressionContext argument) {
        var ternary = argument.ternaryExpr();
        if (ternary == null || ternary.QUESTION() != null || !ternary.condition.leftAsso().isEmpty()) {
            throw PricingRuleException.invalid("containsText 实参只能使用原子");
        }
        var primary = ternary.condition.primary();
        if (!primary.pathPart().isEmpty() || primary.prefixExpress() != null || primary.suffixExpress() != null) {
            throw PricingRuleException.invalid("containsText 实参不能含属性或运算");
        }
        return primary.primaryNoFixPathable();
    }
}
