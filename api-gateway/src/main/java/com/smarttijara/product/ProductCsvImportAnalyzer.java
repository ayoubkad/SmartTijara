package com.smarttijara.product;

import static com.smarttijara.product.ProductCsvImportDTOs.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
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
import java.util.regex.Pattern;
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

    private static final List<String> REQUIRED_FIELDS = List.of("name", "price", "stock");
    private static final List<String> FIELDS = List.of("name", "price", "stock", "category", "description");
    private static final List<String> OFFICIAL_HEADERS = List.of("name", "description", "price", "category", "stock");
    private static final Limits LIMITS = new Limits(MAX_FILE_SIZE_BYTES, MAX_ROWS, MAX_COLUMNS, PREVIEW_ROWS, MAX_ERROR_DETAILS, MAX_PREVIEW_CELL_CHARACTERS, MAX_HEADER_CHARACTERS);
    private static final Pattern PRICE = Pattern.compile("[+-]?(?:[0-9]+|[0-9]{1,3}(?:[ \\u00a0\\u202f][0-9]{3})+)(?:[.,][0-9]{1,2})?");
    private static final Pattern STOCK = Pattern.compile("[+-]?[0-9]+");
    private static final Map<String, Set<String>> ALIASES = aliases();
    private static final Set<String> EXTERNAL_ID_HEADERS = aliasSet("id", "product id", "internal id", "uuid",
            "reference", "ref", "product reference", "reference produit", "external id", "article code", "code article");
    private static final Set<String> TENANT_ALIASES = aliasSet("seller id", "tenant id", "seller uuid", "tenant uuid");
    private static final Set<String> PURCHASE_PRICE_ALIASES = aliasSet("prix achat", "purchase price", "buying price", "cost price", "cost", "cout");
    private static final Set<String> OTHER_STOCK_ALIASES = aliasSet("available", "reserved", "reserve", "reserved quantity", "quantity reserved",
            "quantite reservee", "reserved stock", "stock reserved", "qty reserved", "qty available", "available qty");

    public static byte[] officialTemplateContent() {
        return (String.join(",", OFFICIAL_HEADERS) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    public AnalysisResponse analyze(MultipartFile file, Map<String, Integer> mappings) {
        return prepare(file, mappings).analysis();
    }

    public PreparedImport prepare(MultipartFile file, Map<String, Integer> submittedMappings) {
        if (file == null || file.isEmpty()) {
            return failure("CSV_EMPTY", "Le fichier CSV est vide. Ajoutez vos produits puis réessayez.", false, ",");
        }
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            return failure("CSV_FILE_TOO_LARGE", "Ce fichier dépasse la taille maximale de 10 Mo.", false, ",");
        }

        final String text;
        final boolean bom;
        try (InputStream stream = file.getInputStream()) {
            byte[] bytes = stream.readNBytes(MAX_FILE_SIZE_BYTES + 1);
            if (bytes.length > MAX_FILE_SIZE_BYTES) {
                return failure("CSV_FILE_TOO_LARGE", "Ce fichier dépasse la taille maximale de 10 Mo.", false, ",");
            }
            bom = bytes.length >= 3 && bytes[0] == (byte) 0xef && bytes[1] == (byte) 0xbb && bytes[2] == (byte) 0xbf;
            int offset = bom ? 3 : 0;
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset)).toString();
        } catch (CharacterCodingException exception) {
            return failure("CSV_INVALID_ENCODING", "L'encodage du fichier n'est pas UTF-8. Enregistrez-le en CSV UTF-8 puis réessayez.", false, ",");
        } catch (IOException exception) {
            return failure("CSV_IMPORT_FAILED", "Le fichier CSV n'a pas pu être lu. Choisissez-le à nouveau puis réessayez.", false, ",");
        }

        if (isBlank(text)) {
            return failure("CSV_EMPTY", "Le fichier CSV est vide. Ajoutez vos produits puis réessayez.", bom, ",");
        }
        if (text.indexOf('\0') >= 0) {
            return failure("CSV_INVALID_FORMAT", "Le fichier contient des caractères non pris en charge. Enregistrez-le en CSV UTF-8.", bom, ",");
        }

        char delimiter = detectDelimiter(text);
        if (hasTooManyColumns(text, delimiter)) {
            return failure("CSV_TOO_MANY_COLUMNS", "Ce fichier contient trop de colonnes. Le maximum est de 100 colonnes.", bom, String.valueOf(delimiter));
        }
        try (CSVParser parser = new CSVParser(new StringReader(text), CSVFormat.DEFAULT.builder()
                .setDelimiter(delimiter)
                .setTrim(false)
                // Keep empty records until our own skip step so record positions refer to
                // their actual physical start, including blank lines before a data row.
                .setIgnoreEmptyLines(false)
                .build())) {
            Iterator<CSVRecord> records = parser.iterator();
            CSVRecord header = null;
            while (records.hasNext()) {
                CSVRecord candidate = records.next();
                if (!emptyRecord(candidate)) {
                    header = candidate;
                    break;
                }
            }
            if (header == null) {
                return failure("CSV_EMPTY", "Le fichier CSV est vide. Ajoutez vos produits puis réessayez.", bom, String.valueOf(delimiter));
            }
            if (header.size() > MAX_COLUMNS) {
                return failure("CSV_TOO_MANY_COLUMNS", "Ce fichier contient trop de colonnes. Le maximum est de 100 colonnes.", bom, String.valueOf(delimiter));
            }

            List<CsvHeader> headers = new ArrayList<>();
            for (int index = 0; index < header.size(); index++) {
                String original = header.get(index).replace("\ufeff", "");
                if (original.codePointCount(0, original.length()) > MAX_HEADER_CHARACTERS) {
                    return failure("CSV_INVALID_SCHEMA", "Les noms de colonnes sont trop longs. Le maximum est de 1 000 caractères par colonne.", bom, String.valueOf(delimiter));
                }
                headers.add(new CsvHeader(index, original, normalizeHeader(original)));
            }
            Map<String, DetectedMapping> detected = detectMappings(headers);
            List<String> normalizedHeaders = headers.stream().map(CsvHeader::normalized).toList();
            boolean official = normalizedHeaders.equals(OFFICIAL_HEADERS);
            MappingSelection selection = selectMappings(headers, detected, submittedMappings);
            if (selection.error() != null) {
                return failureWithHeaders("CSV_INVALID_MAPPING", selection.error(), bom, delimiter, headers, detected, official);
            }
            List<String> warnings = new ArrayList<>();
            if (headers.stream().anyMatch(column -> EXTERNAL_ID_HEADERS.contains(column.normalized()))) {
                warnings.add("Les colonnes d’identifiants externes sont ignorées. Les produits reçoivent leur propre identifiant SmartTijara.");
            }
            if (headers.stream().anyMatch(column -> TENANT_ALIASES.contains(column.normalized()))) {
                warnings.add("Les colonnes vendeur ou tenant ne déterminent jamais la propriété des produits. Le catalogue est celui du vendeur connecté.");
            }

            List<CanonicalProductRow> validRows = new ArrayList<>();
            List<PreviewRow> preview = new ArrayList<>();
            List<RowError> errors = new ArrayList<>();
            Set<RowIdentity> distinctRows = new HashSet<>();
            int rowCount = 0;
            int invalidRows = 0;
            int errorCount = 0;
            PhysicalLines physicalLines = new PhysicalLines(text);
            while (records.hasNext()) {
                CSVRecord record = records.next();
                if (emptyRecord(record)) {
                    continue;
                }
                rowCount++;
                if (rowCount > MAX_ROWS) {
                    return failureWithHeaders("CSV_TOO_MANY_ROWS", "Ce fichier contient trop de lignes. Le maximum est de 10 000 produits.", bom, delimiter, headers, detected, official);
                }
                int rowNumber = physicalLines.at(record.getCharacterPosition());
                String name = value(record, selection.mappings(), "name", "");
                String description = value(record, selection.mappings(), "description", "");
                String priceText = value(record, selection.mappings(), "price", "");
                String stockText = value(record, selection.mappings(), "stock", "");
                String category = value(record, selection.mappings(), "category", "General");
                List<RowError> rowErrors = new ArrayList<>();
                BigDecimal price = null;
                Integer stock = null;

                if (record.size() != headers.size()) {
                    rowErrors.add(error(rowNumber, "row", "CSV_INCONSISTENT_ROW", "Le nombre de valeurs ne correspond pas aux colonnes du fichier."));
                }
                if (selection.missingFields().isEmpty() && !selection.requiresConfirmation()) {
                    validateText(rowErrors, rowNumber, "name", name, 255, true, "Le nom du produit");
                    validateText(rowErrors, rowNumber, "category", category, 255, false, "La catégorie");
                    price = parsePrice(priceText, rowNumber, rowErrors);
                    stock = parseStock(stockText, rowNumber, rowErrors);
                    if (rowErrors.isEmpty()) {
                        RowIdentity identity = new RowIdentity(name, description, price.stripTrailingZeros(), stock, category);
                        if (!distinctRows.add(identity)) {
                            rowErrors.add(error(rowNumber, "row", "CSV_DUPLICATE_ROW", "Ce produit est déjà présent à l'identique dans ce fichier."));
                        }
                    }
                }

                boolean valid = rowErrors.isEmpty() && selection.missingFields().isEmpty() && !selection.requiresConfirmation();
                if (valid) {
                    validRows.add(new CanonicalProductRow(rowNumber, name, description, price, stock, category));
                } else if (selection.missingFields().isEmpty() && !selection.requiresConfirmation()) {
                    invalidRows++;
                }
                errorCount += rowErrors.size();
                for (RowError error : rowErrors) {
                    if (errors.size() < MAX_ERROR_DETAILS) {
                        errors.add(error);
                    }
                }
                if (preview.size() < PREVIEW_ROWS) {
                    preview.add(new PreviewRow(rowNumber, previewText(name), previewText(description),
                            previewText(price == null ? priceText : price.toPlainString()),
                            previewText(stock == null ? stockText : stock.toString()), previewText(category), valid, List.copyOf(rowErrors)));
                }
            }
            if (errorCount > MAX_ERROR_DETAILS) {
                warnings.add("Les 100 premières erreurs sont affichées. Corrigez le fichier complet avant de le réimporter.");
            }

            String code;
            String status;
            String message;
            boolean canImport = false;
            if (rowCount == 0) {
                code = "CSV_NO_DATA_ROWS";
                status = "ERROR";
                message = "Le fichier utilise un format valide, mais aucun produit n'a été trouvé. Ajoutez au moins un produit avant de lancer l'import.";
            } else if (!selection.missingFields().isEmpty() || selection.requiresConfirmation()) {
                code = "CSV_MAPPING_REQUIRED";
                status = "MAPPING_REQUIRED";
                message = "Configurez ou confirmez les colonnes nécessaires avant de valider les produits.";
            } else if (validRows.isEmpty()) {
                code = "CSV_NO_VALID_ROWS";
                status = "ERROR";
                message = "Aucun produit valide n'a été trouvé. Corrigez les lignes indiquées avant de lancer l'import.";
            } else {
                code = "CSV_READY";
                status = "READY_TO_IMPORT";
                message = invalidRows == 0 ? "Le fichier est prêt à être importé." : "Les produits valides peuvent être importés. Les lignes indiquées seront rejetées.";
                canImport = true;
            }
            AnalysisResponse analysis = new AnalysisResponse(status, code, message, List.copyOf(headers), detected,
                    selection.mappings(), REQUIRED_FIELDS, selection.missingFields(), official, selection.requiresConfirmation(),
                    canImport, "UTF-8", bom, String.valueOf(delimiter), rowCount, validRows.size(), invalidRows,
                    List.copyOf(preview), List.copyOf(errors), List.copyOf(warnings), LIMITS);
            return new PreparedImport(analysis, List.copyOf(validRows));
        } catch (IOException | UncheckedIOException | IllegalStateException exception) {
            return failure("CSV_INVALID_FORMAT", "Le fichier CSV est mal formé. Vérifiez les guillemets et les séparateurs puis réessayez.", bom, String.valueOf(delimiter));
        }
    }

    public static String normalizeHeader(String value) {
        String normalized = Normalizer.normalize(value.replace("\ufeff", ""), Normalizer.Form.NFKD);
        return normalized.replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT)
                .replace('_', ' ')
                .replace('-', ' ')
                .replaceAll("(?U)\\s+", " ")
                .trim();
    }

    private static Map<String, DetectedMapping> detectMappings(List<CsvHeader> headers) {
        Map<String, DetectedMapping> detected = new LinkedHashMap<>();
        for (String field : FIELDS) {
            List<Candidate> candidates = new ArrayList<>();
            for (CsvHeader header : headers) {
                String normalized = header.normalized();
                double confidence = 0;
                if (normalized.equals(field)) {
                    confidence = 1.0;
                } else if (ALIASES.get(field).contains(normalized)) {
                    confidence = 0.95;
                } else if (!normalized.isEmpty() && ALIASES.get(field).stream().anyMatch(alias -> alias.replace(" ", "").equals(normalized.replace(" ", "")))) {
                    confidence = 0.85;
                } else if (field.equals("price") && (PURCHASE_PRICE_ALIASES.contains(normalized)
                        || normalized.equals("prix public ttc") || normalized.equals("prix vente ttc"))) {
                    confidence = PURCHASE_PRICE_ALIASES.contains(normalized) ? 0.6 : 0.85;
                } else if (field.equals("stock") && OTHER_STOCK_ALIASES.contains(normalized)) {
                    confidence = 0.8;
                }
                if (confidence > 0) {
                    candidates.add(new Candidate(header.index(), confidence));
                }
            }
            if (!candidates.isEmpty()) {
                candidates.sort((left, right) -> Double.compare(right.confidence(), left.confidence()));
                Candidate best = candidates.get(0);
                boolean requiresConfirmation = candidates.size() != 1 || best.confidence() < 0.95;
                // Competing business concepts always require the merchant's choice, even if
                // one of the column names is an exact canonical match.
                Integer selected = requiresConfirmation ? null : best.index();
                detected.put(field, new DetectedMapping(selected, best.confidence(), requiresConfirmation,
                        candidates.stream().map(Candidate::index).toList()));
            }
        }
        return Collections.unmodifiableMap(detected);
    }

    private static MappingSelection selectMappings(List<CsvHeader> headers, Map<String, DetectedMapping> detected,
                                                   Map<String, Integer> submittedMappings) {
        Map<String, Integer> mappings = new LinkedHashMap<>();
        if (submittedMappings == null) {
            detected.forEach((field, detection) -> {
                if (detection.sourceIndex() != null) {
                    mappings.put(field, detection.sourceIndex());
                }
            });
        } else {
            if (submittedMappings.size() > FIELDS.size()) {
                return new MappingSelection(Map.of(), REQUIRED_FIELDS, false, "La configuration contient des champs non pris en charge.");
            }
            Set<Integer> selectedIndices = new HashSet<>();
            for (Map.Entry<String, Integer> entry : submittedMappings.entrySet()) {
                String field = entry.getKey();
                Integer index = entry.getValue();
                if (field == null || !FIELDS.contains(field) || index == null || index < 0 || index >= headers.size()) {
                    return new MappingSelection(Map.of(), REQUIRED_FIELDS, false, "La configuration des colonnes n'est pas valide. Sélectionnez une colonne existante pour chaque champ.");
                }
                if (TENANT_ALIASES.contains(headers.get(index).normalized())) {
                    return new MappingSelection(Map.of(), REQUIRED_FIELDS, false,
                            "Les colonnes vendeur ou tenant sont ignorées et ne peuvent pas être utilisées pour les champs produit.");
                }
                if (!selectedIndices.add(index)) {
                    return new MappingSelection(Map.of(), REQUIRED_FIELDS, false, "Une même colonne CSV ne peut pas être utilisée pour plusieurs champs.");
                }
                mappings.put(field, index);
            }
        }
        List<String> missingFields = REQUIRED_FIELDS.stream().filter(field -> !mappings.containsKey(field)).toList();
        boolean requiresConfirmation = detected.entrySet().stream().anyMatch(entry -> entry.getValue().requiresConfirmation()
                && (submittedMappings == null || (REQUIRED_FIELDS.contains(entry.getKey()) && !submittedMappings.containsKey(entry.getKey()))));
        return new MappingSelection(Collections.unmodifiableMap(mappings), missingFields, requiresConfirmation, null);
    }

    private static BigDecimal parsePrice(String text, int rowNumber, List<RowError> errors) {
        // A decimal comma is accepted only with one or two decimal digits. Mixed separators,
        // currency text, exponent notation, and ambiguous thousands separators are rejected.
        if (text.length() > 64 || !PRICE.matcher(text).matches()) {
            errors.add(error(rowNumber, "price", "CSV_INVALID_PRICE", "Le prix doit être un nombre avec au maximum deux décimales, sans devise ni séparateurs ambigus."));
            return null;
        }
        String normalized = text.replace(" ", "").replace("\u00a0", "").replace("\u202f", "").replace(',', '.');
        BigDecimal price = new BigDecimal(normalized);
        if (price.signum() < 0) {
            errors.add(error(rowNumber, "price", "CSV_NEGATIVE_PRICE", "Le prix ne peut pas être négatif."));
            return null;
        }
        if (price.precision() - price.scale() > 17) {
            errors.add(error(rowNumber, "price", "CSV_PRICE_TOO_LARGE", "Le prix dépasse la capacité autorisée (17 chiffres entiers et 2 décimales)."));
            return null;
        }
        return price;
    }

    private static Integer parseStock(String text, int rowNumber, List<RowError> errors) {
        if (text.length() > 12 || !STOCK.matcher(text).matches()) {
            errors.add(error(rowNumber, "stock", "CSV_INVALID_STOCK", "Le stock doit être un nombre entier supérieur ou égal à zéro."));
            return null;
        }
        try {
            int stock = Integer.parseInt(text);
            if (stock < 0) {
                errors.add(error(rowNumber, "stock", "CSV_NEGATIVE_STOCK", "Le stock ne peut pas être négatif."));
                return null;
            }
            return stock;
        } catch (NumberFormatException exception) {
            errors.add(error(rowNumber, "stock", "CSV_STOCK_TOO_LARGE", "Le stock ne peut pas dépasser 2 147 483 647 unités."));
            return null;
        }
    }

    private static void validateText(List<RowError> errors, int rowNumber, String field, String value,
                                     int maxLength, boolean required, String label) {
        if (required && isBlank(value)) {
            errors.add(error(rowNumber, field, "CSV_MISSING_" + field.toUpperCase(Locale.ROOT), label + " est obligatoire."));
        } else if (value.codePointCount(0, value.length()) > maxLength) {
            errors.add(error(rowNumber, field, "CSV_" + field.toUpperCase(Locale.ROOT) + "_TOO_LONG", label + " ne peut pas dépasser " + maxLength + " caractères."));
        }
    }

    private static String value(CSVRecord record, Map<String, Integer> mappings, String field, String fallback) {
        Integer index = mappings.get(field);
        if (index == null || index >= record.size()) {
            return fallback;
        }
        String value = record.get(index).replaceAll("(?U)^\\s+|\\s+$", "");
        return field.equals("category") && isBlank(value) ? fallback : value;
    }

    private static boolean emptyRecord(CSVRecord record) {
        for (String value : record) {
            if (!isBlank(value)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isBlank(String value) {
        return value.isBlank() || value.matches("(?U)\\s*");
    }

    private static RowError error(int rowNumber, String field, String code, String message) {
        return new RowError(rowNumber, field, code, message);
    }

    private static String previewText(String value) {
        if (value.codePointCount(0, value.length()) <= MAX_PREVIEW_CELL_CHARACTERS) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, MAX_PREVIEW_CELL_CHARACTERS - 1)) + "…";
    }

    private static PreparedImport failure(String code, String message, boolean bom, String delimiter) {
        return new PreparedImport(new AnalysisResponse("ERROR", code, message, List.of(), Map.of(), Map.of(), REQUIRED_FIELDS,
                REQUIRED_FIELDS, false, false, false, "UTF-8", bom, delimiter, 0, 0, 0, List.of(), List.of(), List.of(), LIMITS), List.of());
    }

    private static PreparedImport failureWithHeaders(String code, String message, boolean bom, char delimiter,
                                                     List<CsvHeader> headers, Map<String, DetectedMapping> detected, boolean official) {
        return new PreparedImport(new AnalysisResponse("ERROR", code, message, List.copyOf(headers), detected, Map.of(), REQUIRED_FIELDS,
                REQUIRED_FIELDS, official, false, false, "UTF-8", bom, String.valueOf(delimiter), 0, 0, 0, List.of(), List.of(), List.of(), LIMITS), List.of());
    }

    private static char detectDelimiter(String text) {
        char[] delimiters = {',', ';', '\t'};
        int[] counts = new int[delimiters.length];
        boolean quoted = false;
        boolean hasText = false;
        for (int index = 0; index < text.length(); index++) {
            char current = text.charAt(index);
            if (current == '"') {
                if (quoted && index + 1 < text.length() && text.charAt(index + 1) == '"') {
                    index++;
                } else {
                    quoted = !quoted;
                }
                hasText = true;
            } else if (!quoted && (current == '\n' || current == '\r')) {
                if (hasText) {
                    break;
                }
            } else {
                if (!Character.isWhitespace(current)) {
                    hasText = true;
                }
                if (!quoted) {
                    for (int candidate = 0; candidate < delimiters.length; candidate++) {
                        if (current == delimiters[candidate]) {
                            counts[candidate]++;
                        }
                    }
                }
            }
        }
        int best = 0;
        for (int candidate = 1; candidate < counts.length; candidate++) {
            if (counts[candidate] > counts[best]) {
                best = candidate;
            }
        }
        return delimiters[best];
    }

    /** Rejects excessive columns before Commons CSV can allocate an unbounded record array. */
    private static boolean hasTooManyColumns(String text, char delimiter) {
        int columns = 1;
        boolean quoted = false;
        boolean fieldStart = true;
        for (int index = 0; index < text.length(); index++) {
            char current = text.charAt(index);
            if (quoted) {
                if (current == '"') {
                    if (index + 1 < text.length() && text.charAt(index + 1) == '"') {
                        index++;
                    } else {
                        quoted = false;
                    }
                }
            } else if (current == '"' && fieldStart) {
                quoted = true;
                fieldStart = false;
            } else if (current == delimiter) {
                if (++columns > MAX_COLUMNS) {
                    return true;
                }
                fieldStart = true;
            } else if (current == '\n' || current == '\r') {
                columns = 1;
                fieldStart = true;
            } else {
                fieldStart = false;
            }
        }
        return false;
    }

    private static Map<String, Set<String>> aliases() {
        Map<String, Set<String>> aliases = new HashMap<>();
        aliases.put("name", aliasSet("name", "product name", "product", "title", "product title", "nom", "nom produit", "produit", "designation", "article", "libelle"));
        aliases.put("price", aliasSet("price", "prix", "unit price", "selling price", "sale price", "retail price", "prix vente", "prix public", "tarif"));
        aliases.put("stock", aliasSet("stock", "stock quantity", "quantity", "qty", "inventory", "available stock", "available quantity", "quantite", "quantite stock", "stock disponible"));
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

    private record Candidate(int index, double confidence) {
    }

    private record MappingSelection(Map<String, Integer> mappings, List<String> missingFields,
                                    boolean requiresConfirmation, String error) {
    }

    private record RowIdentity(String name, String description, BigDecimal price, int stock, String category) {
    }

    /** Counts physical CSV lines once as record positions advance, including quoted multiline cells. */
    private static final class PhysicalLines {
        private final String text;
        private int position;
        private int line = 1;

        private PhysicalLines(String text) {
            this.text = text;
        }

        private int at(long targetPosition) {
            int target = (int) Math.min(targetPosition, text.length());
            while (position < target) {
                char current = text.charAt(position++);
                if (current == '\n' || (current == '\r' && (position >= text.length() || text.charAt(position) != '\n'))) {
                    line++;
                }
            }
            return line;
        }
    }
}
