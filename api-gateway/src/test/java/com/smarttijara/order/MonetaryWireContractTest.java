package com.smarttijara.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Real Java serialization -> real Python quote/order adapter -> actual Java BigDecimal DTO. */
class MonetaryWireContractTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @ParameterizedTest
    @ValueSource(strings = {"180.00", "235.00", "360.00", "0.01", "0.10", "19.99", "0.00", "90071992547409.93"})
    void canonicalMoneySurvivesThePythonOrderWire(String amount) throws Exception {
        String exactName = "  Produit  précis é  ";
        UUID product = UUID.randomUUID();
        var item = new WhatsAppPurchaseService.QuoteItem(product, exactName, 1, amount, amount, "0.00", amount);
        var quote = Map.of("purchaseId", UUID.randomUUID(), "fingerprint", "a".repeat(64), "currency", "MAD",
                "items", List.of(item), "subtotal", new BigDecimal(amount), "discount", BigDecimal.ZERO,
                "total", new BigDecimal(amount), "additionalCharges", BigDecimal.ZERO);
        String python = System.getProperty("smarttijara.adapter.python");
        assertThat(python).as("Existing interpreter explicitly selected for the isolated contract probe").isNotBlank();
        Path root = Path.of(System.getProperty("smarttijara.adapter.root", "..")).toAbsolutePath().normalize();
        Path errors = Files.createTempFile("smarttijara-money-probe-", ".stderr");
        try {
            var builder = new ProcessBuilder(python, "-c", """
                    import json,sys
                    from app.whatsapp_purchase import quote_items
                    from app.order_gateway import prepare_order_items
                    quote=json.load(sys.stdin,parse_float=str)
                    items,reason=prepare_order_items(quote_items(quote),{'product_name':None})
                    assert reason is None
                    print(json.dumps(items,ensure_ascii=False))
                    """);
            builder.environment().clear();
            builder.environment().put("PATH", "/usr/bin:/bin");
            builder.environment().put("PYTHONDONTWRITEBYTECODE", "1");
            builder.environment().put("PYTHONPATH", root.resolve("ai-service").toString());
            builder.redirectError(errors.toFile());
            Process process = builder.start();
            try (var input = process.getOutputStream()) { input.write(mapper.writeValueAsBytes(quote)); }
            boolean completed = process.waitFor(30, TimeUnit.SECONDS);
            if (!completed) process.destroyForcibly();
            assertThat(completed).isTrue();
            assertThat(process.exitValue()).withFailMessage(Files.readString(errors)).isZero();
            var parsed = mapper.readValue(new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8),
                    OrderDTOs.OrderItemRequest[].class);
            assertThat(parsed).hasSize(1);
            assertThat(parsed[0].agreedUnitPrice()).isEqualByComparingTo(amount);
            assertThat(parsed[0].productId()).isEqualTo(product);
            assertThat(parsed[0].productName()).isEqualTo(exactName);
            assertThat(parsed[0].quantity()).isEqualTo(1);
        } finally { Files.deleteIfExists(errors); }
    }
}
