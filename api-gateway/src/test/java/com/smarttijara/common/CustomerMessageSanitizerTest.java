package com.smarttijara.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class CustomerMessageSanitizerTest {
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Votre commande CMD-000069 a été modifiée.|Votre commande a été modifiée.",
            "تم تعديل الطلب ديالك CMD-000069 بنجاح.|تم تعديل الطلب ديالك بنجاح.",
            "Votre commande #CMD-000069 est confirmée.|Votre commande est confirmée.",
            "Votre commande n° CMD-000069 est confirmée.|Votre commande est confirmée.",
            "Votre commande (CMD-000069) a été annulée.|Votre commande a été annulée.",
            "Votre commande **#CMD-000069** est livrée.|Votre commande est livrée.",
            "Votre commande `cmd-000069` est confirmée.|Votre commande est confirmée.",
            "Votre commande CMD-PENDING a été reçue.|Votre commande a été reçue.",
            "Votre commande CMD-000069, total : 18 700 MAD.|Votre commande, total : 18 700 MAD."
    })
    void removesTheReferenceWithoutBreakingFrenchOrDarija(String input, String expected) {
        assertThat(CustomerMessageSanitizer.forCustomer(input)).isEqualTo(expected);
    }

    @Test
    void preservesAmountsProductReferencesPhoneNumbersAndLineBreaks() {
        String input = "تم تعديل الطلب ديالك \u200E#CMD-000069\u200E بنجاح.\n"
                + "• 1x ASUS ROG Zephyrus G14\n• 2x SSD Samsung 980 1TB\n"
                + "المجموع: 18 700 MAD\nالهاتف: +212 7 12 34 56 78\nSKU: X-CMD-000069";
        assertThat(CustomerMessageSanitizer.forCustomer(input)).isEqualTo(
                "تم تعديل الطلب ديالك بنجاح.\n"
                        + "• 1x ASUS ROG Zephyrus G14\n• 2x SSD Samsung 980 1TB\n"
                        + "المجموع: 18 700 MAD\nالهاتف: +212 7 12 34 56 78\nSKU: X-CMD-000069");
    }

    @Test
    void doesNotRewriteTextWithoutAnOperationalReference() {
        String input = "• Produit  SKU-CMD-000069 :  2x\n  Prix : 18 700 MAD";
        assertThat(CustomerMessageSanitizer.forCustomer(input)).isEqualTo(input);
        assertThat(CustomerMessageSanitizer.forCustomer(null)).isNull();
    }

    @Test
    void referenceOnlyUsesANeutralReplyWithoutClaimingAnOrderAction() {
        assertThat(CustomerMessageSanitizer.forCustomer("\u200E**#CMD-000069**\u200E"))
                .isEqualTo("واش نقدر نعاونك بشي تفاصيل على الطلبية ديالك؟");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "__CMD-000069__", "_CMD-000069_", "**CMD-000069**", "*CMD-000069*",
            "# CMD-000069", "№ CMD-000069", "\u061cCMD-000069\u061c",
            "\u061c_CMD-000069_\u061c"
    })
    void formattedReferencesPreserveProductMarkdownAmountsAndPhones(String reference) {
        String details = " **2x SSD**\nTotal : 18 700 MAD\nTéléphone : +212 7 00 00 00 00\nSKU X-CMD-000069";
        assertThat(CustomerMessageSanitizer.forCustomer("Votre commande " + reference + " est confirmée." + details))
                .isEqualTo("Votre commande est confirmée." + details);
        assertThat(CustomerMessageSanitizer.forCustomer("تم تعديل الطلب ديالك " + reference + " بنجاح." + details))
                .isEqualTo("تم تعديل الطلب ديالك بنجاح." + details);
        assertThat(CustomerMessageSanitizer.forCustomer(reference))
                .isEqualTo("واش نقدر نعاونك بشي تفاصيل على الطلبية ديالك؟");
    }

    @ParameterizedTest
    @ValueSource(strings = {"X-CMD-000069", "CMD-000069-X", "éCMD-000069", "CMD-000069é", "X-__CMD-000069__"})
    void embeddedProductReferencesAreNotCustomerOrderIdentifiers(String productReference) {
        String text = "Produit " + productReference + " : **2x** à 18 700 MAD";
        assertThat(CustomerMessageSanitizer.forCustomer(text)).isEqualTo(text);
    }
}
