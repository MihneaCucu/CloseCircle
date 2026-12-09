package com.closecircle.api.error;

import java.util.List;

import org.springframework.http.HttpStatus;

/**
 * A {@code 400 VALIDATION_ERROR} for request bodies that are parsed by hand instead of through Bean Validation.
 * Same shape as the one {@link ApiExceptionHandler} builds: one entry per invalid field, never the rejected value.
 */
public class ValidationProblem extends ApiProblem {
    public record FieldProblem(String field, String code, String message) { }

    public ValidationProblem(List<FieldProblem> errors) {
        this("One or more fields are invalid.", errors);
    }

    public ValidationProblem(String detail, List<FieldProblem> errors) {
        super(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Request validation failed", detail);
        getBody().setProperty("errors", List.copyOf(errors));
    }
}
