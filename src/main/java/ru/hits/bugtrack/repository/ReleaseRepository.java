package ru.hits.bugtrack.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hits.bugtrack.model.Release;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ReleaseRepository  extends JpaRepository<Release, UUID> {
     boolean existsByProjectIdAndVersion(UUID projectId, String version);

     List<Release> findByProjectIdOrderByPlannedDateAscVersionAsc(UUID projectId);

     Optional<Release> findByIdAndProjectId(UUID id, UUID projectId);
}
