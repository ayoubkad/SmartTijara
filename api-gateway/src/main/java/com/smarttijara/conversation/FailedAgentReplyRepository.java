package com.smarttijara.conversation;

import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FailedAgentReplyRepository extends JpaRepository<FailedAgentReply, Long> {

    List<FailedAgentReply> findByResolvedFalseOrderByCreatedAtAsc(Pageable pageable);
}
