package com.ndicsh.datax.worker;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

final class TestJobs {
    private static final JsonMapper MAPPER = new JsonMapper();
    private static final String ROOT = """
            {"job":{"setting":{"speed":{"channel":2},"errorLimit":{"record":0}},
              "content":[{
                "reader":{"name":"mysqlreader","parameter":{
                  "username":"test","password":"test-secret","driverVersion":"%1$s",
                  "column":["`id`"],"connection":[{
                    "jdbcUrl":["jdbc:mysql://localhost:3306/demo?useUnicode=true&characterEncoding=UTF-8\
            &useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"],
                    "table":["`src`"]}]}},
                "writer":{"name":"mysqlwriter","parameter":{
                  "username":"test","password":"test-secret","driverVersion":"%1$s","writeMode":"update",
                  "column":["`dest_id`"],"connection":[{
                    "jdbcUrl":"jdbc:mysql://127.0.0.1:3306/demo","table":["`dest`"]}]}}
              }]}}
            """.formatted(JobValidator.MYSQL_DRIVER_VERSION);

    private TestJobs() {
    }

    static ObjectNode mysqlJob() {
        return (ObjectNode) MAPPER.readTree(ROOT);
    }
}
