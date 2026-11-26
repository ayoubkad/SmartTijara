package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ConversationServiceReleaseStatusTest {

    @Test
    void releaseAfterHumanReplyHandsConversationBackToAiHandling() {
        String status = ConversationService.resolveReleaseStatus(
                MessageClassifier.REQUIRES_ATTENTION,
                "HUMAN",
                "تمت الإجابة على الزبون"
        );

        assertThat(status).isEqualTo(MessageClassifier.AI_HANDLING);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CUSTOMER", "AI"})
    void explicitReleaseWithoutHumanReplyResumesAiFromRequiresAttention(String lastRole) {
        String status = ConversationService.resolveReleaseStatus(
                MessageClassifier.REQUIRES_ATTENTION,
                lastRole,
                "فشل الرد الآلي - يتطلب تدخل بشري"
        );

        assertThat(status).isEqualTo(MessageClassifier.AI_HANDLING);
    }

    @Test
    void releaseWithInvalidPreviousStatusFallsBackToMessageClassification() {
        String status = ConversationService.resolveReleaseStatus(
                null,
                null,
                "واش كاين هاد المنتج؟"
        );

        assertThat(status).isEqualTo(MessageClassifier.HOT_LEAD);
    }
}
