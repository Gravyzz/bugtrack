package ru.hits.bugtrack.repository;

import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import ru.hits.bugtrack.model.Fix;
import java.util.*;

public interface FixRepository extends JpaRepository<Fix, UUID> {
    @Query("select coalesce(max(f.ordinal), 0) from Fix f where f.bug.id = :bugId")
    int lastOrdinal(@Param("bugId") UUID bugId);

    List<Fix> findByBugIdOrderByOrdinalDesc(UUID bugId);
}
