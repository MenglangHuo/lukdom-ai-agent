package com.bronx.ai.tools.audit;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface AiAgentRunStubRepository extends JpaRepository<AiAgentRunStub, UUID> {
}
