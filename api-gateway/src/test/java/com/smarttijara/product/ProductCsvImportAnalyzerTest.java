package com.smarttijara.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static com.smarttijara.product.ProductCsvImportDTOs.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;

class ProductCsvImportAnalyzerTest {

    private final ProductCsvImportAnalyzer analyzer = new ProductCsvImportAnalyzer();

    @Test
    void officialTemplateIsTheSingleCanonicalHeaderAndPopulatedRowsRoundTrip() {
        String template = new String(ProductCsvImportAnalyzer.officialTemplateContent(), StandardCharsets.UTF_8);
        assertThat(template).isEqualTo("name,description,price,category,stock\n");
        PreparedImport prepared = prepare(template + "Café,Description,19.99,Boissons,0\n");
        assertThat(prepared.analysis().code()).isEqualTo("CSV_READY");
        assertThat(prepared.analysis().officialTemplate()).isTrue();
        assertThat(prepared.analysis().requiresConfirmation()).isFalse();
        assertThat(prepared.validRows()).singleElement().satisfies(product -> {
            assertThat(product.name()).isEqualTo("Café");
            assertThat(product.price()).isEqualByComparingTo("19.99");
            assertThat(product.stock()).isZero();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {",", ";", "\t"})
    void detectsAllSupportedDelimitersAndPreservesQuotedNames(String delimiter) {
        String csv = String.join(delimiter, "name", "price", "stock") + "\n"
                + String.join(delimiter, "\"Produit, arabe عربي\"", "1200.50", "2") + "\n";
        PreparedImport prepared = prepare(csv);
        assertThat(prepared.analysis().delimiter()).isEqualTo(delimiter);
        assertThat(prepared.analysis().canImport()).isTrue();
        assertThat(prepared.validRows().get(0).name()).isEqualTo("Produit, arabe عربي");
    }

    @Test
    void stripsUtf8BomAndPreservesOriginalHeadersForDisplay() {
        PreparedImport prepared = prepare("\ufeff Product_Name , PRIX , Stock_Quantity , Catégorie \r\n Produit ,42,0, Beauté \r\n");
        AnalysisResponse analysis = prepared.analysis();
        assertThat(analysis.encoding()).isEqualTo("UTF-8");
        assertThat(analysis.bom()).isTrue();
        assertThat(analysis.headers().get(0).original()).isEqualTo(" Product_Name ");
        assertThat(analysis.headers().get(0).normalized()).isEqualTo("product name");
        assertThat(analysis.canImport()).isTrue();
        assertThat(prepared.validRows().get(0).name()).isEqualTo("Produit");
        assertThat(prepared.validRows().get(0).category()).isEqualTo("Beauté");
    }

    @ParameterizedTest
    @MethodSource("headerAliases")
    void allKnownAliasesHaveHighConfidenceAndAreSelected(String field, String alias) {
        String name = field.equals("name") ? alias : "name";
        String price = field.equals("price") ? alias : "price";
        String stock = field.equals("stock") ? alias : "stock";
        String category = field.equals("category") ? alias : "category";
        String description = field.equals("description") ? alias : "description";
        AnalysisResponse analysis = prepare(String.join(",", name, price, stock, category, description)
                + "\nArticle,30.50,4,Général,Texte\n").analysis();
        assertThat(analysis.canImport()).as("%s -> %s", alias, field).isTrue();
        assertThat(analysis.detectedMappings().get(field).confidence()).isGreaterThanOrEqualTo(0.95);
        assertThat(analysis.detectedMappings().get(field).requiresConfirmation()).isFalse();
    }

    static Stream<Arguments> headerAliases() {
        Map<String, List<String>> aliases = Map.of(
                "name", List.of("name", "product name", "product_name", "product", "title", "product title", "nom", "nom produit", "nom_produit", "designation", "désignation", "article", "libelle", "libellé", "productName", "produit"),
                "price", List.of("price", "prix", "unit price", "unit_price", "selling price", "sale price", "retail price", "prix vente", "prix_vente", "prix public", "prix_public", "tarif", "unitprice", "sellingprice", "saleprice", "retailprice", "prixvente", "prixpublic"),
                "stock", List.of("stock", "stock quantity", "stock_quantity", "quantity", "qty", "inventory", "available stock", "available_quantity", "quantite", "quantité", "quantite stock", "stock disponible", "stockQuantity", "availablestock", "quantitestock", "stockdisponible"),
                "category", List.of("category", "categorie", "catégorie", "product category", "type", "family", "famille", "productcategory"),
                "description", List.of("description", "details", "product description", "description produit", "desc", "descriptionproduit")
        );
        return aliases.entrySet().stream().flatMap(entry -> entry.getValue().stream().map(alias -> Arguments.of(entry.getKey(), alias)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"prix_achat", "prixachat", "purchasePrice", "buyingprice", "cost_price"})
    void purchaseAndSellingPriceAlwaysRequireMerchantChoice(String purchaseHeader) {
        String csv = "produit," + purchaseHeader + ",prixvente,stock\nProduit,400,650,8\n";
        AnalysisResponse initial = prepare(csv).analysis();
        assertThat(initial.code()).isEqualTo("CSV_MAPPING_REQUIRED");
        assertThat(initial.requiresConfirmation()).isTrue();
        assertThat(initial.detectedMappings().get("price").sourceIndex()).isNull();
        assertThat(initial.detectedMappings().get("price").candidates()).containsExactly(2, 1);
        assertThat(initial.mappings()).doesNotContainKey("price");
        PreparedImport confirmed = analyzer.prepare(file(csv), Map.of("name", 0, "price", 2, "stock", 3));
        assertThat(confirmed.analysis().canImport()).isTrue();
        assertThat(confirmed.validRows().get(0).price()).isEqualByComparingTo("650");
    }

    @Test
    void purchasePriceAloneIsNotSilentlyAcceptedAsSellingPrice() {
        AnalysisResponse analysis = prepare("name,prix_achat,stock\nProduit,40,1\n").analysis();
        assertThat(analysis.canImport()).isFalse();
        assertThat(analysis.requiresConfirmation()).isTrue();
        assertThat(analysis.missingFields()).containsExactly("price");
        assertThat(analysis.detectedMappings().get("price").confidence()).isLessThan(0.95);
    }

    @ParameterizedTest
    @ValueSource(strings = {"available", "reserved", "reserved_quantity", "qty_reserved", "reservedstock", "stock_reserved", "qty_available"})
    void competingStockConceptsRequireMerchantChoice(String otherHeader) {
        String csv = "name,price,stock," + otherHeader + "\nProduit,10,8,3\n";
        AnalysisResponse analysis = prepare(csv).analysis();
        assertThat(analysis.canImport()).isFalse();
        assertThat(analysis.requiresConfirmation()).isTrue();
        assertThat(analysis.detectedMappings().get("stock").sourceIndex()).isNull();
        assertThat(analysis.detectedMappings().get("stock").candidates()).containsExactly(2, 3);
        assertThat(analyzer.prepare(file(csv), Map.of("name", 0, "price", 1, "stock", 2)).analysis().canImport()).isTrue();
    }

    @Test
    void duplicateHeadersStayIndexableAndRequireAnExplicitChoice() {
        String csv = "Name,Price,price,Stock\nProduit,100,150,3\n";
        AnalysisResponse initial = prepare(csv).analysis();
        assertThat(initial.headers()).hasSize(4);
        assertThat(initial.detectedMappings().get("price").candidates()).containsExactly(1, 2);
        assertThat(initial.canImport()).isFalse();
        PreparedImport prepared = analyzer.prepare(file(csv), Map.of("name", 0, "price", 2, "stock", 3));
        assertThat(prepared.validRows().get(0).price()).isEqualByComparingTo("150");
    }

    @Test
    void unknownAndPartiallyRecognizedFilesRemainConfigurable() {
        AnalysisResponse unknown = prepare("a,b,c\nProduit,10,3\n").analysis();
        assertThat(unknown.code()).isEqualTo("CSV_MAPPING_REQUIRED");
        assertThat(unknown.missingFields()).containsExactly("name", "price", "stock");
        assertThat(unknown.rowCount()).isOne();
        assertThat(unknown.preview()).hasSize(1);
        assertThat(analyzer.prepare(file("a,b,c\nProduit,10,3\n"), Map.of("name", 0, "price", 1, "stock", 2)).analysis().canImport()).isTrue();

        AnalysisResponse partial = prepare("product_name,prix,warehouse,categorie\nProduit,10,3,Beauté\n").analysis();
        assertThat(partial.missingFields()).containsExactly("stock");
        assertThat(partial.mappings()).containsEntry("name", 0).containsEntry("price", 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"name", "price", "stock"})
    void eachRequiredMissingColumnIsReported(String omitted) {
        List<String> fields = List.of("name", "price", "stock").stream().filter(field -> !field.equals(omitted)).toList();
        String row = fields.stream().map(field -> field.equals("name") ? "Produit" : "10").reduce((left, right) -> left + "," + right).orElseThrow();
        AnalysisResponse analysis = prepare(String.join(",", fields) + "\n" + row + "\n").analysis();
        assertThat(analysis.canImport()).isFalse();
        assertThat(analysis.missingFields()).containsExactly(omitted);
    }

    @Test
    void submittedMappingIsAuthoritativeAndCannotReuseOrInjectColumns() {
        String csv = "name,price,stock\nProduit,10,3\n";
        assertThat(analyzer.prepare(file(csv), Map.of("price", 1)).analysis().missingFields()).containsExactly("name", "stock");
        List<Map<String, Integer>> mappings = List.of(
                Map.of("name", 0, "price", 1, "stock", 1),
                Map.of("name", 0, "price", -1, "stock", 2),
                Map.of("name", 0, "price", 100, "stock", 2),
                Map.of("name", 0, "price", 1, "stock", 2, "sellerId", 0)
        );
        for (Map<String, Integer> mapping : mappings) {
            assertThat(analyzer.prepare(file(csv), mapping).analysis().code()).isEqualTo("CSV_INVALID_MAPPING");
        }
        Map<String, Integer> nullIndex = new HashMap<>();
        nullIndex.put("name", null);
        assertThat(analyzer.prepare(file(csv), nullIndex).analysis().code()).isEqualTo("CSV_INVALID_MAPPING");
        Map<String, Integer> nullField = new HashMap<>();
        nullField.put(null, 0);
        assertThat(analyzer.prepare(file(csv), nullField).analysis().code()).isEqualTo("CSV_INVALID_MAPPING");
    }

    @Test
    void columnIndicesDoNotAllowJacksonToCoerceStringsFractionsBooleansOrOverflow() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ImportOptions valid = mapper.readValue("{\"mappings\":{\"name\":0,\"price\":2,\"stock\":3}}", ImportOptions.class);
        assertThat(valid.mappings()).containsEntry("price", 2);
        for (String jsonIndex : List.of("2.9", "\"2\"", "true", "[]", "2147483648")) {
            assertThatThrownBy(() -> mapper.readValue("{\"mappings\":{\"price\":" + jsonIndex + "}}", ImportOptions.class))
                    .as(jsonIndex).isInstanceOf(JsonProcessingException.class);
        }
    }

    @Test
    void maliciousPriceMappingDoesNotBypassNumericValidation() {
        PreparedImport prepared = analyzer.prepare(file("name,description,stock\nProduit,Not a price,1\n"),
                Map.of("name", 0, "price", 1, "stock", 2));
        assertThat(prepared.analysis().code()).isEqualTo("CSV_NO_VALID_ROWS");
        assertThat(prepared.analysis().rowErrors()).extracting(RowError::code).contains("CSV_INVALID_PRICE");
        assertThat(prepared.validRows()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"1200", "1200.50", "1 200.50", "1\u00a0200,50", "1\u202f200.50", "0", "99999999999999999.99"})
    void normalizesOnlyTestedUnambiguousPriceFormats(String price) {
        PreparedImport prepared = prepare("name;price;stock\nProduit;" + price + ";0\n");
        assertThat(prepared.analysis().canImport()).as(price).isTrue();
        assertThat(prepared.validRows().get(0).price()).isNotNegative();
    }

    @ParameterizedTest
    @ValueSource(strings = {"NaN", "abc", "MAD 1.200,50", "1,200", "1.200,50", "1e3", "20.999", "-1", "100000000000000000", "", "1 20.50"})
    void invalidNegativeAmbiguousOrOversizedPriceNeverBecomesAValidRow(String price) {
        AnalysisResponse analysis = prepare("name;price;stock\nProduit;" + price + ";0\n").analysis();
        assertThat(analysis.code()).as(price).isEqualTo("CSV_NO_VALID_ROWS");
        assertThat(analysis.invalidRows()).isOne();
        assertThat(analysis.rowErrors()).anyMatch(error -> error.field().equals("price"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "1.5", "1,5", "2147483648", "abc", ""})
    void invalidNegativeOrOversizedStockNeverBecomesAValidRow(String stock) {
        AnalysisResponse analysis = prepare("name;price;stock\nProduit;10;" + stock + "\n").analysis();
        assertThat(analysis.code()).isEqualTo("CSV_NO_VALID_ROWS");
        assertThat(analysis.rowErrors()).anyMatch(error -> error.field().equals("stock"));
    }

    @Test
    void enforcesRealDatabaseTextConstraintsAndTrimsUnicodeWhitespace() {
        PreparedImport unicode = prepare("name,price,stock\n\u00a0Produit عربي\u00a0,0,0\n");
        assertThat(unicode.validRows().get(0).name()).isEqualTo("Produit عربي");
        assertThat(prepare("name,price,stock\n" + "😀".repeat(255) + ",0,0\n").analysis().canImport()).isTrue();
        assertThat(prepare("name,price,stock\n" + "a".repeat(256) + ",0,0\n").analysis().rowErrors()).extracting(RowError::code).contains("CSV_NAME_TOO_LONG");
        assertThat(prepare("name,price,stock,category\nProduit,0,0," + "a".repeat(256) + "\n").analysis().rowErrors()).extracting(RowError::code).contains("CSV_CATEGORY_TOO_LONG");
        assertThat(prepare("name,price,stock\n   ,10,0\n").analysis().rowErrors()).extracting(RowError::code).contains("CSV_MISSING_NAME");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " \r\n\t \n", "\u00a0\n", "\ufeff"})
    void emptyAndWhitespaceOnlyFilesHaveNoSuccessfulImport(String csv) {
        AnalysisResponse analysis = prepare(csv).analysis();
        assertThat(analysis.code()).isEqualTo("CSV_EMPTY");
        assertThat(analysis.canImport()).isFalse();
        assertThat(analysis.validRows()).isZero();
    }

    @Test
    void headerOnlyAndEmptyDataRecordsHaveNoProducts() {
        AnalysisResponse analysis = prepare("name,description,price,category,stock\n,,,,\n\n").analysis();
        assertThat(analysis.code()).isEqualTo("CSV_NO_DATA_ROWS");
        assertThat(analysis.officialTemplate()).isTrue();
        assertThat(analysis.canImport()).isFalse();
    }

    @Test
    void invalidUtf8AndNullBytesAreRejectedWithoutReplacementOrRawContent() {
        AnalysisResponse invalid = analyzer.analyze(new MockMultipartFile("file", "catalogue.csv", "text/csv", new byte[]{(byte) 0xe9}), null);
        assertThat(invalid.code()).isEqualTo("CSV_INVALID_ENCODING");
        assertThat(invalid.preview()).isEmpty();
        assertThat(prepare("name,price,stock\nProduit\0,10,1\n").analysis().code()).isEqualTo("CSV_INVALID_FORMAT");
    }

    @Test
    void malformedQuotesRejectTheFileButInconsistentRowsAreExplainedAndPartialRowsRemain() {
        assertThat(prepare("name,price,stock\n\"Unclosed,10,1\n").analysis().code()).isEqualTo("CSV_INVALID_FORMAT");
        PreparedImport partial = prepare("name,price,stock\nProduit,10,1\nInvalid,10,1,Extra\nMissing,10\n");
        assertThat(partial.analysis().canImport()).isTrue();
        assertThat(partial.analysis().validRows()).isOne();
        assertThat(partial.analysis().invalidRows()).isEqualTo(2);
        assertThat(partial.analysis().rowErrors()).extracting(RowError::code).contains("CSV_INCONSISTENT_ROW");
    }

    @Test
    void exactCanonicalDuplicateIsRejectedButDifferentSameNameProductIsNotInventedAsDuplicate() {
        PreparedImport prepared = prepare("name,price,stock\nProduit,10,1\nProduit,10.00,1\nProduit,20,1\n");
        assertThat(prepared.analysis().validRows()).isEqualTo(2);
        assertThat(prepared.analysis().invalidRows()).isOne();
        assertThat(prepared.analysis().rowErrors()).extracting(RowError::code).containsExactly("CSV_DUPLICATE_ROW");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ID", "productId", "internal_id", "uuid"})
    void genericTechnicalIdentifiersRemainIgnoredAndNeverPopulateInternalIds(String referenceHeader) {
        PreparedImport prepared = prepare(referenceHeader + ",Name,Price,Stock Quantity,Category\nMERCHANT-REF,Produit,10,0,General\n");
        assertThat(prepared.analysis().canImport()).isTrue();
        assertThat(prepared.analysis().mappings()).doesNotContainKeys("id", "sellerId", "externalId");
        assertThat(prepared.analysis().mappings()).doesNotContainKey("sku");
        assertThat(prepared.analysis().warnings()).anyMatch(warning -> warning.contains("identifiants externes sont ignorées"));
        assertThat(prepared.validRows().get(0).name()).isEqualTo("Produit");
    }

    @Test
    void previewIsBoundedWhileCanonicalDescriptionIsPreserved() {
        String description = "Texte عربي 😀 ".repeat(1000);
        PreparedImport prepared = prepare("name,description,price,category,stock\nProduit," + description + ",10,General,1\n");
        assertThat(prepared.validRows().get(0).description()).isEqualTo(description.trim());
        String preview = prepared.analysis().preview().get(0).description();
        assertThat(preview.codePointCount(0, preview.length())).isEqualTo(500);
        assertThat(preview).endsWith("…");
        assertThat(prepared.analysis().limits().previewCellCharacters()).isEqualTo(500);
        AnalysisResponse oversizedName = prepare("name,price,stock\n" + "a".repeat(100_000) + ",10,1\n").analysis();
        assertThat(oversizedName.preview().get(0).name()).hasSize(500);
        assertThat(oversizedName.rowErrors()).extracting(RowError::code).contains("CSV_NAME_TOO_LONG");
    }

    @Test
    void largeValidCsvHasTenPreviewRowsAndEveryRowIsValidated() {
        StringBuilder csv = new StringBuilder("name,price,stock\n");
        for (int index = 0; index < ProductCsvImportAnalyzer.MAX_ROWS; index++) {
            csv.append("Produit ").append(index).append(",10,0\n");
        }
        AnalysisResponse analysis = prepare(csv.toString()).analysis();
        assertThat(analysis.canImport()).isTrue();
        assertThat(analysis.rowCount()).isEqualTo(10_000);
        assertThat(analysis.validRows()).isEqualTo(10_000);
        assertThat(analysis.preview()).hasSize(10);
        csv.append("Produit extra,10,0\n");
        assertThat(prepare(csv.toString()).analysis().code()).isEqualTo("CSV_TOO_MANY_ROWS");
    }

    @Test
    void errorsAreBoundedWithoutLosingInvalidRowCountsAndNoSuccessForAllInvalidRows() {
        StringBuilder csv = new StringBuilder("name,price,stock\n");
        for (int index = 0; index < 120; index++) {
            csv.append("Produit ").append(index).append(",BAD,0\n");
        }
        AnalysisResponse analysis = prepare(csv.toString()).analysis();
        assertThat(analysis.code()).isEqualTo("CSV_NO_VALID_ROWS");
        assertThat(analysis.rowCount()).isEqualTo(120);
        assertThat(analysis.invalidRows()).isEqualTo(120);
        assertThat(analysis.rowErrors()).hasSize(100);
        assertThat(analysis.warnings()).anyMatch(warning -> warning.contains("100 premières erreurs"));
    }

    @Test
    void uploadAndColumnLimitsAreCheckedBeforeReturningAnyImportableRows() {
        MockMultipartFile oversized = new MockMultipartFile("file", "large.csv", "text/csv", new byte[ProductCsvImportAnalyzer.MAX_FILE_SIZE_BYTES + 1]);
        assertThat(analyzer.analyze(oversized, null).code()).isEqualTo("CSV_FILE_TOO_LARGE");
        String headers = Stream.generate(() -> "column").limit(101).reduce((left, right) -> left + "," + right).orElseThrow();
        assertThat(prepare(headers + "\n").analysis().code()).isEqualTo("CSV_TOO_MANY_COLUMNS");
        assertThat(prepare("name,price,stock\n" + ",".repeat(100_000) + "\n").analysis().code()).isEqualTo("CSV_TOO_MANY_COLUMNS");
        assertThat(prepare("name,price,stock\n\"" + ",".repeat(1000) + "\",10,0\n").analysis().code()).isEqualTo("CSV_NO_VALID_ROWS");
        assertThat(prepare("😀".repeat(1001) + ",price,stock\nProduit,10,0\n").analysis().code()).isEqualTo("CSV_INVALID_SCHEMA");
    }

    @Test
    void multilineQuotedRecordsReportPhysicalSourceLineNumbers() {
        PreparedImport prepared = prepare("name,description,price,category,stock\r\n"
                + "Produit,\"Description\r\nsur deux lignes\",10,General,0\r\n"
                + "Invalide,,BAD,General,0\r\n");
        assertThat(prepared.analysis().rowErrors().get(0).rowNumber()).isEqualTo(4);
        assertThat(prepared.validRows().get(0).rowNumber()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n"})
    void blankPhysicalLinesBeforeARecordDoNotShiftTheReportedErrorLine(String newline) {
        PreparedImport prepared = prepare("name,price,stock" + newline + newline + " \t " + newline + "Bad,-1,2" + newline);
        assertThat(prepared.analysis().rowErrors().get(0).rowNumber()).isEqualTo(4);
    }

    @Test
    void blankLinesAfterAMultilineRecordStillReportTheActualPhysicalErrorLine() {
        PreparedImport prepared = prepare("name,description,price,category,stock\r\n"
                + "Produit,\"Description\r\nsur deux lignes\",10,General,0\r\n"
                + "\r\n\r\nInvalide,,BAD,General,0\r\n");
        assertThat(prepared.analysis().rowErrors().get(0).rowNumber()).isEqualTo(6);
        assertThat(prepared.validRows().get(0).rowNumber()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"sku", "SKU / Référence", "product_sku", "reference", "référence", "ref",
            "product_reference", "external_id", "article_code", "code_article"})
    void extraBusinessIdentifierColumnsDoNotAffectProductMappingOrValidation(String header) {
        PreparedImport prepared = prepare(header + ",name,price,stock\nIGNORED-001,Produit,10,2\nIGNORED-001,Autre,20,3\n");
        assertThat(prepared.analysis().canImport()).isTrue();
        assertThat(prepared.analysis().requiresConfirmation()).isFalse();
        assertThat(prepared.analysis().validRows()).isEqualTo(2);
        assertThat(prepared.analysis().mappings()).containsOnlyKeys("name", "price", "stock");
        assertThat(prepared.analysis().detectedMappings()).containsOnlyKeys("name", "price", "stock");
        assertThat(prepared.validRows()).extracting(CanonicalProductRow::name).containsExactly("Produit", "Autre");
        assertThat(prepared.analysis().warnings()).noneMatch(warning -> warning.contains("SKU") || warning.contains("mises à jour"));
    }

    @Test
    void unsupportedBusinessIdentifierMappingIsRejected() {
        String csv = "sku,name,price,stock\nREF-001,Produit,10,2\n";
        AnalysisResponse analysis = analyzer.prepare(file(csv), Map.of("sku", 0, "name", 1, "price", 2, "stock", 3)).analysis();
        assertThat(analysis.code()).isEqualTo("CSV_INVALID_MAPPING");
        assertThat(analysis.canImport()).isFalse();
    }

    @Test
    void duplicateDetectionUsesOnlyTheImportedCanonicalProductFields() {
        PreparedImport prepared = prepare("name,price,stock,sku\nProduit,10,1,IGNORED-A\nProduit,10.00,1,IGNORED-B\n");
        assertThat(prepared.analysis().validRows()).isOne();
        assertThat(prepared.analysis().invalidRows()).isOne();
        assertThat(prepared.analysis().rowErrors()).extracting(RowError::code).containsExactly("CSV_DUPLICATE_ROW");
        assertThat(prepared.validRows().get(0).rowNumber()).isEqualTo(2);
    }

    @Test
    void publicImportRecordsContainNoCatalogIdentityOrUpsertFields() {
        for (Class<?> type : List.of(PreviewRow.class, AnalysisResponse.class, CanonicalProductRow.class,
                PreparedImport.class, ImportResponse.class)) {
            assertThat(java.util.Arrays.stream(type.getRecordComponents()).map(java.lang.reflect.RecordComponent::getName).toList())
                    .doesNotContain("sku", "action", "createdCount", "updatedCount", "rowsWithoutSku", "allRowSkus", "rejectedCount");
        }
        assertThat(PreviewRow.class.getRecordComponents()).hasSize(8);
        assertThat(CanonicalProductRow.class.getRecordComponents()).hasSize(6);
        assertThat(PreparedImport.class.getRecordComponents()).hasSize(2);
        assertThat(ImportResponse.class.getRecordComponents()).hasSize(8);
    }

    @Test
    void tenantColumnsAreIgnoredAndCannotBeMappedToCanonicalProductFields() {
        String csv = "name,price,stock,sellerId,tenant_id\nProduit,10,2,OTHER-SELLER,OTHER-TENANT\n";
        PreparedImport prepared = prepare(csv);
        assertThat(prepared.analysis().canImport()).isTrue();
        assertThat(prepared.analysis().warnings()).anyMatch(warning -> warning.contains("ne déterminent jamais la propriété"));
        assertThat(analyzer.prepare(file(csv), Map.of("name", 0, "price", 1, "stock", 2, "sellerId", 3)).analysis().code()).isEqualTo("CSV_INVALID_MAPPING");
        for (String field : List.of("name", "price", "stock", "category", "description")) {
            Map<String, Integer> mappings = new HashMap<>(Map.of("name", 0, "price", 1, "stock", 2));
            mappings.put(field, 3);
            assertThat(analyzer.prepare(file(csv), mappings).analysis().code()).as(field + " mapped to sellerId").isEqualTo("CSV_INVALID_MAPPING");
            mappings.put(field, 4);
            assertThat(analyzer.prepare(file(csv), mappings).analysis().code()).as(field + " mapped to tenant_id").isEqualTo("CSV_INVALID_MAPPING");
        }
    }

    private PreparedImport prepare(String csv) {
        return analyzer.prepare(file(csv), null);
    }

    private static MockMultipartFile file(String csv) {
        return new MockMultipartFile("file", "catalogue.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
    }
}
