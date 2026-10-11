package com.smarttijara.conversation;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

@Entity
@Table(name = "failed_agent_replies")
@Getter
@Setter
public class FailedAgentReply {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private UUID sellerId;

    @Column(nullable = false)
    private String phone;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String agentReply;

    @Column(columnDefinition = "TEXT")
    private String errorReason;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();
    
    @Column(nullable = false)
    private boolean resolved = false;

    @Column(name = "escalation_notice", nullable = false)
    private boolean escalationNotice = false;

    @Column(name = "ai_conversation_id")
    private UUID aiConversationId;

    @Column(name = "ai_epoch")
    private Long aiEpoch;

    @Column(name = "generation_outcome", length = 20)
    private String generationOutcome;

    @Column(name = "failure_category", length = 40)
    private String failureCategory;
}
