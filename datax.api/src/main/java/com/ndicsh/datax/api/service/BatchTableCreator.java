package com.ndicsh.datax.api.service;

import com.ndicsh.datax.api.entity.Source;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

import static com.ndicsh.datax.api.service.BusinessException.require;

/** 批量向导唯一的 DDL 写入口。仅执行后端本次重新生成的 CREATE TABLE，不更改已有表。 */
@Component
@RequiredArgsConstructor
class BatchTableCreator {
    private final SecretStore secrets;

    void checkAccount(Source source) {
        require(!secrets.open(source.getSecret()).isBlank(), "数据源 " + source.getName() + " 需要非空同步密码");
    }

    void create(Source target, BatchDdl.Layout layout) {
        String url = MetadataService.url(target) + (target.postgres() ? "&socketTimeout=25" : "&socketTimeout=25000");
        try (Connection connection = DriverManager.getConnection(url, target.getUsername(), secrets.open(target.getSecret()));
             Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(20);
            statement.executeUpdate(layout.ddl());
        } catch (SQLException ex) {
            throw new BusinessException(message(ex), ex);
        }
    }

    static String message(SQLException ex) {
        if ("42501".equals(ex.getSQLState()) || ex.getErrorCode() == 1044 || ex.getErrorCode() == 1142) {
            return "建表被拒绝，请检查目标库或模式的 CREATE 权限";
        }
        if ("42P07".equals(ex.getSQLState()) || "42S01".equals(ex.getSQLState()) || ex.getErrorCode() == 1050) {
            return "目标表已存在，未覆盖，请重新预览";
        }
        return "建表未确认成功，请检查目标端的表状态、字段类型与权限（SQLState " + ex.getSQLState() + "）";
    }
}
