package com.smarttijara.product;

import static com.smarttijara.product.ProductCsvImportDTOs.*;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.apache.commons.csv.CSVRecord;

final class CsvRowValidator {
    private static final Pattern PRICE = Pattern.compile(
            "[+-]?(?:[0-9]+|[0-9]{1,3}(?:[ \\u00a0\\u202f][0-9]{3})+)(?:[.,][0-9]{1,2})?");
    private static final Pattern STOCK = Pattern.compile("[+-]?[0-9]+");

    private static final TextFieldSpec NAME_FIELD = new TextFieldSpec(
            "name", 255, true, "Le nom du produit", ParsedRowFields::name);
    private static final TextFieldSpec CATEGORY_FIELD = new TextFieldSpec(
            "category", 255, false, "La catégorie", ParsedRowFields::category);

    private static final FieldReadSpec NAME_COL = new FieldReadSpec("name", "");
    private static final FieldReadSpec DESC_COL = new FieldReadSpec("description", "");
    private static final FieldReadSpec PRICE_COL = new FieldReadSpec("price", "");
    private static final FieldReadSpec STOCK_COL = new FieldReadSpec("stock", "");
    private static final FieldReadSpec CATEGORY_COL = new FieldReadSpec("category", "General");

    private static final RowErrorSpec INCONSISTENT_ROW = new RowErrorSpec("row", "CSV_INCONSISTENT_ROW",
            "Le nombre de valeurs ne correspond pas aux colonnes du fichier.");
    private static final RowErrorSpec DUPLICATE_ROW = new RowErrorSpec("row", "CSV_DUPLICATE_ROW",
            "Ce produit est déjà présent à l'identique dans ce fichier.");
    private static final RowErrorSpec INVALID_PRICE = new RowErrorSpec("price", "CSV_INVALID_PRICE",
            "Le prix doit être un nombre avec au maximum deux décimales, sans devise ni séparateurs ambigus.");
    private static final RowErrorSpec NEGATIVE_PRICE = new RowErrorSpec("price", "CSV_NEGATIVE_PRICE",
            "Le prix ne peut pas être négatif.");
    private static final RowErrorSpec PRICE_TOO_LARGE = new RowErrorSpec("price", "CSV_PRICE_TOO_LARGE",
            "Le prix dépasse la capacité autorisée (17 chiffres entiers et 2 décimales).");
    private static final RowErrorSpec INVALID_STOCK = new RowErrorSpec("stock", "CSV_INVALID_STOCK",
            "Le stock doit être un nombre entier supérieur ou égal à zéro.");
    private static final RowErrorSpec NEGATIVE_STOCK = new RowErrorSpec("stock", "CSV_NEGATIVE_STOCK",
            "Le stock ne peut pas être négatif.");
    private static final RowErrorSpec STOCK_TOO_LARGE = new RowErrorSpec("stock", "CSV_STOCK_TOO_LARGE",
            "Le stock ne peut pas dépasser 2 147 483 647 unités.");

    private CsvRowValidator() {}

    static PreparedImport validateAllRows(
            Iterator<CSVRecord> records,
            CsvAnalysisContext.DecodedCsv decoded,
            CsvAnalysisContext ctx) {
        var accumulator = new RowValidationAccumulator(decoded);
        while (records.hasNext()) {
            CSVRecord record = records.next();
            if (emptyRecord(record)) continue;
            accumulator.rowCount++;
            if (accumulator.rowCount > ProductCsvImportAnalyzer.MAX_ROWS) {
                return CsvHeaderDetector.failureWithHeaders(ctx, new CsvAnalysisContext.FailureDetail(
                        "CSV_TOO_MANY_ROWS",
                        "Ce fichier contient trop de lignes. Le maximum est de 10 000 produits.",
                        ctx.bom(), String.valueOf(ctx.delimiter())));
            }
            validateAndRecordRow(record, ctx, accumulator);
        }
        if (accumulator.errorCount > ProductCsvImportAnalyzer.MAX_ERROR_DETAILS) {
            ctx.warnings().add("Les 100 premières erreurs sont affichées. Corrigez le fichier complet avant de le réimporter.");
        }
        AnalysisResponse analysis = buildFinalAnalysis(ctx, accumulator);
        return new PreparedImport(analysis, List.copyOf(accumulator.validRows));
    }

    private static void validateAndRecordRow(CSVRecord record, CsvAnalysisContext ctx, RowValidationAccumulator acc) {
        int rowNumber = acc.physicalLines.at(record.getCharacterPosition());
        Map<String, Integer> mappings = ctx.selection().mappings();
        var fields = new ParsedRowFields(
                value(record, mappings, NAME_COL),
                value(record, mappings, DESC_COL),
                value(record, mappings, PRICE_COL),
                value(record, mappings, STOCK_COL),
                value(record, mappings, CATEGORY_COL));
        var target = new RowValidationTarget(rowNumber, fields, new ArrayList<>());
        if (record.size() != ctx.headers().size()) {
            target.addError(INCONSISTENT_ROW);
        }
        var parsedValues = parseAndValidateRowFields(target, ctx, acc);
        boolean ready = ctx.selection().readyToValidateRows();
        boolean valid = target.rowErrors().isEmpty() && ready;
        acc.recordOutcome(target, new RowOutcome(valid, ready, parsedValues));
    }

