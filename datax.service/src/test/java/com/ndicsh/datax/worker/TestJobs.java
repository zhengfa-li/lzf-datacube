package com.ndicsh.datax.worker;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

final class TestJobs {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String ROOT = """
            {"job":{"setting":{"speed":{"channel":2},"errorLimit":{"record":0}},
              "content":[{
                "reader":{"name":"mysqlreader","parameter":{
                  "username":"test","password":"test-secret","driverVersion":"8.0.33",
                  "column":["`id`"],"connection":[{
                    "jdbcUrl":["jdbc:mysql://localhost:3306/demo?useUnicode=true&characterEncoding=UTF-8\
            &useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"],
                    "table":["`src`"]}]}},
                "writer":{"name":"mysqlwriter","parameter":{
                  "username":"test","password":"test-secret","driverVersion":"8.0.33","writeMode":"update",
                  "column":["`dest_id`"],"connection":[{
                    "jdbcUrl":"jdbc:mysql://127.0.0.1:3306/demo","table":["`dest`"]}]}}
              }]}}
            """;

    private TestJobs() {
    }

    static ObjectNode mysqlJob() throws JsonProcessingException {
        return (ObjectNode) MAPPER.readTree(ROOT);
    }
}
