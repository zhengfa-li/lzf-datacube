package com.ndicsh.datax.api.controller;

import com.ndicsh.datax.api.dto.Result;
import com.ndicsh.datax.api.service.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** 保留统一响应格式，避免回传数据库、远程服务和请求正文中的敏感信息。 */
@RestControllerAdvice
public class ApiAdvice {
    private static final Logger log = LoggerFactory.getLogger(ApiAdvice.class);

    @ExceptionHandler(BusinessException.class)
    public Result<Void> handleBusiness(BusinessException e) {
        return new Result<>(400, e.getMessage(), null);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public Result<Void> handleValidation(MethodArgumentNotValidException e) {
        var error = e.getBindingResult().getFieldError();
        return new Result<>(400, error == null ? "参数无效" : error.getField() + " " + error.getDefaultMessage(), null);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public Result<Void> handleFormat() {
        return new Result<>(400, "请检查参数类型和格式", null);
    }

    @ExceptionHandler(DuplicateKeyException.class)
    public Result<Void> handleConflict() {
        return new Result<>(409, "名称、编码或表已存在，或该任务已有运行实例", null);
    }

    @ExceptionHandler(Exception.class)
    public Result<Void> handleUnexpected(Exception e) {
        if (e instanceof ErrorResponse response && response.getStatusCode().is4xxClientError()) {
            int code = response.getStatusCode().value();
            String message = "请检查必填参数和请求格式";
            if (HttpStatus.NOT_FOUND.equals(response.getStatusCode())) {
                message = "请求地址不存在";
            } else if (HttpStatus.METHOD_NOT_ALLOWED.equals(response.getStatusCode())) {
                message = "不支持该请求方法";
            } else if (HttpStatus.UNSUPPORTED_MEDIA_TYPE.equals(response.getStatusCode())) {
                message = "不支持该请求内容类型";
            }
            return new Result<>(code, message, null);
        }
        StackTraceElement[] trace = e.getStackTrace();
        log.error("请求失败，异常类型 {}，位置 {}", e.getClass().getName(), trace.length == 0 ? "未知" : trace[0]);
        return new Result<>(500, "服务处理失败，请检查数据库与服务日志", null);
    }
}
