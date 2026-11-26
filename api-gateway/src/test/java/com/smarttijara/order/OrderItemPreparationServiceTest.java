package com.smarttijara.order;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.smarttijara.product.Product;
import com.smarttijara.product.ProductRepository;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OrderItemPreparationServiceTest {
    final ProductRepository products = mock(ProductRepository.class);
    final OrderItemPreparationService preparation = new OrderItemPreparationService(products);
    final UUID seller = UUID.randomUUID(), productId = UUID.randomUUID();
    Product product;

    @BeforeEach void catalog() {
        product = new Product(); product.setId(productId); product.setSellerId(seller);
        product.setName("Synthetic catalog item"); product.setPrice(new BigDecimal("100.00")); product.setStockQuantity(3);
        when(products.findBySellerIdAndId(seller, productId)).thenReturn(Optional.of(product));
    }
    OrderItemPreparationService.PreparedOrder prepare(Integer quantity, BigDecimal price,
            OrderItemPreparationService.CatalogRequirement requirement) {
        return preparation.prepare(seller, List.of(new OrderDTOs.OrderItemRequest(productId, "Untrusted label", quantity, price)), requirement);
    }

    @Test void quoteAndOrderUseIdenticalDiscountedTotalsAndCanonicalName() {
        var quote = prepare(2, new BigDecimal("85.00"), OrderItemPreparationService.CatalogRequirement.REQUIRE_PRODUCT_ID);
        var order = prepare(2, new BigDecimal("85.00"), OrderItemPreparationService.CatalogRequirement.REQUIRE_CATALOG);
        assertThat(order).isEqualTo(quote);
        assertThat(quote.subtotal()).isEqualByComparingTo("200.00");
        assertThat(quote.discount()).isEqualByComparingTo("30.00");
        assertThat(quote.total()).isEqualByComparingTo("170.00");
        assertThat(quote.items().get(0).productName()).isEqualTo("Synthetic catalog item");
        assertThat(quote.catalogPrices().get(0).catalogPrice()).isEqualByComparingTo("100.00");
        verify(products,times(2)).findBySellerIdAndId(seller,productId);
        verifyNoMoreInteractions(products);
    }
    @Test void omittedPriceUsesCatalogPriceAndDefaultQuantityOne() {
        var quote = prepare(null, null, OrderItemPreparationService.CatalogRequirement.REQUIRE_PRODUCT_ID);
        assertThat(quote.total()).isEqualByComparingTo("100.00");
        assertThat(quote.items().get(0).quantity()).isEqualTo(1);
        assertThat(quote.discount()).isZero();
    }
    @Test void discountLimitIsExactAndCannotRoundAnExcessIntoAllowedDiscount() {
        assertThatThrownBy(() -> prepare(1, new BigDecimal("84.9999"), OrderItemPreparationService.CatalogRequirement.REQUIRE_PRODUCT_ID))
                .isInstanceOf(DiscountNotAllowedException.class);
    }
    @ParameterizedTest @ValueSource(ints={0,100}) void sameQuantityValidationForQuoteAndCommit(int quantity) {
        for (var requirement : OrderItemPreparationService.CatalogRequirement.values())
            assertThatThrownBy(() -> prepare(quantity, null, requirement)).isInstanceOf(OrderItemPreparationService.InvalidItemException.class)
                    .hasMessageContaining("Quantity must be between 1 and 99");
        verifyNoInteractions(products);
    }
    @Test void repeatedProductLinesShareInventoryDemandButRetainTheirIndividualAgreedPrices() {
        var prepared = preparation.prepare(seller, List.of(
                new OrderDTOs.OrderItemRequest(productId,"Ignored",2,new BigDecimal("90.00")),
                new OrderDTOs.OrderItemRequest(productId,"Ignored",2,new BigDecimal("85.00"))),
                OrderItemPreparationService.CatalogRequirement.REQUIRE_PRODUCT_ID);
        assertThat(prepared.stockDemands()).containsExactly(new OrderItemPreparationService.StockDemand(productId,"Synthetic catalog item",4));
        assertThat(prepared.total()).isEqualByComparingTo("350.00");
        assertThat(prepared.catalogPrices()).hasSize(1);
        assertThatThrownBy(() -> preparation.requireAvailable(prepared)).isInstanceOf(InsufficientStockException.class);
    }
    @Test void nullInventoryRemainsUnlimitedCompatibilityWithoutInventoryWrites() {
        product.setStockQuantity(null);
        var prepared = prepare(99,null,OrderItemPreparationService.CatalogRequirement.REQUIRE_PRODUCT_ID);
        assertThatCode(() -> preparation.requireAvailable(prepared)).doesNotThrowAnyException();
        verify(products,never()).decrementStockAtomically(any(),any(),anyInt(),any());
    }
    @Test void quotedUnknownIdCannotFallBackToMatchingName() {
        assertThatThrownBy(() -> preparation.prepare(seller,List.of(new OrderDTOs.OrderItemRequest(UUID.randomUUID(),product.getName(),1)),
                OrderItemPreparationService.CatalogRequirement.REQUIRE_PRODUCT_ID))
                .isInstanceOfSatisfying(OrderItemPreparationService.InvalidItemException.class,error -> assertThat(error.code()).isEqualTo("INVALID_PRODUCT"));
        verify(products,never()).findFirstBySellerIdAndNameIgnoreCase(any(),anyString());
    }
    @Test void legacyNameResolutionAndManualCustomLinesRemainAvailable() {
        when(products.findFirstBySellerIdAndNameIgnoreCase(seller,"Synthetic catalog item")).thenReturn(Optional.of(product));
        var ai = preparation.prepare(seller,List.of(new OrderDTOs.OrderItemRequest(null,"Synthetic catalog item",1)),
                OrderItemPreparationService.CatalogRequirement.REQUIRE_CATALOG);
        assertThat(ai.items().get(0).catalogMatched()).isTrue();
        var manual = preparation.prepare(seller,List.of(new OrderDTOs.OrderItemRequest(null,"Synthetic custom",2,new BigDecimal("12.50"))),
                OrderItemPreparationService.CatalogRequirement.ALLOW_CUSTOM);
        assertThat(manual.items().get(0).catalogMatched()).isFalse();
        assertThat(manual.total()).isEqualByComparingTo("25.00");
        assertThat(manual.stockDemands()).isEmpty();
    }
    @Test void sellerScopeIsAppliedAtBothIdAndNameResolution() {
        UUID other = UUID.randomUUID();
        assertThatThrownBy(() -> preparation.prepare(other,List.of(new OrderDTOs.OrderItemRequest(productId,product.getName(),1)),
                OrderItemPreparationService.CatalogRequirement.REQUIRE_CATALOG)).isInstanceOf(UncatalogedItemException.class);
        verify(products).findBySellerIdAndId(other,productId);
        verify(products).findFirstBySellerIdAndNameIgnoreCase(other,product.getName());
    }
    @ParameterizedTest @ValueSource(strings={"-1","101"}) void invalidAgreedPriceCannotReachCommit(String value) {
        assertThatThrownBy(() -> prepare(1,new BigDecimal(value),OrderItemPreparationService.CatalogRequirement.REQUIRE_PRODUCT_ID))
                .isInstanceOf(OrderItemPreparationService.InvalidItemException.class);
    }

    @Test void sellerConfiguredTwentyPercentMaxDiscountIsAcceptedAndExceedingTwentyPercentIsRejected() {
        var sellers = mock(com.smarttijara.auth.SellerRepository.class);
        var sellerEntity = new com.smarttijara.auth.Seller();
        sellerEntity.setId(seller);
        sellerEntity.setMaxDiscountPercent(20);
        when(sellers.findById(seller)).thenReturn(Optional.of(sellerEntity));

        var customPreparation = new OrderItemPreparationService(products, sellers);
        var prepared20 = customPreparation.prepare(
                seller,
                List.of(new OrderDTOs.OrderItemRequest(productId, "Item", 1, new BigDecimal("80.00"))),
                OrderItemPreparationService.CatalogRequirement.REQUIRE_PRODUCT_ID
        );
        assertThat(prepared20.subtotal()).isEqualByComparingTo("100.00");
        assertThat(prepared20.discount()).isEqualByComparingTo("20.00");
        assertThat(prepared20.total()).isEqualByComparingTo("80.00");

        assertThatThrownBy(() -> customPreparation.prepare(
                seller,
                List.of(new OrderDTOs.OrderItemRequest(productId, "Item", 1, new BigDecimal("79.99"))),
                OrderItemPreparationService.CatalogRequirement.REQUIRE_PRODUCT_ID
        ))
                .isInstanceOf(DiscountNotAllowedException.class)
                .hasMessageContaining("20%");
    }

    @Test void sellerConfiguredZeroPercentMaxDiscountRejectsAnyDiscount() {
        var sellers = mock(com.smarttijara.auth.SellerRepository.class);
        var sellerEntity = new com.smarttijara.auth.Seller();
        sellerEntity.setId(seller);
        sellerEntity.setMaxDiscountPercent(0);
        when(sellers.findById(seller)).thenReturn(Optional.of(sellerEntity));

        var customPreparation = new OrderItemPreparationService(products, sellers);
        assertThatThrownBy(() -> customPreparation.prepare(
                seller,
                List.of(new OrderDTOs.OrderItemRequest(productId, "Item", 1, new BigDecimal("99.00"))),
                OrderItemPreparationService.CatalogRequirement.REQUIRE_PRODUCT_ID
        ))
                .isInstanceOf(DiscountNotAllowedException.class)
                .hasMessageContaining("0%");
    }
}
