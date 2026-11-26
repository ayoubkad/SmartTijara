package com.smarttijara.product;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** The import format is independent of the persistence entity and internal product IDs. */
public final class ProductCsvImportDTOs {

    private ProductCsvImportDTOs() {
    }

    public record ImportOptions(
            @JsonDeserialize(contentUsing = StrictColumnIndexDeserializer.class)
            Map<String, Integer> mappings
    ) {
    }

    /** Column positions must be JSON integers; coercing 2.9 or "2" can select the wrong column. */
    public static final class StrictColumnIndexDeserializer extends JsonDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                throw JsonMappingException.from(parser, "Une colonne doit être identifiée par un indice JSON entier.");
            }
            return parser.getIntValue();
        }
    }

    public record CsvHeader(int index, String original, String normalized) {
    }

    public record DetectedMapping(
            Integer sourceIndex,
            double confidence,
            boolean requiresConfirmation,
            List<Integer> candidates
    ) {
    }

    public record RowError(int rowNumber, String field, String code, String message) {
    }

    public record PreviewRow(
            int rowNumber,
            String name,
            String description,
            String price,
            String stock,
            String category,
            boolean valid,
            List<RowError> errors
    ) {
    }

    public record Limits(
            long maxFileSizeBytes,
            int maxRows,
            int maxColumns,
            int previewRows,
            int errorDetails,
            int previewCellCharacters,
            int maxHeaderCharacters
    ) {
    }

    public record AnalysisResponse(
            String status,
            String code,
            String message,
            List<CsvHeader> headers,
            Map<String, DetectedMapping> detectedMappings,
            Map<String, Integer> mappings,
            List<String> requiredFields,
            List<String> missingFields,
            boolean officialTemplate,
            boolean requiresConfirmation,
            boolean canImport,
            String encoding,
            boolean bom,
            String delimiter,
            int rowCount,
            int validRows,
            int invalidRows,
            List<PreviewRow> preview,
            List<RowError> rowErrors,
            List<String> warnings,
            Limits limits
    ) {
    }

    public record CanonicalProductRow(
            int rowNumber,
            String name,
            String description,
            BigDecimal price,
            int stock,
            String category
    ) {
    }

    public record PreparedImport(AnalysisResponse analysis, List<CanonicalProductRow> validRows) {
    }

    public record ImportResponse(
            String status,
            String code,
            String message,
            int importedCount,
            int rowCount,
            int invalidRows,
            List<RowError> rowErrors,
            List<String> warnings
    ) {
    }
}
