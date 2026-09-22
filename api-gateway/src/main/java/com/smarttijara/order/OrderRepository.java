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

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o WHERE o.sellerId = :sellerId AND o.id = :id")
    Optional<Order> lockBySellerIdAndId(@Param("sellerId") UUID sellerId, @Param("id") UUID id);

    @Query("SELECT o.id FROM Order o WHERE o.sellerId = :sellerId AND o.conversationId = :conversationId AND o.status = com.smarttijara.order.OrderStatus.CONFIRMED")
    List<UUID> findConfirmedIds(@Param("sellerId") UUID sellerId, @Param("conversationId") UUID conversationId);

    @Query("SELECT o.id FROM Order o WHERE o.sellerId = :sellerId AND o.conversationId = :conversationId AND o.orderNumber = :number")
    Optional<UUID> findTargetId(@Param("sellerId") UUID sellerId, @Param("conversationId") UUID conversationId, @Param("number") Long number);

    Optional<Order> findBySellerIdAndId(UUID sellerId, UUID id);

    Optional<Order> findBySellerIdAndIdempotencyKey(UUID sellerId, String idempotencyKey);

    Page<Order> findBySellerIdOrderByCreatedAtDesc(UUID sellerId, Pageable pageable);

    Page<Order> findBySellerIdAndStatusOrderByCreatedAtDesc(UUID sellerId, OrderStatus status, Pageable pageable);

    List<Order> findBySellerIdAndConversationIdOrderByCreatedAtDesc(UUID sellerId, UUID conversationId);

    @Query("""
            SELECT DISTINCT o FROM Order o LEFT JOIN FETCH o.items i
            WHERE o.sellerId = :sellerId
              AND o.conversationId = :conversationId
              AND o.status NOT IN :excludedStatuses
            ORDER BY o.createdAt DESC
            """)
    List<Order> findActiveOrdersForCustomer(
            @Param("sellerId") UUID sellerId,
            @Param("conversationId") UUID conversationId,
            @Param("excludedStatuses") java.util.Collection<OrderStatus> excludedStatuses
    );

    @Modifying
    @Query(value = """
            INSERT INTO orders (id, seller_id, conversation_id, idempotency_key, delivery_name, delivery_phone,
                                shipping_city, shipping_address, currency, subtotal_amount, discount_amount,
                                total_amount, status, created_at, updated_at)
            VALUES (:id, :sellerId, :conversationId, :idempotencyKey, :deliveryName, :deliveryPhone,
                    :shippingCity, :shippingAddress, :currency, :subtotalAmount, :discountAmount,
                    :totalAmount, :status, :createdAt, :updatedAt)
            ON CONFLICT (seller_id, idempotency_key) DO NOTHING
            """, nativeQuery = true)
    int insertOrderIfAbsent(
            @Param("id") UUID id,
            @Param("sellerId") UUID sellerId,
            @Param("conversationId") UUID conversationId,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("deliveryName") String deliveryName,
            @Param("deliveryPhone") String deliveryPhone,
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
            SET status = :newStatus, updated_at = :updatedAt, version = version + 1
            WHERE id = :id AND seller_id = :sellerId AND status != :newStatus
            """, nativeQuery = true)
    int updateOrderStatusAtomically(
            @Param("id") UUID id,
            @Param("sellerId") UUID sellerId,
            @Param("newStatus") String newStatus,
            @Param("updatedAt") Instant updatedAt
    );
}
