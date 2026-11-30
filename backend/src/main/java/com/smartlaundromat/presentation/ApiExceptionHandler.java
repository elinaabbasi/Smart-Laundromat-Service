package com.smartlaundromat.presentation;

import com.smartlaundromat.business.ApplicationException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

// Turns exceptions into JSON error responses with the right HTTP status.
// Every error in the app has the same shape, so the page can show it easily.
@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    // Expected problems, such as invalid input or a booking conflict.
    @ExceptionHandler(ApplicationException.class)
    ProblemDetail handleApplicationError(ApplicationException exception) {
        HttpStatus status = switch (exception.reason()) {
            case INVALID_INPUT -> HttpStatus.BAD_REQUEST;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case PAYMENT_NOT_CONFIGURED -> HttpStatus.SERVICE_UNAVAILABLE;
            case PAYMENT_PROVIDER_ERROR -> HttpStatus.BAD_GATEWAY;
            case AI_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        // A rejected request is the user's problem to fix, a failing dependency is ours.
        if (status.is5xxServerError()) {
            log.error("Request failed with {}: {}", status.value(), exception.getMessage());
        } else {
            log.warn("Request rejected with {}: {}", status.value(), exception.getMessage());
        }
        return ProblemDetail.forStatusAndDetail(status, exception.getMessage());
    }

    // Anything unexpected becomes a generic 500 error.
    @ExceptionHandler(Exception.class)
    ProblemDetail handleUnexpectedError(Exception exception) {
        // Keep the stack trace in the log, but send the client no internal detail.
        log.error("Unexpected failure while handling the request", exception);
        return ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong. Try again in a moment.");
    }

    // The request was valid JSON but a field failed a check, such as a blank name or a short password.
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException exception, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, "Correct the invalid fields and try again.");
        // Include validation messages without serializing rejected values, such as passwords.
        problem.setProperty("errors", exception.getBindingResult().getFieldErrors().stream()
                .map(error -> new FieldViolation(error.getField(), error.getDefaultMessage()))
                .toList());
        return handleExceptionInternal(exception, problem, headers, status, request);
    }

    // The request body was not valid JSON.
    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(
            HttpMessageNotReadableException exception, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                status, "Send a valid JSON request body with the expected field types.");
        return handleExceptionInternal(exception, problem, headers, status, request);
    }

    // One invalid field and its message.
    private record FieldViolation(String field, String message) {}
}
