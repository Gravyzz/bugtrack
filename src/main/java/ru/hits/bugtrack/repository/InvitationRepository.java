package ru.hits.bugtrack.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hits.bugtrack.model.Invitation;
import java.util.*;

public interface InvitationRepository extends JpaRepository<Invitation, UUID> {
    Optional<Invitation> findByTokenHash(String tokenHash);
    Optional<Invitation> findByIdAndProjectId(UUID id, UUID projectId);
    List<Invitation> findByProjectIdOrderByCreatedAtDesc(UUID projectId);
}
