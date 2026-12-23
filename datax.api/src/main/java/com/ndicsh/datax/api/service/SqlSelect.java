package com.ndicsh.datax.api.service;

import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.Alias;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.BooleanValue;
import net.sf.jsqlparser.expression.CaseExpression;
import net.sf.jsqlparser.expression.CastExpression;
import net.sf.jsqlparser.expression.DateTimeLiteralExpression;
import net.sf.jsqlparser.expression.DoubleValue;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NotExpression;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.SignedExpression;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.TimeKeyExpression;
import net.sf.jsqlparser.expression.TrimFunction;
import net.sf.jsqlparser.expression.WhenClause;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.IsBooleanExpression;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.GroupByElement;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.SelectItem;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.ndicsh.datax.api.service.BusinessException.require;

/** MySQL、PostgreSQL 同库只读查询。按语法树校验每个数据源和表达式，不拼接用户提供的 SQL 片段。 */
public final class SqlSelect {
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,64}");
    private static final Pattern LABEL = Pattern.compile("[\\p{L}0-9_]{1,64}");
    private static final Pattern LITERAL = Pattern.compile("'[^']*+'");
    private static final Pattern CAST_TYPE = Pattern.compile(
            "(?i)(SIGNED|UNSIGNED|DATE|DATETIME|TIME|CHAR|DECIMAL|TIMESTAMP|TEXT|BIGINT|SMALLINT|INTEGER|"
                    + "INT|VARCHAR|NUMERIC|BOOLEAN)\\s*(\\(\\d+(,\\s*\\d+)?\\))?");
    private static final Pattern UNSAFE = Pattern.compile(
            "(?i)[;@#?']|--|/\\*|\\*/|\\b(INTO|OUTFILE|DUMPFILE|PROCEDURE|LOCK|FOR|SQL_CALC_FOUND_ROWS)\\b");
    private static final Set<String> FUNCTIONS = Set.of(
            "COUNT", "SUM", "AVG", "MIN", "MAX", "COALESCE", "NULLIF", "IFNULL", "IF", "ROUND",
            "ABS", "MOD", "CEIL", "CEILING", "FLOOR", "LEAST", "GREATEST", "CONCAT", "CONCAT_WS",
            "LENGTH", "CHAR_LENGTH", "UPPER", "LOWER", "TRIM", "LTRIM", "RTRIM", "LEFT", "RIGHT",
            "SUBSTR", "SUBSTRING", "REPLACE", "DATE", "YEAR", "MONTH", "DAY", "HOUR", "MINUTE",
            "SECOND", "NOW", "CURDATE", "CURRENT_DATE", "CURRENT_TIMESTAMP", "DATE_FORMAT",
            "DATEDIFF", "STR_TO_DATE", "UNIX_TIMESTAMP", "FROM_UNIXTIME", "GROUP_CONCAT");
    private static final Set<String> POSTGRES_FUNCTIONS = Set.of(
            "COUNT", "SUM", "AVG", "MIN", "MAX", "COALESCE", "NULLIF", "ROUND", "ABS", "MOD", "CEIL",
            "CEILING", "FLOOR", "LEAST", "GREATEST", "CONCAT", "CONCAT_WS", "LENGTH", "CHAR_LENGTH",
            "UPPER", "LOWER", "TRIM", "LTRIM", "RTRIM", "LEFT", "RIGHT", "SUBSTR", "SUBSTRING", "REPLACE",
            "NOW", "CURRENT_DATE", "CURRENT_TIMESTAMP", "DATE_TRUNC", "DATE_PART", "TO_CHAR", "TO_DATE",
            "TO_TIMESTAMP", "STRING_AGG", "BOOL_OR", "BOOL_AND", "DATE");
    private static final String INVALID = "仅支持一条只读 SELECT，可使用同库表 JOIN，不支持子查询、变量、文件、锁或脚本";

    private final boolean postgres;

    private SqlSelect(boolean postgres) {
        this.postgres = postgres;
    }

    /** 返回出现顺序稳定、已去重且不包含别名的物理表名。 */
    public static List<String> tables(String sql) {
        return tables(sql, false);
    }

    static List<String> tables(String sql, boolean postgres) {
        SqlSelect parser = new SqlSelect(postgres);
        PlainSelect select = parser.parse(sql);
        Set<String> names = new LinkedHashSet<>();
        names.add(parser.tableName((Table) select.getFromItem()));
        for (Join join : joins(select)) {
            names.add(parser.tableName((Table) join.getFromItem()));
        }
        return List.copyOf(names);
    }

    public static String prepare(String sql, Set<String> validTables) {
        return new SqlSelect(false).rewrite(sql, validTables, Map.of());
    }

    static String prepare(String sql, boolean postgres, Map<String, MetadataService.Column> flags) {
        return new SqlSelect(postgres).rewrite(sql, flags.keySet(), flags);
    }

    private String rewrite(String sql, Set<String> validTables, Map<String, MetadataService.Column> flags) {
        PlainSelect select = parse(sql);
        select.setFromItem(filtered((Table) select.getFromItem(), validTables, flags));
        for (Join join : joins(select)) {
            join.setFromItem(filtered((Table) join.getFromItem(), validTables, flags));
        }
        return select.toString();
    }

    /** 在各表参与连接前过滤，保留外连接未匹配的行及原始别名。 */
    private FromItem filtered(Table table, Set<String> validTables, Map<String, MetadataService.Column> flags) {
        String name = tableName(table);
        if (!validTables.contains(name)) {
            return table;
        }
        MetadataService.Column flag = flags.get(name);
        String delimiter = postgres ? "\"" : "`";
        String column = postgres ? flag.name() : "valid";
        require("valid".equalsIgnoreCase(column), INVALID);
        Column marker = new Column(delimiter + column + delimiter);
        PlainSelect inner = new PlainSelect();
        inner.addSelectItem(new AllColumns());
        inner.setFromItem(new Table(delimiter + name + delimiter));
        if (postgres && "boolean".equalsIgnoreCase(flag.type())) {
            IsBooleanExpression active = new IsBooleanExpression();
            active.setLeftExpression(marker);
            active.setIsTrue(true);
            inner.setWhere(active);
        } else {
            inner.setWhere(new EqualsTo(marker, new LongValue(1)));
        }
        ParenthesedSelect filtered = new ParenthesedSelect().withSelect(inner);
        String alias = table.getAlias() == null ? table.getName() : table.getAlias().getName();
        filtered.setAlias(new Alias(alias, true));
        return filtered;
    }

    private PlainSelect parse(String sql) {
        require(sql != null && !sql.isBlank() && sql.length() <= 65535, "请填写 1 至 65535 个字符的查询 SQL");
        String text = sql.strip();
        if (text.endsWith(";")) {
            text = text.substring(0, text.length() - 1).stripTrailing();
        }
        require(!text.contains("\\") && text.indexOf('\0') < 0
                && !text.contains("$" + "{"), INVALID);
        String tokens = LITERAL.matcher(text).replaceAll(" ");
        require(!UNSAFE.matcher(tokens).find() && (postgres ? !tokens.contains("`") && !tokens.contains("$")
                : !tokens.contains("\"")), INVALID);
        try {
            Statement statement = CCJSqlParserUtil.parse(text);
            require(statement instanceof PlainSelect, INVALID);
            PlainSelect query = (PlainSelect) statement;
            validate(query);
            return query;
        } catch (BusinessException ex) {
            throw ex;
        } catch (JSQLParserException | RuntimeException | StackOverflowError ex) {
            throw new BusinessException("SQL 语法错误或嵌套过深，请按数据源方言检查 SELECT 查询和别名引号", ex);
        }
    }

    private static List<Join> joins(PlainSelect query) {
        return query.getJoins() == null ? List.of() : query.getJoins();
    }

    private void validate(PlainSelect query) {
        require(query.getWithItemsList() == null && query.getIntoTables() == null && query.getIntoTempTable() == null
                && query.getForMode() == null && query.getOracleHierarchical() == null
                && query.getWindowDefinitions() == null && query.getTop() == null && query.getFetch() == null
                && query.getSkip() == null && query.getFirst() == null && query.getForXmlPath() == null
                && query.getIsolation() == null && query.getOptimizeFor() == null, INVALID);
        // 5.x 还能解析其他方言的子句，不能让其携带未校验的表达式或数据源。
        require(query.getPreWhere() == null && query.getQualify() == null && query.getLateralViews() == null
                && query.getLimitBy() == null && query.getInterpolate() == null && query.getSettings() == null
                && query.getOption() == null && query.getPreferringClause() == null, INVALID);
        require(query.getDistinct() == null || query.getDistinct().getOnSelectItems() == null, INVALID);
        checkTable(query.getFromItem());
        for (Join join : joins(query)) {
            require(!join.isApply() && !join.isWindowJoin() && !join.isFull() && !join.isSemi(), INVALID);
            checkTable(join.getFromItem());
            join.getOnExpressions().forEach(this::expression);
            join.getUsingColumns().forEach(this::expression);
        }
        for (SelectItem<?> item : query.getSelectItems()) {
            expression(item.getExpression());
            checkAlias(item.getAlias());
        }
        expression(query.getWhere());
        expression(query.getHaving());
        if (query.getGroupBy() != null) {
            GroupByElement group = query.getGroupBy();
            require(group.getGroupingSets().isEmpty() && group.getGroupByExpressionList() != null, INVALID);
            group.getGroupByExpressionList().forEach(this::expression);
        }
        orderBy(query.getOrderByElements());
        if (query.getLimit() != null) {
            require(query.getLimit().getByExpressions() == null, INVALID);
            Expression offset = query.getLimit().getOffset();
            require(query.getLimit().getRowCount() instanceof LongValue
                    && (offset == null || offset instanceof LongValue), INVALID);
        }
        require(query.getOffset() == null || query.getOffset().getOffset() instanceof LongValue, INVALID);
    }

    private void checkTable(FromItem item) {
        require(item instanceof Table, INVALID);
        Table table = (Table) item;
        tableName(table);
        require(table.getIndexHint() == null && table.getSqlServerHints() == null
                && table.getSampleClause() == null && table.getTimeTravel() == null
                && table.getPivot() == null && table.getUnPivot() == null, INVALID);
        checkAlias(table.getAlias());
    }

    private String tableName(Table table) {
        require(table.getNameParts().size() == 1, "不支持跨库查询，请使用同一数据源下的表名");
        String name = unquote(table.getName());
        require(NAME.matcher(name).matches(), "表名仅支持英文、数字和下划线");
        require(!postgres || name.length() <= 63, "PostgreSQL 表名最长 63 字节");
        return postgres && !table.getName().startsWith("\"") ? name.toLowerCase(Locale.ROOT) : name;
    }

    /** 列限定符可以是中文别名，物理表仍按单库英文标识符校验。 */
    private static void checkQualifier(Table qualifier) {
        require(qualifier.getNameParts().size() == 1 && LABEL.matcher(unquote(qualifier.getName())).matches(),
                "请使用同一数据源下的表名或别名");
    }

    private static void checkAlias(Alias alias) {
        require(alias == null || (alias.getAliasColumns() == null && LABEL.matcher(unquote(alias.getName())).matches()),
                "请使用字母、中文、数字或下划线作为别名");
    }

    private static String unquote(String name) {
        boolean quoted = (name.startsWith("`") && name.endsWith("`"))
                || (name.startsWith("\"") && name.endsWith("\""));
        return quoted ? name.substring(1, name.length() - 1) : name;
    }

    private void orderBy(List<OrderByElement> items) {
        if (items != null) {
            for (OrderByElement order : items) {
                require(order.getWithFill() == null, INVALID);
                expression(order.getExpression());
            }
        }
    }

    /** 只接受明确支持的表达式，确保嵌套函数、JOIN 条件、HAVING 和排序都经过相同检查。 */
    private void expression(Expression value) {
        if (value == null || value instanceof LongValue || value instanceof DoubleValue
                || value instanceof StringValue || value instanceof NullValue || value instanceof BooleanValue
                || value instanceof TimeKeyExpression || value instanceof DateTimeLiteralExpression) {
            return;
        }
        if (value instanceof AllColumns all) {
            require(all.getExceptColumns() == null && all.getReplaceExpressions() == null, INVALID);
            if (all instanceof AllTableColumns qualified) {
                checkQualifier(qualified.getTable());
            }
        } else if (value instanceof Column column) {
            require(column.getArrayConstructor() == null, INVALID);
            if (column.getTable() != null) {
                checkQualifier(column.getTable());
            }
            require(LABEL.matcher(unquote(column.getColumnName())).matches(), "不支持该列名");
        } else if (value instanceof Function function) {
            require(function.getMultipartName().size() == 1
                    && (postgres ? POSTGRES_FUNCTIONS : FUNCTIONS).contains(function.getName().toUpperCase(Locale.ROOT))
                    && function.getNamedParameters() == null && function.getKeep() == null
                    && function.getAttribute() == null && function.getChainedParameters() == null
                    && function.getHavingClause() == null && function.getLimit() == null
                    && !function.isEscaped(), "查询包含不支持的函数，请使用常用聚合、日期、数值或字符串函数");
            if (function.getParameters() != null) {
                function.getParameters().forEach(this::expression);
            }
            if (function.getKeywordArguments() != null) {
                // GROUP_CONCAT 的 SEPARATOR 在 5.4 中以关键字参数表示。
                require("GROUP_CONCAT".equalsIgnoreCase(function.getName()), INVALID);
                for (Function.KeywordArgument arg : function.getKeywordArguments()) {
                    require("SEPARATOR".equalsIgnoreCase(arg.getKeyword())
                            && arg.getExpression() instanceof StringValue, INVALID);
                }
            }
            orderBy(function.getOrderByElements());
        } else if (value instanceof TrimFunction trim) {
            expression(trim.getExpression());
            expression(trim.getFromExpression());
        } else if (value instanceof BinaryExpression binary) {
            expression(binary.getLeftExpression());
            expression(binary.getRightExpression());
            if (binary instanceof LikeExpression like) {
                expression(like.getEscape());
            }
        } else if (value instanceof ParenthesedExpressionList<?> list) {
            require(list.size() == 1, INVALID);
            expression(list.getFirst());
        } else if (value instanceof SignedExpression sign) {
            expression(sign.getExpression());
        } else if (value instanceof NotExpression not) {
            expression(not.getExpression());
        } else if (value instanceof IsNullExpression test) {
            expression(test.getLeftExpression());
        } else if (value instanceof IsBooleanExpression test) {
            expression(test.getLeftExpression());
        } else if (value instanceof Between range) {
            expression(range.getLeftExpression());
            expression(range.getBetweenExpressionStart());
            expression(range.getBetweenExpressionEnd());
        } else if (value instanceof InExpression in) {
            require(in.getRightExpression() instanceof ParenthesedExpressionList<?>, INVALID);
            expression(in.getLeftExpression());
            ((ParenthesedExpressionList<?>) in.getRightExpression()).forEach(this::expression);
        } else if (value instanceof CaseExpression condition) {
            expression(condition.getSwitchExpression());
            for (WhenClause clause : condition.getWhenClauses()) {
                expression(clause.getWhenExpression());
                expression(clause.getThenExpression());
            }
            expression(condition.getElseExpression());
        } else if (value instanceof CastExpression cast) {
            require(cast.getColumnDefinitions().isEmpty() && cast.getFormat() == null
                    && CAST_TYPE.matcher(cast.getColDataType().toString()).matches(), INVALID);
            expression(cast.getLeftExpression());
        } else {
            throw new BusinessException(INVALID);
        }
    }
}
