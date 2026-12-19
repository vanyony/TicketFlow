package com.ticketflow;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import java.util.Map;

class Problem extends RuntimeException {
    Problem(String message) { super(message); }
    static void require(boolean ok, String message) { if (!ok) throw new Problem(message); }
}

@RestControllerAdvice
class Errors {
    @ExceptionHandler({Problem.class,DuplicateKeyException.class})
    @ResponseStatus(HttpStatus.CONFLICT)
    Map<String,String> conflict(RuntimeException ex) {
        return Map.of("message",ex instanceof Problem ? ex.getMessage() : "账号、请求或观演人资格重复");
    }
}
