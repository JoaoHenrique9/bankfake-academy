package com.bankfake.ops.fault;

import com.bankfake.ops.load.LoadStartException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Erros das APIs de falhas e de carga em problem+json (RFC 7807). */
@RestControllerAdvice
public class FaultErrorHandler {

    @ExceptionHandler(FaultConflictException.class)
    public ProblemDetail conflict(FaultConflictException ex) {
        return problem(HttpStatus.CONFLICT, "Falha recusada", ex.getMessage());
    }

    @ExceptionHandler(FaultNotFoundException.class)
    public ProblemDetail notFound(FaultNotFoundException ex) {
        return problem(HttpStatus.NOT_FOUND, "Recurso não encontrado", ex.getMessage());
    }

    @ExceptionHandler(FaultInvalidParamException.class)
    public ProblemDetail invalid(FaultInvalidParamException ex) {
        return problem(HttpStatus.BAD_REQUEST, "Parâmetro inválido", ex.getMessage());
    }

    @ExceptionHandler(FaultInjectionException.class)
    public ProblemDetail injectionFailed(FaultInjectionException ex) {
        return problem(HttpStatus.BAD_GATEWAY, "Injeção falhou", ex.getMessage());
    }

    @ExceptionHandler(LoadStartException.class)
    public ProblemDetail loadNotStarted(LoadStartException ex) {
        return problem(HttpStatus.BAD_GATEWAY, "A carga não começou", ex.getMessage());
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setTitle(title);
        return pd;
    }
}
