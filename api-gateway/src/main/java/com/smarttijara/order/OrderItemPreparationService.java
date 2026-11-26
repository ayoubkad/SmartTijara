package com.smarttijara.order;

import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.product.Product;
import com.smarttijara.product.ProductRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/** Canonical item/pricing preparation. Only OrderService may commit inventory and orders. */
@Service
public class OrderItemPreparationService {
    private static final BigDecimal DEFAULT_MAX_DISCOUNT_PERCENTAGE = new BigDecimal("0.15");
    private static final int MAX_PERMITTED_DISCOUNT_PERCENT = 20;
    private final ProductRepository products;
    @Nullable
    private final SellerRepository sellers;

    public OrderItemPreparationService(ProductRepository products) {
        this(products, null);
    }

    @Autowired
    public OrderItemPreparationService(ProductRepository products, @Nullable SellerRepository sellers) {
        this.products = products;
        this.sellers = sellers;
    }

    public enum CatalogRequirement { ALLOW_CUSTOM, REQUIRE_CATALOG, REQUIRE_PRODUCT_ID }

    public static final class InvalidItemException extends IllegalArgumentException {
        private final String code;
        InvalidItemException(String code, String message) { super(message); this.code = code; }
        public String code() { return code; }
    }

    public record PreparedItem(Product product, UUID productId, String productName, int quantity,
            BigDecimal catalogPrice, BigDecimal agreedUnitPrice, BigDecimal discountAmount,
            BigDecimal subtotal, BigDecimal total, boolean catalogMatched) {}
    public record StockDemand(UUID productId, String productName, int quantity) {}
    public record CatalogPriceSnapshot(UUID productId, BigDecimal catalogPrice) {}
    public record PreparedOrder(List<PreparedItem> items, BigDecimal subtotal, BigDecimal discount,
            BigDecimal total, List<StockDemand> stockDemands, List<CatalogPriceSnapshot> catalogPrices) {}