    private static ParsedAmounts parseAndValidateRowFields(
            RowValidationTarget target,
            CsvAnalysisContext ctx,
            RowValidationAccumulator acc) {
        if (!ctx.selection().readyToValidateRows()) return new ParsedAmounts(null, null);
        validateText(NAME_FIELD, target);
        validateText(CATEGORY_FIELD, target);
        BigDecimal price = parsePrice(target);
        Integer stock = parseStock(target);
        if (target.rowErrors().isEmpty()) {
            var fields = target.fields();
            var identity = new RowIdentity(
                    fields.name(), fields.description(), price.stripTrailingZeros(), stock, fields.category());
            if (!acc.distinctRows.add(identity)) {
                target.addError(DUPLICATE_ROW);
            }
        }
        return new ParsedAmounts(price, stock);
    }

    private static AnalysisResponse buildFinalAnalysis(CsvAnalysisContext ctx, RowValidationAccumulator acc) {
        OutcomeSummary summary = resolveOutcomeSummary(ctx, acc);
        return new AnalysisResponse(
                summary.status(), summary.code(), summary.message(), List.copyOf(ctx.headers()), ctx.detected(),
                ctx.selection().mappings(), CsvHeaderDetector.REQUIRED_FIELDS, ctx.selection().missingFields(),
                ctx.official(), ctx.selection().requiresConfirmation(), summary.canImport(), "UTF-8",
                ctx.bom(), String.valueOf(ctx.delimiter()), acc.rowCount, acc.validRows.size(), acc.invalidRows,
                List.copyOf(acc.preview), List.copyOf(acc.errors), List.copyOf(ctx.warnings()),
                CsvHeaderDetector.LIMITS);
    }

    private static OutcomeSummary resolveOutcomeSummary(CsvAnalysisContext ctx, RowValidationAccumulator acc) {
        if (acc.rowCount == 0) {
            return new OutcomeSummary("ERROR", "CSV_NO_DATA_ROWS",
                    "Le fichier utilise un format valide, mais aucun produit n'a été trouvé. Ajoutez au moins un produit avant de lancer l'import.",
                    false);
        }
        if (!ctx.selection().readyToValidateRows()) {
            return new OutcomeSummary("MAPPING_REQUIRED", "CSV_MAPPING_REQUIRED",
                    "Configurez ou confirmez les colonnes nécessaires avant de valider les produits.",
                    false);
        }
        if (acc.validRows.isEmpty()) {
            return new OutcomeSummary("ERROR", "CSV_NO_VALID_ROWS",
                    "Aucun produit valide n'a été trouvé. Corrigez les lignes indiquées avant de lancer l'import.",
                    false);
        }
        String message = acc.invalidRows == 0
                ? "Le fichier est prêt à être importé."
                : "Les produits valides peuvent être importés. Les lignes indiquées seront rejetées.";
        return new OutcomeSummary("READY_TO_IMPORT", "CSV_READY", message, true);
    }

    private static BigDecimal parsePrice(RowValidationTarget target) {
        String text = target.fields().priceText();
        // A decimal comma is accepted only with one or two decimal digits. Mixed separators,
        // currency text, exponent notation, and ambiguous thousands separators are rejected.
        if (text.length() > 64 || !PRICE.matcher(text).matches()) {
            target.addError(INVALID_PRICE);
            return null;
        }
        String normalized = text.replace(" ", "").replace("\u00a0", "").replace("\u202f", "").replace(',', '.');
        BigDecimal price = new BigDecimal(normalized);
        if (price.signum() < 0) {
            target.addError(NEGATIVE_PRICE);
            return null;
        }
        if (price.precision() - price.scale() > 17) {
            target.addError(PRICE_TOO_LARGE);
            return null;
        }
        return price;
    }

    private static Integer parseStock(RowValidationTarget target) {
        String text = target.fields().stockText();
        if (text.length() > 12 || !STOCK.matcher(text).matches()) {
            target.addError(INVALID_STOCK);
            return null;
        }
        try {
            int stock = Integer.parseInt(text);
            if (stock < 0) {
                target.addError(NEGATIVE_STOCK);
                return null;
            }
            return stock;
        } catch (NumberFormatException exception) {
            target.addError(STOCK_TOO_LARGE);
            return null;
        }
    }

    private static void validateText(TextFieldSpec spec, RowValidationTarget target) {
        String value = spec.extractor().apply(target.fields());
        String upperField = spec.field().toUpperCase(Locale.ROOT);
        if (spec.required() && isBlank(value)) {
            target.addError(new RowErrorSpec(spec.field(), "CSV_MISSING_" + upperField,
                    spec.label() + " est obligatoire."));
        } else if (value.codePointCount(0, value.length()) > spec.maxLength()) {
            target.addError(new RowErrorSpec(spec.field(), "CSV_" + upperField + "_TOO_LONG",
                    spec.label() + " ne peut pas dépasser " + spec.maxLength() + " caractères."));
        }
    }

