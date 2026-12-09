package ru.hits.bugtrack.repository;

import ru.hits.bugtrack.model.Bug;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import ru.hits.bugtrack.model.BugStatus;

import java.time.Instant;
import java.util.*;

public interface BugRepository extends JpaRepository<Bug, UUID>, JpaSpecificationExecutor<Bug> {
    @Query("""
            select b from Bug b
            where b.project.id = :projectId
              and b.status not in (ru.hits.bugtrack.model.BugStatus.CLOSED,
                                   ru.hits.bugtrack.model.BugStatus.REJECTED)
              and (b.plan.assignee.id = :memberId or b.plan.reviewer.id = :memberId)
            order by b.number
            """)
    List<Bug> findMemberAssignments(@Param("projectId") UUID projectId,
                                    @Param("memberId") UUID memberId);

    @EntityGraph(attributePaths = {"project", "author.user", "plan.reviewer.user"})
    Optional<Bug> findById(UUID id);

    @Query("select b.project.id from Bug b where b.id = :id")
    Optional<UUID> findProjectId(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Bug b where b.id = :id")
    Optional<Bug> lockById(@Param("id") UUID id);

    List<Bug> findByPlan_TargetReleaseIdAndStatusInOrderById(UUID releaseId, Collection<BugStatus> statuses);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Bug b where b.plan.targetRelease.id = :releaseId and b.status in :statuses order by b.id")
    List<Bug> lockReleaseBugs(@Param("releaseId") UUID releaseId, @Param("statuses") Collection<BugStatus> statuses);

    Optional<Bug> findByProjectIdAndNumber(UUID projectId, int number);

    List<Bug> findByFixedReleaseIdAndStatus(UUID releaseId, BugStatus status);

    long countByPlan_AssigneeIdAndStatusIn(UUID assigneeId, Collection<BugStatus> statuses);

    long countByPlan_AssigneeIdAndStatusInAndIdNot(UUID assigneeId, Collection<BugStatus> statuses, UUID bugId);

}
