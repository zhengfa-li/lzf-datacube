package com.ndicsh.datax.api.service;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkerClientTest {
    private final JsonMapper json = new JsonMapper();

    @Test
    void olderWorkerSuccessWithFailedRowsIsAConfirmedNonRetryableFailure() {
        var result = json.readValue("""
                {"id":7,"status":"SUCCEEDED","log":"finished","readCount":12,"writeCount":10,
                 "errorCount":2,"message":"同步完成"}
                """, WorkerClient.Snapshot.class);
        assertEquals("FAILED", result.status());
        assertEquals("DIRTY_DATA", result.errorCode());
        assertEquals(12, result.readCount());
        assertEquals(2, result.errorCount());
        assertEquals(0, result.writeCount());
        assertFalse(result.transientFailure());
    }

    @Test
    void olderWorkerFailuresWithoutACodeCannotTriggerReplay() {
        var old = json.readValue("""
                {"id":7,"status":"FAILED","log":"","readCount":0,"writeCount":0,"errorCount":0,
                 "message":"DataX 执行超时"}
                """, WorkerClient.Snapshot.class);
        assertFalse(old.transientFailure());
    }

    @Test
    void queueFullCanRetryButRequestTimeoutAndUnknownServerErrorsRequirePolling() {
        var full = new HttpClientErrorException(HttpStatus.TOO_MANY_REQUESTS);
        assertTrue(WorkerClient.rejection(7, full).transientFailure());
        var invalid = new HttpClientErrorException(HttpStatus.BAD_REQUEST);
        assertFalse(WorkerClient.rejection(7, invalid).transientFailure());
        var timeout = new HttpClientErrorException(HttpStatus.REQUEST_TIMEOUT);
        assertThrows(HttpClientErrorException.class, () -> WorkerClient.rejection(7, timeout));
        var unavailable = new HttpServerErrorException(HttpStatus.SERVICE_UNAVAILABLE);
        unavailable.setBodyConvertFunction(type -> json.createObjectNode().put("message", "proxy error"));
        assertThrows(HttpServerErrorException.class, () -> WorkerClient.rejection(7, unavailable));
        unavailable.setBodyConvertFunction(type -> json.createObjectNode().put("errorCode", "WORKER_NOT_READY"));
        var rejected = WorkerClient.rejection(7, unavailable);
        assertEquals("WORKER_NOT_READY", rejected.errorCode());
        assertFalse(rejected.transientFailure());
    }
}
