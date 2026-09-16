package com.smarttijara.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrderRepository extends JpaRepository<Order, UUID> {

    Optional<Order> findBySellerIdAndId(UUID sellerId, UUID id);

    Optional<Order> findBySellerIdAndIdempotencyKey(UUID sellerId, String idempotencyKey);

    Page<Order> findBySellerIdOrderByCreatedAtDesc(UUID sellerId, Pageable pageable);

    Page<Order> findBySellerIdAndStatusOrderByCreatedAtDesc(UUID sellerId, OrderStatus status, Pageable pageable);

    List<Order> findBySellerIdAndCustomerPhoneOrderByCreatedAtDesc(UUID sellerId, String customerPhone);

    List<Order> findBySellerIdAndConversationIdOrderByCreatedAtDesc(UUID sellerId, UUID conversationId);

    @Query("""
            SELECT o FROM Order o
            WHERE o.sellerId = :sellerId
              AND (
                (:conversationId IS NOT NULL AND o.conversationId = :conversationId)
                OR (:phone IS NOT NULL AND o.customerPhone = :phone)
              )
            ORDER BY o.createdAt DESC
            """)
    List<Order> findOrdersByConversationOrPhone(
            @Param("sellerId") UUID sellerId,
            @Param("conversationId") UUID conversationId,
            @Param("phone") String phone
    );

    @Query("""
            SELECT o FROM Order o JOIN o.items i
            WHERE o.sellerId = :sellerId
              AND (
                (:conversationId IS NOT NULL AND o.conversationId = :conversationId)
                OR (:phone IS NOT NULL AND o.customerPhone = :phone)
              )
              AND i.productId = :productId
              AND o.status NOT IN :excludedStatuses
            ORDER BY o.createdAt DESC
            """)
    List<Order> findActiveOrdersByProduct(
            @Param("sellerId") UUID sellerId,
            @Param("conversationId") UUID conversationId,
            @Param("phone") String phone,
            @Param("productId") UUID productId,
            @Param("excludedStatuses") java.util.Collection<OrderStatus> excludedStatuses
    );

    @Query("""
            SELECT o FROM Order o JOIN o.items i
            WHERE o.sellerId = :sellerId
              AND (
                (:conversationId IS NOT NULL AND o.conversationId = :conversationId)
                OR (:phone IS NOT NULL AND o.customerPhone = :phone)
              )
              AND LOWER(TRIM(i.productName)) = LOWER(TRIM(:productName))
              AND o.status NOT IN :excludedStatuses
            ORDER BY o.createdAt DESC
            """)
    List<Order> findActiveOrdersByProductName(
            @Param("sellerId") UUID sellerId,
            @Param("conversationId") UUID conversationId,
            @Param("phone") String phone,
            @Param("productName") String productName,
            @Param("excludedStatuses") java.util.Collection<OrderStatus> excludedStatuses
    );

    @Query("""
            SELECT DISTINCT o FROM Order o LEFT JOIN FETCH o.items i
            WHERE o.sellerId = :sellerId
              AND (
                (:conversationId IS NOT NULL AND o.conversationId = :conversationId)
                OR (:phone IS NOT NULL AND o.customerPhone = :phone)
              )
              AND o.status NOT IN :excludedStatuses
            ORDER BY o.createdAt DESC
            """)
    List<Order> findActiveOrdersForConversation(
            @Param("sellerId") UUID sellerId,
            @Param("conversationId") UUID conversationId,
            @Param("phone") String phone,
            @Param("excludedStatuses") java.util.Collection<OrderStatus> excludedStatuses
    );

    @Modifying
    @Query(value = """
            INSERT INTO orders (id, seller_id, conversation_id, idempotency_key, customer_name, customer_phone,
                                shipping_city, shipping_address, currency, subtotal_amount, discount_amount,
                                total_amount, status, created_at, updated_at)
            VALUES (:id, :sellerId, :conversationId, :idempotencyKey, :customerName, :customerPhone,
                    :shippingCity, :shippingAddress, :currency, :subtotalAmount, :discountAmount,
                    :totalAmount, :status, :createdAt, :updatedAt)
            ON CONFLICT (seller_id, idempotency_key) DO NOTHING
            """, nativeQuery = true)
    int insertOrderIfAbsent(
            @Param("id") UUID id,
            @Param("sellerId") UUID sellerId,
            @Param("conversationId") UUID conversationId,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("customerName") String customerName,
            @Param("customerPhone") String customerPhone,
            @Param("shippingCity") String shippingCity,
            @Param("shippingAddress") String shippingAddress,
            @Param("currency") String currency,
            @Param("subtotalAmount") BigDecimal subtotalAmount,
            @Param("discountAmount") BigDecimal discountAmount,
            @Param("totalAmount") BigDecimal totalAmount,
            @Param("status") String status,
            @Param("createdAt") Instant createdAt,
            @Param("updatedAt") Instant updatedAt
    );

    @Modifying
    @Query(value = """
            UPDATE orders
            SET status = :newStatus, updated_at = :updatedAt
            WHERE id = :id AND seller_id = :sellerId AND status != :newStatus
            """, nativeQuery = true)
    int updateOrderStatusAtomically(
            @Param("id") UUID id,
            @Param("sellerId") UUID sellerId,
            @Param("newStatus") String newStatus,
            @Param("updatedAt") Instant updatedAt
    );
}
