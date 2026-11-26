package com.smarttijara.product;

import static com.smarttijara.product.ProductCsvImportDTOs.*;

import java.util.List;
import java.util.Map;

record CsvAnalysisContext(
        boolean bom,
        char delimiter,
        List<CsvHeader> headers,
        Map<String, DetectedMapping> detected,
        boolean official,
        MappingSelection selection,
        List<String> warnings
) {
    record DecodedCsv(String text, boolean bom, char delimiter) {}

    record FailureDetail(String code, String message, boolean bom, String delimiter) {}

    record MappingSelection(
            Map<String, Integer> mappings,
            List<String> missingFields,
            boolean requiresConfirmation,
            String error
    ) {
        boolean readyToValidateRows() {
            return missingFields.isEmpty() && !requiresConfirmation;
        }
    }
}
