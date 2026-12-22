package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.dto.Inputs.Mapping;
import com.ndicsh.datax.api.dto.SqlIssue;
import com.ndicsh.datax.api.service.MetadataService.Column;
import org.junit.jupiter.api.Test;

import javax.sql.rowset.RowSetMetaDataImpl;
import java.sql.ResultSetMetaData;
import java.sql.Types;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MappingCompatibilityTest {
    private static Column field(String type) {
        return new Column("amount", type, false, false, "");
    }

    @Test
    void combinesLengthAndNullabilityIntoOneAdvisoryForTheChosenPair() {
        Column source = new Column("name", "varchar(60)", true, false, "");
        Column target = new Column("customer", "character varying(30)", false, false, "", true);
        var risks = MappingCompatibility.inspect(List.of(new Mapping("name", "customer")),
                List.of(source, field("int")), List.of(field("varchar(8)"), target));
        assertThat(risks).singleElement().asString().contains("name", "customer", "长度缩短", "来源可空");
        assertThat(MappingCompatibility.risk(field("varchar(30)"), field("character varying(60)"))).isEmpty();
    }

    @Test
    void comparesWholeAndFractionalDigitsIndependently() {
        assertThat(MappingCompatibility.risk(field("DECIMAL(12,3)"), field("numeric(9, 2)")))
                .contains("整数位减少", "小数位减少");
        assertThat(MappingCompatibility.risk(field("numeric(12,2)"), field("decimal(12,4)")))
                .contains("整数位减少").doesNotContain("小数位减少");
        assertThat(MappingCompatibility.risk(field("decimal(12,3)"), field("numeric(13,4)"))).isEmpty();
    }

    @Test
    void warnsForTimestampToDateOrReducedFractionalSecondsOnly() {
        assertThat(MappingCompatibility.risk(field("datetime(6)"), field("date"))).contains("时分秒");
        assertThat(MappingCompatibility.risk(field("timestamp without time zone"), field("datetime(3)")))
                .contains("时间小数秒精度降低");
        assertThat(MappingCompatibility.risk(field("datetime(6)"), field("timestamp without time zone"))).isEmpty();
    }

    @Test
    void directSqlFieldsUseJdbcPrecisionAndAliasWithoutBlockingDispatch() throws Exception {
        var meta = new RowSetMetaDataImpl();
        meta.setColumnCount(1);
        meta.setColumnLabel(1, "amount");
        meta.setTableName(1, "orders");
        meta.setColumnType(1, Types.DECIMAL);
        meta.setColumnTypeName(1, "decimal");
        meta.setPrecision(1, 12);
        meta.setScale(1, 3);
        meta.setNullable(1, ResultSetMetaData.columnNullable);
        var result = SqlMappingService.match("", List.of("orders"), MetadataService.describe(meta, true),
                List.of(field("numeric(9,2)")), "insert", List.of());
        assertThat(result.inspection().issues()).singleElement().satisfies(issue -> {
            assertThat(issue.level()).isEqualTo(SqlIssue.Level.RISK);
            assertThat(issue.message()).contains("整数位减少", "小数位减少", "来源可空");
        });
        result.requireRunnable();
        // 聚合表达式无源表标识，驱动推算的结果精度不能作为物理列定义。
        meta.setTableName(1, "");
        assertThat(SqlMappingService.match("", List.of("orders"), MetadataService.describe(meta, true),
                List.of(field("numeric(9,2)")), "insert", List.of()).inspection().issues()).isEmpty();
    }
}
