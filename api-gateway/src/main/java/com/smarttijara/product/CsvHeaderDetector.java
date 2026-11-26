package com.smarttijara.product;

import static com.smarttijara.product.ProductCsvImportDTOs.*;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.commons.csv.CSVRecord;

final class CsvHeaderDetector {
    static final List<String> REQUIRED_FIELDS = List.of("name", "price", "stock");
    static final List<String> FIELDS = List.of("name", "price", "stock", "category", "description");
    static final List<String> OFFICIAL_HEADERS = List.of("name", "description", "price", "category", "stock");
    static final Limits LIMITS = new Limits(
            ProductCsvImportAnalyzer.MAX_FILE_SIZE_BYTES,
            ProductCsvImportAnalyzer.MAX_ROWS,
            ProductCsvImportAnalyzer.MAX_COLUMNS,
            ProductCsvImportAnalyzer.PREVIEW_ROWS,
            ProductCsvImportAnalyzer.MAX_ERROR_DETAILS,
            ProductCsvImportAnalyzer.MAX_PREVIEW_CELL_CHARACTERS,
            ProductCsvImportAnalyzer.MAX_HEADER_CHARACTERS
    );

    private static final Map<String, Set<String>> ALIASES = aliases();
    private static final Set<String> EXTERNAL_ID_HEADERS = aliasSet("id", "product id", "internal id", "uuid",
            "reference", "ref", "product reference", "reference produit", "external id", "article code", "code article");
    private static final Set<String> TENANT_ALIASES = aliasSet("seller id", "tenant id", "seller uuid", "tenant uuid");
    private static final Set<String> PURCHASE_PRICE_ALIASES = aliasSet(
            "prix achat", "purchase price", "buying price", "cost price", "cost", "cout");
    private static final Set<String> OTHER_STOCK_ALIASES = aliasSet(
            "available", "reserved", "reserve", "reserved quantity", "quantity reserved",
            "quantite reservee", "reserved stock", "stock reserved", "qty reserved", "qty available", "available qty");
    private static final char[] DELIMITERS = {',', ';', '\t'};

    private CsvHeaderDetector() {}

    private record FieldMatchInput(String field, String normalized) {}

    private record SubmittedMappingContext(List<CsvHeader> headers, Set<Integer> selectedIndices) {}

    private record HeaderColumnInput(int index, String rawOriginal) {}

    private record Candidate(int index, double confidence) {}