    private static String value(CSVRecord record, Map<String, Integer> mappings, FieldReadSpec col) {
        Integer index = mappings.get(col.field());
        if (index == null || index >= record.size()) return col.fallback();
        String raw = record.get(index).replaceAll("(?U)^\\s+|\\s+$", "");
        return col.field().equals("category") && isBlank(raw) ? col.fallback() : raw;
    }

    static boolean emptyRecord(CSVRecord record) {
        for (String value : record) {
            if (!isBlank(value)) return false;
        }
        return true;
    }

    static boolean isBlank(String value) {
        return value.isBlank() || value.matches("(?U)\\s*");
    }

    private static String previewText(String value) {
        if (value.codePointCount(0, value.length()) <= ProductCsvImportAnalyzer.MAX_PREVIEW_CELL_CHARACTERS) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0,
                ProductCsvImportAnalyzer.MAX_PREVIEW_CELL_CHARACTERS - 1)) + "…";
    }

    private record TextFieldSpec(
            String field, int maxLength, boolean required, String label, Function<ParsedRowFields, String> extractor
    ) {}

    private record FieldReadSpec(String field, String fallback) {}

    private record RowErrorSpec(String field, String code, String message) {}

    private record ParsedRowFields(String name, String description, String priceText, String stockText, String category) {}

    private record RowValidationTarget(int rowNumber, ParsedRowFields fields, List<RowError> rowErrors) {
        void addError(RowErrorSpec spec) {
            rowErrors.add(new RowError(rowNumber, spec.field(), spec.code(), spec.message()));
        }
    }

    private record ParsedAmounts(BigDecimal price, Integer stock) {}

    private record RowOutcome(boolean valid, boolean readyToValidate, ParsedAmounts amounts) {}

    private record OutcomeSummary(String status, String code, String message, boolean canImport) {}

    private record RowIdentity(String name, String description, BigDecimal price, int stock, String category) {}

    private static final class RowValidationAccumulator {
        final List<CanonicalProductRow> validRows = new ArrayList<>();
        final List<PreviewRow> preview = new ArrayList<>();
        final List<RowError> errors = new ArrayList<>();
        final Set<RowIdentity> distinctRows = new HashSet<>();
        final PhysicalLines physicalLines;
        int rowCount;
        int invalidRows;
        int errorCount;

        RowValidationAccumulator(CsvAnalysisContext.DecodedCsv decoded) {
            this.physicalLines = new PhysicalLines(decoded);
        }

        void recordOutcome(RowValidationTarget target, RowOutcome outcome) {
            var fields = target.fields();
            if (outcome.valid()) {
                validRows.add(new CanonicalProductRow(
                        target.rowNumber(), fields.name(), fields.description(),
                        outcome.amounts().price(), outcome.amounts().stock(), fields.category()));
            } else if (outcome.readyToValidate()) {
                invalidRows++;
            }
            errorCount += target.rowErrors().size();
            appendBoundedErrors(target.rowErrors());
            appendPreviewIfNeeded(target, outcome);
        }

        private void appendBoundedErrors(List<RowError> rowErrors) {
            for (RowError error : rowErrors) {
                if (errors.size() < ProductCsvImportAnalyzer.MAX_ERROR_DETAILS) errors.add(error);
            }
        }

        private void appendPreviewIfNeeded(RowValidationTarget target, RowOutcome outcome) {
            if (preview.size() >= ProductCsvImportAnalyzer.PREVIEW_ROWS) return;
            var fields = target.fields();
            BigDecimal price = outcome.amounts().price();
            Integer stock = outcome.amounts().stock();
            preview.add(new PreviewRow(
                    target.rowNumber(),
                    previewText(fields.name()),
                    previewText(fields.description()),
                    previewText(price == null ? fields.priceText() : price.toPlainString()),
                    previewText(stock == null ? fields.stockText() : stock.toString()),
                    previewText(fields.category()),
                    outcome.valid(),
                    List.copyOf(target.rowErrors())));
        }
    }

    /** Counts physical CSV lines once as record positions advance, including quoted multiline cells. */
    private static final class PhysicalLines {
        private final String text;
        private int position;
        private int line = 1;

        private PhysicalLines(CsvAnalysisContext.DecodedCsv decoded) {
            this.text = decoded.text();
        }

        private int at(long targetPosition) {
            int target = (int) Math.min(targetPosition, text.length());
            while (position < target) {
                if (consumesLineBreak(position++)) line++;
            }
            return line;
        }

        private boolean consumesLineBreak(int index) {
            char current = text.charAt(index);
            if (current == '\n') return true;
            return current == '\r' && (index + 1 >= text.length() || text.charAt(index + 1) != '\n');
        }
    }
}
