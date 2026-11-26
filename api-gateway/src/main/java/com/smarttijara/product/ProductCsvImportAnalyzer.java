package com.smarttijara.product;

import static com.smarttijara.product.ProductCsvImportDTOs.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/** Deterministic, bounded CSV analysis. No persistence, external calls, or AI inference. */
@Service
public class ProductCsvImportAnalyzer {

    public static final int MAX_FILE_SIZE_BYTES = 10 * 1024 * 1024;
    public static final int MAX_ROWS = 10_000;
    public static final int MAX_COLUMNS = 100;
    public static final int PREVIEW_ROWS = 10;
    public static final int MAX_ERROR_DETAILS = 100;
    public static final int MAX_PREVIEW_CELL_CHARACTERS = 500;
    public static final int MAX_HEADER_CHARACTERS = 1_000;

    public static byte[] officialTemplateContent() {
        return (String.join(",", CsvHeaderDetector.OFFICIAL_HEADERS) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    public static String normalizeHeader(String value) {
        return CsvHeaderDetector.normalizeHeader(value);
    }

    public AnalysisResponse analyze(MultipartFile file, Map<String, Integer> mappings) {
        return prepare(file, mappings).analysis();
    }

    public PreparedImport prepare(MultipartFile file, Map<String, Integer> submittedMappings) {
        if (file == null || file.isEmpty()) {
            return CsvHeaderDetector.failure(new CsvAnalysisContext.FailureDetail(
                    "CSV_EMPTY", "Le fichier CSV est vide. Ajoutez vos produits puis réessayez.", false, ","));
        }
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            return CsvHeaderDetector.failure(new CsvAnalysisContext.FailureDetail(
                    "CSV_FILE_TOO_LARGE", "Ce fichier dépasse la taille maximale de 10 Mo.", false, ","));
        }
        try {
            CsvAnalysisContext.DecodedCsv decoded = decodeCsvInput(file);
            return analyzeDecodedCsv(decoded, submittedMappings);
        } catch (InputRejectionException rejected) {
            return CsvHeaderDetector.failure(new CsvAnalysisContext.FailureDetail(
                    rejected.code, rejected.getMessage(), rejected.bom, ","));
        }
    }

    private static CsvAnalysisContext.DecodedCsv decodeCsvInput(MultipartFile file) {
        byte[] bytes = readBoundedBytes(file);
        boolean bom = hasUtf8Bom(bytes);
        int offset = bom ? 3 : 0;
        String text = decodeStrictUtf8(bytes, offset, bom);
        if (CsvRowValidator.isBlank(text)) {
            throw new InputRejectionException("CSV_EMPTY", "Le fichier CSV est vide. Ajoutez vos produits puis réessayez.", bom);
        }
        if (text.indexOf('\0') >= 0) {
            throw new InputRejectionException("CSV_INVALID_FORMAT",
                    "Le fichier contient des caractères non pris en charge. Enregistrez-le en CSV UTF-8.", bom);
        }
        char delimiter = CsvHeaderDetector.detectDelimiter(text);
        return new CsvAnalysisContext.DecodedCsv(text, bom, delimiter);
    }

    private static byte[] readBoundedBytes(MultipartFile file) {
        try (InputStream stream = file.getInputStream()) {
            byte[] bytes = stream.readNBytes(MAX_FILE_SIZE_BYTES + 1);
            if (bytes.length > MAX_FILE_SIZE_BYTES) {
                throw new InputRejectionException("CSV_FILE_TOO_LARGE", "Ce fichier dépasse la taille maximale de 10 Mo.", false);
            }
            return bytes;
        } catch (IOException exception) {
            throw new InputRejectionException("CSV_IMPORT_FAILED",
                    "Le fichier CSV n'a pas pu être lu. Choisissez-le à nouveau puis réessayez.", false);
        }
    }

    private static String decodeStrictUtf8(byte[] bytes, int offset, boolean bom) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset))
                    .toString();
        } catch (CharacterCodingException exception) {
            throw new InputRejectionException("CSV_INVALID_ENCODING",
                    "L'encodage du fichier n'est pas UTF-8. Enregistrez-le en CSV UTF-8 puis réessayez.", bom);
        }
    }

    private static boolean hasUtf8Bom(byte[] bytes) {
        if (bytes.length < 3 || bytes[0] != (byte) 0xef) return false;
        return bytes[1] == (byte) 0xbb && bytes[2] == (byte) 0xbf;
    }

    private static PreparedImport analyzeDecodedCsv(
            CsvAnalysisContext.DecodedCsv decoded, Map<String, Integer> submittedMappings) {
        String delimiterText = String.valueOf(decoded.delimiter());
        if (CsvHeaderDetector.hasTooManyColumns(decoded)) {
            return CsvHeaderDetector.failure(new CsvAnalysisContext.FailureDetail(
                    "CSV_TOO_MANY_COLUMNS",
                    "Ce fichier contient trop de colonnes. Le maximum est de 100 colonnes.",
                    decoded.bom(), delimiterText));
        }
        try (CSVParser parser = createCsvParser(decoded.text(), decoded.delimiter())) {
            Iterator<CSVRecord> records = parser.iterator();
            List<CsvHeader> headers = CsvHeaderDetector.parseHeaders(records);
            CsvAnalysisContext ctx = CsvHeaderDetector.buildContext(decoded, headers, submittedMappings);
            if (ctx.selection().error() != null) {
                return CsvHeaderDetector.failureWithHeaders(ctx, new CsvAnalysisContext.FailureDetail(
                        "CSV_INVALID_MAPPING", ctx.selection().error(), ctx.bom(), delimiterText));
            }
            return CsvRowValidator.validateAllRows(records, decoded, ctx);
        } catch (CsvHeaderDetector.HeaderValidationException headerError) {
            return CsvHeaderDetector.failure(new CsvAnalysisContext.FailureDetail(
                    headerError.code, headerError.getMessage(), decoded.bom(), delimiterText));
        } catch (IOException | UncheckedIOException | IllegalStateException exception) {
            return CsvHeaderDetector.failure(new CsvAnalysisContext.FailureDetail(
                    "CSV_INVALID_FORMAT",
                    "Le fichier CSV est mal formé. Vérifiez les guillemets et les séparateurs puis réessayez.",
                    decoded.bom(), delimiterText));
        }
    }

    private static CSVParser createCsvParser(String text, char delimiter) throws IOException {
        return new CSVParser(new StringReader(text), CSVFormat.DEFAULT.builder()
                .setDelimiter(delimiter)
                .setTrim(false)
                // Keep empty records until our own skip step so record positions refer to
                // their actual physical start, including blank lines before a data row.
                .setIgnoreEmptyLines(false)
                .build());
    }

    private static final class InputRejectionException extends RuntimeException {
        final String code;
        final boolean bom;

        InputRejectionException(String code, String message, boolean bom) {
            super(message);
            this.code = code;
            this.bom = bom;
        }
    }
}
