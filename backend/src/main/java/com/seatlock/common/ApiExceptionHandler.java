package com.seatlock.common;

import java.net.URI;
import java.time.Instant;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.json.MappingJacksonValue;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {
    private static final String TYPE_BASE = "https://seatlock.dev/errors/";

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Object> handleApiException(ApiException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(exception.status(), exception.getMessage());
        problem.setType(URI.create(TYPE_BASE + exception.type()));
        return response(problem, exception.headers(), exception.status());
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception exception, Object body,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ProblemDetail problem = ProblemDetail.forStatus(status);
        if (exception instanceof ErrorResponse error) {
            problem.setDetail(error.getBody().getDetail());
        }
        if (problem.getDetail() == null) {
            problem.setDetail(problem.getTitle());
        }
        if (status.isSameCodeAs(HttpStatus.BAD_REQUEST)) {
            problem.setType(URI.create(TYPE_BASE + "validation-error"));
        } else if (status.isSameCodeAs(HttpStatus.NOT_FOUND)) {
            problem.setType(URI.create(TYPE_BASE + "not-found"));
        }
        return super.handleExceptionInternal(exception, new MappingJacksonValue(stamp(problem)),
                problemHeaders(headers), status, request);
    }

    private static ResponseEntity<Object> response(ProblemDetail problem, HttpHeaders headers, HttpStatusCode status) {
        return new ResponseEntity<>(new MappingJacksonValue(stamp(problem)), problemHeaders(headers), status);
    }

    private static ProblemDetail stamp(ProblemDetail problem) {
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    private static HttpHeaders problemHeaders(HttpHeaders headers) {
        HttpHeaders result = new HttpHeaders();
        result.putAll(headers);
        result.setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        return result;
    }
}
