package com.smarttijara.product;

import com.smarttijara.exception.GlobalExceptionHandler;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

/** Multipart failures can happen before a controller is selected; scope by the import route. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
public class ProductCsvImportRequestExceptionHandler {

    private final GlobalExceptionHandler globalExceptionHandler;

    @ExceptionHandler({MaxUploadSizeExceededException.class, HttpMessageNotReadableException.class,
            MissingServletRequestPartException.class, HttpMediaTypeNotSupportedException.class})
    public ResponseEntity<?> handleImportRequestFailure(Exception exception, HttpServletRequest request) {
        String path = request.getRequestURI();
        boolean isImport = "POST".equals(request.getMethod())
                && ("/api/products/bulk-import".equals(path) || "/api/products/import/analyze".equals(path));
        if (!isImport) {
            return globalExceptionHandler.handleException(exception, request);
        }
        HttpStatus status = HttpStatus.BAD_REQUEST;
        String code = "CSV_INVALID_MAPPING";
        String message = "La configuration des colonnes n’est pas valide. Vérifiez les colonnes sélectionnées.";
        if (exception instanceof MaxUploadSizeExceededException) {
            status = HttpStatus.PAYLOAD_TOO_LARGE;
            code = "CSV_FILE_TOO_LARGE";
            message = "Le fichier CSV est trop volumineux. La taille maximale est de 10 Mo.";
        } else if (exception instanceof MissingServletRequestPartException) {
            code = "CSV_INVALID_SCHEMA";
            message = "Choisissez un fichier CSV avant de lancer l’analyse ou l’import.";
        }
        return ResponseEntity.status(status).body(new ProductCsvImportDTOs.ImportResponse(
                "ERROR", code, message, 0, 0, 0, List.of(), List.of()));
    }
}
