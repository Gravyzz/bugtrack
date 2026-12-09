package ru.hits.bugtrack.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hits.bugtrack.model.Release;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ReleaseRepository  extends JpaRepository<Release, UUID> {
     @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_READ)
     @org.springframework.data.jpa.repository.Query(
             "select r from Release r where r.id = :id and r.project.id = :projectId")
     Optional<Release> lockForSubmit(
             @org.springframework.data.repository.query.Param("id") UUID id,
             @org.springframework.data.repository.query.Param("projectId") UUID projectId);

     boolean existsByProjectIdAndVersion(UUID projectId, String version);

     List<Release> findByProjectIdOrderByPlannedDateAscVersionAsc(UUID projectId);

     Optional<Release> findByIdAndProjectId(UUID id, UUID projectId);
}