    public PreparedOrder prepare(UUID sellerId, List<OrderDTOs.OrderItemRequest> requests,
            CatalogRequirement requirement) {
        if (requests == null || requests.isEmpty())
            throw invalid("INVALID_PRODUCT", "At least one order item is required");
        List<PreparedItem> items = new ArrayList<>();
        Map<UUID, Product> matched = new LinkedHashMap<>();
        Map<UUID, Integer> quantities = new LinkedHashMap<>();
        BigDecimal subtotal = BigDecimal.ZERO, discount = BigDecimal.ZERO, total = BigDecimal.ZERO;
        BigDecimal resolvedMaxDiscountPercentage = null;
        for (OrderDTOs.OrderItemRequest request : requests) {
            if (request == null) throw invalid("INVALID_PRODUCT", "Order item is required");
            int quantity = request.quantity() == null ? 1 : request.quantity();
            if (quantity < 1 || quantity > 99)
                throw invalid("INVALID_QUANTITY", "Quantity must be between 1 and 99, got: " + quantity);
            if (requirement == CatalogRequirement.REQUIRE_PRODUCT_ID && request.productId() == null)
                throw invalid("INVALID_PRODUCT", "Catalog product identifier is required");
            Product product = request.productId() == null ? null
                    : products.findBySellerIdAndId(sellerId, request.productId()).orElse(null);
            // Legacy WhatsApp/manual callers may resolve their catalog line by name.
            // A quoted identifier must never silently resolve to another product.
            if (product == null && requirement != CatalogRequirement.REQUIRE_PRODUCT_ID
                    && StringUtils.hasText(request.productName()))
                product = products.findFirstBySellerIdAndNameIgnoreCase(sellerId, request.productName().trim()).orElse(null);
            if (product == null && requirement == CatalogRequirement.REQUIRE_PRODUCT_ID)
                throw invalid("INVALID_PRODUCT", "Catalog product is unavailable");
            if (product == null && !StringUtils.hasText(request.productName()))
                throw invalid("INVALID_PRODUCT", "Product name is required");
            String name = product == null ? request.productName().trim() : product.getName();
            if (product == null && requirement == CatalogRequirement.REQUIRE_CATALOG)
                throw new UncatalogedItemException("AI order contains uncataloged product: " + name, name);
            BigDecimal catalogPrice = product == null
                    ? (request.agreedUnitPrice() == null ? BigDecimal.ZERO : request.agreedUnitPrice()) : product.getPrice();
            BigDecimal agreed = request.agreedUnitPrice() == null ? catalogPrice : request.agreedUnitPrice();
            if (catalogPrice == null || catalogPrice.signum() < 0 || agreed == null || agreed.signum() < 0)
                throw invalid("INVALID_PRODUCT", "Order prices must be non-negative");
            if (product != null && agreed.compareTo(catalogPrice) > 0)
                throw invalid("INVALID_PRODUCT", "Agreed unit price cannot exceed catalog price (" + catalogPrice + " MAD) for product: " + name);
            BigDecimal unitDiscount = catalogPrice.subtract(agreed);
            if (product != null && unitDiscount.signum() > 0) {
                if (resolvedMaxDiscountPercentage == null) {
                    resolvedMaxDiscountPercentage = resolveMaxDiscountPercentage(sellerId);
                }
                if (unitDiscount.compareTo(catalogPrice.multiply(resolvedMaxDiscountPercentage)) > 0) {
                    BigDecimal percentage = unitDiscount.divide(catalogPrice, 4, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(100));
                    BigDecimal thresholdDisplay = resolvedMaxDiscountPercentage.multiply(BigDecimal.valueOf(100)).stripTrailingZeros();
                    throw new DiscountNotAllowedException("Discount percentage (" + percentage.stripTrailingZeros().toPlainString()
                            + "%) exceeds maximum permitted threshold (" + thresholdDisplay.toPlainString() + "%)");
                }
            }
            BigDecimal lineSubtotal = catalogPrice.multiply(BigDecimal.valueOf(quantity));
            BigDecimal lineDiscount = unitDiscount.multiply(BigDecimal.valueOf(quantity));
            BigDecimal lineTotal = lineSubtotal.subtract(lineDiscount);
            UUID productId = product == null ? request.productId() : product.getId();
            items.add(new PreparedItem(product, productId, name, quantity, catalogPrice, agreed,
                    lineDiscount, lineSubtotal, lineTotal, product != null));
            subtotal = subtotal.add(lineSubtotal); discount = discount.add(lineDiscount); total = total.add(lineTotal);
            if (product != null) {
                matched.put(productId, product);
                quantities.merge(productId, quantity, Math::addExact);
            }
        }
        List<UUID> ids = matched.keySet().stream().sorted(Comparator.comparing(UUID::toString)).toList();
        List<StockDemand> stock = ids.stream().map(id -> new StockDemand(id, matched.get(id).getName(), quantities.get(id))).toList();
        List<CatalogPriceSnapshot> prices = ids.stream().map(id -> new CatalogPriceSnapshot(id, matched.get(id).getPrice())).toList();
        return new PreparedOrder(List.copyOf(items), subtotal, discount, total, stock, prices);
    }

    private BigDecimal resolveMaxDiscountPercentage(UUID sellerId) {
        if (sellers == null || sellerId == null) {
            return DEFAULT_MAX_DISCOUNT_PERCENTAGE;
        }
        Integer configured = sellers.findById(sellerId)
                .map(Seller::getMaxDiscountPercent)
                .orElse(null);
        if (configured == null) {
            return DEFAULT_MAX_DISCOUNT_PERCENTAGE;
        }
        int clamped = Math.max(0, Math.min(MAX_PERMITTED_DISCOUNT_PERCENT, configured));
        return BigDecimal.valueOf(clamped).movePointLeft(2);
    }

    /** Quote availability is advisory; the authoritative atomic decrement remains inside OrderService. */
    public void requireAvailable(PreparedOrder prepared) {
        for (StockDemand demand : prepared.stockDemands()) {
            Product product = prepared.items().stream().filter(item -> demand.productId().equals(item.productId()))
                    .map(PreparedItem::product).findFirst().orElseThrow();
            // Preserve the existing atomic inventory contract: NULL means unbounded stock.
            if (product.getStockQuantity() != null && product.getStockQuantity() < demand.quantity())
                throw new InsufficientStockException("Insufficient stock for product: " + demand.productName(),
                        demand.productName(), product.getStockQuantity());
        }
    }

    private static InvalidItemException invalid(String code, String message) { return new InvalidItemException(code, message); }
}
