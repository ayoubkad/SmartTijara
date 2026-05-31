package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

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

    @Test
    void releaseWithoutHumanReplyKeepsPreviousRequiresAttentionStatus() {
        String status = ConversationService.resolveReleaseStatus(
                MessageClassifier.REQUIRES_ATTENTION,
                "AI",
                "فشل الرد الآلي - يتطلب تدخل بشري"
        );

        assertThat(status).isEqualTo(MessageClassifier.REQUIRES_ATTENTION);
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