    static String normalizeHeader(String value) {
        String normalized = Normalizer.normalize(value.replace("\ufeff", ""), Normalizer.Form.NFKD);
        return normalized.replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT)
                .replace('_', ' ')
                .replace('-', ' ')
                .replaceAll("(?U)\\s+", " ")
                .trim();
    }

    static char detectDelimiter(String text) {
        return new DelimiterScanState(text).scanBestDelimiter();
    }

    /** Rejects excessive columns before Commons CSV can allocate an unbounded record array. */
    static boolean hasTooManyColumns(CsvAnalysisContext.DecodedCsv decoded) {
        return new ColumnCountState(decoded).exceedsMaxColumns();
    }

    static List<CsvHeader> parseHeaders(Iterator<CSVRecord> records) {
        CSVRecord header = firstNonEmptyRecord(records);
        if (header == null) {
            throw new HeaderValidationException("CSV_EMPTY",
                    "Le fichier CSV est vide. Ajoutez vos produits puis réessayez.");
        }
        if (header.size() > ProductCsvImportAnalyzer.MAX_COLUMNS) {
            throw new HeaderValidationException("CSV_TOO_MANY_COLUMNS",
                    "Ce fichier contient trop de colonnes. Le maximum est de 100 colonnes.");
        }
        var headers = new ArrayList<CsvHeader>(header.size());
        for (int index = 0; index < header.size(); index++) {
            headers.add(buildHeaderColumn(new HeaderColumnInput(index, header.get(index))));
        }
        return headers;
    }

    private static CSVRecord firstNonEmptyRecord(Iterator<CSVRecord> records) {
        while (records.hasNext()) {
            CSVRecord candidate = records.next();
            if (!CsvRowValidator.emptyRecord(candidate)) return candidate;
        }
        return null;
    }

    private static CsvHeader buildHeaderColumn(HeaderColumnInput input) {
        String original = input.rawOriginal().replace("\ufeff", "");
        if (original.codePointCount(0, original.length()) > ProductCsvImportAnalyzer.MAX_HEADER_CHARACTERS) {
            throw new HeaderValidationException("CSV_INVALID_SCHEMA",
                    "Les noms de colonnes sont trop longs. Le maximum est de 1 000 caractères par colonne.");
        }
        return new CsvHeader(input.index(), original, normalizeHeader(original));
    }

    static CsvAnalysisContext buildContext(
            CsvAnalysisContext.DecodedCsv decoded,
            List<CsvHeader> headers,
            Map<String, Integer> submittedMappings) {
        Map<String, DetectedMapping> detected = detectMappings(headers);
        boolean official = headers.stream().map(CsvHeader::normalized).toList().equals(OFFICIAL_HEADERS);
        var selection = selectMappings(headers, detected, submittedMappings);
        List<String> warnings = collectHeaderWarnings(headers);
        return new CsvAnalysisContext(
                decoded.bom(), decoded.delimiter(), headers, detected, official, selection, warnings);
    }

    static List<String> collectHeaderWarnings(List<CsvHeader> headers) {
        var warnings = new ArrayList<String>();
        if (headers.stream().anyMatch(column -> EXTERNAL_ID_HEADERS.contains(column.normalized()))) {
            warnings.add("Les colonnes d’identifiants externes sont ignorées. Les produits reçoivent leur propre identifiant SmartTijara.");
        }
        if (headers.stream().anyMatch(column -> TENANT_ALIASES.contains(column.normalized()))) {
            warnings.add("Les colonnes vendeur ou tenant ne déterminent jamais la propriété des produits. Le catalogue est celui du vendeur connecté.");
        }
        return warnings;
    }

    static Map<String, DetectedMapping> detectMappings(List<CsvHeader> headers) {
        Map<String, DetectedMapping> detected = new LinkedHashMap<>();
        for (String field : FIELDS) {
            List<Candidate> candidates = scoreFieldCandidates(field, headers);
            if (!candidates.isEmpty()) {
                detected.put(field, buildDetectedMapping(candidates));
            }
        }
        return Collections.unmodifiableMap(detected);
    }

    private static List<Candidate> scoreFieldCandidates(String field, List<CsvHeader> headers) {
        var candidates = new ArrayList<Candidate>();
        for (CsvHeader header : headers) {
            double confidence = scoreHeaderForField(new FieldMatchInput(field, header.normalized()));
            if (confidence > 0) candidates.add(new Candidate(header.index(), confidence));
        }
        candidates.sort((left, right) -> Double.compare(right.confidence(), left.confidence()));
        return candidates;
    }

    private static double scoreHeaderForField(FieldMatchInput input) {
        if (input.normalized().equals(input.field())) return 1.0;
        if (ALIASES.get(input.field()).contains(input.normalized())) return 0.95;
        if (matchesCompactAlias(input)) return 0.85;
        if (input.field().equals("price")) return scoreSpecialPriceHeader(input);
        if (input.field().equals("stock") && OTHER_STOCK_ALIASES.contains(input.normalized())) return 0.8;
        return 0;
    }

    private static boolean matchesCompactAlias(FieldMatchInput input) {
        if (input.normalized().isEmpty()) return false;
        String compact = input.normalized().replace(" ", "");
        return ALIASES.get(input.field()).stream().anyMatch(alias -> alias.replace(" ", "").equals(compact));
    }

    private static double scoreSpecialPriceHeader(FieldMatchInput input) {
        if (PURCHASE_PRICE_ALIASES.contains(input.normalized())) return 0.6;
        if (input.normalized().equals("prix public ttc") || input.normalized().equals("prix vente ttc")) return 0.85;
        return 0;
    }

    private static DetectedMapping buildDetectedMapping(List<Candidate> candidates) {
        Candidate best = candidates.get(0);
        boolean requiresConfirmation = candidates.size() != 1 || best.confidence() < 0.95;
        // Competing business concepts always require the merchant's choice, even if
        // one of the column names is an exact canonical match.
        Integer selected = requiresConfirmation ? null : best.index();
        return new DetectedMapping(selected, best.confidence(), requiresConfirmation,
                candidates.stream().map(Candidate::index).toList());
    }

    static CsvAnalysisContext.MappingSelection selectMappings(
            List<CsvHeader> headers, Map<String, DetectedMapping> detected, Map<String, Integer> submittedMappings) {
        Map<String, Integer> mappings = new LinkedHashMap<>();
        if (submittedMappings == null) {
            populateDetectedMappings(detected, mappings);
        } else {
            String error = applySubmittedMappings(headers, submittedMappings, mappings);
            if (error != null) return new CsvAnalysisContext.MappingSelection(Map.of(), REQUIRED_FIELDS, false, error);
        }
        List<String> missingFields = REQUIRED_FIELDS.stream().filter(field -> !mappings.containsKey(field)).toList();
        boolean requiresConfirmation = requiresMappingConfirmation(detected, submittedMappings);
        return new CsvAnalysisContext.MappingSelection(
                Collections.unmodifiableMap(mappings), missingFields, requiresConfirmation, null);
    }

    private static void populateDetectedMappings(Map<String, DetectedMapping> detected, Map<String, Integer> mappings) {
        detected.forEach((field, detection) -> {
            if (detection.sourceIndex() != null) mappings.put(field, detection.sourceIndex());
        });
    }

    private static String applySubmittedMappings(
            List<CsvHeader> headers, Map<String, Integer> submittedMappings, Map<String, Integer> mappings) {
        if (submittedMappings.size() > FIELDS.size()) {
            return "La configuration contient des champs non pris en charge.";
        }
        var ctx = new SubmittedMappingContext(headers, new HashSet<>());
        for (Map.Entry<String, Integer> entry : submittedMappings.entrySet()) {
            String error = validateMappingEntry(ctx, entry);
            if (error != null) return error;
            mappings.put(entry.getKey(), entry.getValue());
        }
        return null;
    }

    private static String validateMappingEntry(
            SubmittedMappingContext ctx, Map.Entry<String, Integer> entry) {
        if (!isValidSubmittedTarget(entry, ctx.headers())) {
            return "La configuration des colonnes n'est pas valide. Sélectionnez une colonne existante pour chaque champ.";
        }
        Integer index = entry.getValue();
        if (TENANT_ALIASES.contains(ctx.headers().get(index).normalized())) {
            return "Les colonnes vendeur ou tenant sont ignorées et ne peuvent pas être utilisées pour les champs produit.";
        }
        if (!ctx.selectedIndices().add(index)) {
            return "Une même colonne CSV ne peut pas être utilisée pour plusieurs champs.";
        }
        return null;
    }

    private static boolean isValidSubmittedTarget(Map.Entry<String, Integer> entry, List<CsvHeader> headers) {
        String field = entry.getKey();
        Integer index = entry.getValue();
        if (field == null || !FIELDS.contains(field)) return false;
        return index != null && index >= 0 && index < headers.size();
    }

    private static boolean requiresMappingConfirmation(
            Map<String, DetectedMapping> detected, Map<String, Integer> submittedMappings) {
        return detected.entrySet().stream()
                .anyMatch(entry -> needsUserConfirmation(entry, submittedMappings));
    }

    private static boolean needsUserConfirmation(
            Map.Entry<String, DetectedMapping> entry, Map<String, Integer> submittedMappings) {
        if (!entry.getValue().requiresConfirmation()) return false;
        if (submittedMappings == null) return true;
        return REQUIRED_FIELDS.contains(entry.getKey()) && !submittedMappings.containsKey(entry.getKey());
    }

    static PreparedImport failure(CsvAnalysisContext.FailureDetail detail) {
        return new PreparedImport(new AnalysisResponse(
                "ERROR", detail.code(), detail.message(), List.of(), Map.of(), Map.of(), REQUIRED_FIELDS,
                REQUIRED_FIELDS, false, false, false, "UTF-8", detail.bom(), detail.delimiter(), 0, 0, 0,
                List.of(), List.of(), List.of(), LIMITS), List.of());
    }

    static PreparedImport failureWithHeaders(CsvAnalysisContext ctx, CsvAnalysisContext.FailureDetail detail) {
        return new PreparedImport(new AnalysisResponse(
                "ERROR", detail.code(), detail.message(), List.copyOf(ctx.headers()), ctx.detected(), Map.of(),
                REQUIRED_FIELDS, REQUIRED_FIELDS, ctx.official(), false, false, "UTF-8",
                ctx.bom(), String.valueOf(ctx.delimiter()), 0, 0, 0,
                List.of(), List.of(), List.of(), LIMITS), List.of());
    }

    private static Map<String, Set<String>> aliases() {
        Map<String, Set<String>> aliases = new HashMap<>();
        aliases.put("name", aliasSet("name", "product name", "product", "title", "product title", "nom",
                "nom produit", "produit", "designation", "article", "libelle"));
        aliases.put("price", aliasSet("price", "prix", "unit price", "selling price", "sale price",
                "retail price", "prix vente", "prix public", "tarif"));
        aliases.put("stock", aliasSet("stock", "stock quantity", "quantity", "qty", "inventory",
                "available stock", "available quantity", "quantite", "quantite stock", "stock disponible"));
        aliases.put("category", aliasSet("category", "categorie", "product category", "type", "family", "famille"));
        aliases.put("description", aliasSet("description", "details", "product description", "description produit", "desc"));
        return Collections.unmodifiableMap(aliases);
    }

    private static Set<String> aliasSet(String... values) {
        Set<String> aliases = new LinkedHashSet<>();
        for (String value : values) {
            String normalized = normalizeHeader(value);
            aliases.add(normalized);
            aliases.add(normalized.replace(" ", ""));
        }
        return Collections.unmodifiableSet(aliases);
    }

    static final class HeaderValidationException extends RuntimeException {
        final String code;

        HeaderValidationException(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    private static final class DelimiterScanState {
        private final String text;
        private final int[] counts = new int[DELIMITERS.length];
        private int index;
        private boolean quoted;
        private boolean hasText;

        DelimiterScanState(String text) {
            this.text = text;
        }

        char scanBestDelimiter() {
            while (index < text.length()) {
                if (step()) break;
                index++;
            }
            return bestDelimiter();
        }

        private boolean step() {
            char current = text.charAt(index);
            if (current == '"') {
                handleQuoteToken();
                return false;
            }
            if (!quoted && isLineBreakAtCursor()) return hasText;
            if (!Character.isWhitespace(current)) hasText = true;
            if (!quoted) countDelimiter();
            return false;
        }

        private void handleQuoteToken() {
            boolean nextIsQuote = index + 1 < text.length() && text.charAt(index + 1) == '"';
            if (quoted && nextIsQuote) {
                index++;
                return;
            }
            quoted = !quoted;
            hasText = true;
        }

        private void countDelimiter() {
            char current = text.charAt(index);
            for (int i = 0; i < DELIMITERS.length; i++) {
                if (current == DELIMITERS[i]) counts[i]++;
            }
        }

        private boolean isLineBreakAtCursor() {
            char current = text.charAt(index);
            return current == '\n' || current == '\r';
        }

        private char bestDelimiter() {
            int best = 0;
            for (int i = 1; i < counts.length; i++) {
                if (counts[i] > counts[best]) best = i;
            }
            return DELIMITERS[best];
        }
    }

    private static final class ColumnCountState {
        private final CsvAnalysisContext.DecodedCsv decoded;
        private int columns = 1;
        private boolean quoted;
        private boolean fieldStart = true;
        private int index;

        ColumnCountState(CsvAnalysisContext.DecodedCsv decoded) {
            this.decoded = decoded;
        }

        boolean exceedsMaxColumns() {
            String text = decoded.text();
            while (index < text.length()) {
                if (consumesEscapedQuote()) {
                    index += 2;
                    continue;
                }
                if (stepExceededMax()) return true;
                index++;
            }
            return false;
        }

        private boolean consumesEscapedQuote() {
            String text = decoded.text();
            return quoted && text.charAt(index) == '"'
                    && index + 1 < text.length() && text.charAt(index + 1) == '"';
        }

        private boolean stepExceededMax() {
            char current = decoded.text().charAt(index);
            if (quoted) {
                if (current == '"') quoted = false;
                return false;
            }
            if (current == '"' && fieldStart) {
                quoted = true;
                fieldStart = false;
                return false;
            }
            if (current == decoded.delimiter()) {
                fieldStart = true;
                return ++columns > ProductCsvImportAnalyzer.MAX_COLUMNS;
            }
            return resetOrAdvanceField();
        }

        private boolean resetOrAdvanceField() {
            char current = decoded.text().charAt(index);
            if (current == '\n' || current == '\r') {
                columns = 1;
                fieldStart = true;
            } else {
                fieldStart = false;
            }
            return false;
        }
    }
}
