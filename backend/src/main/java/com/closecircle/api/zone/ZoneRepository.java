package com.closecircle.api.zone;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ZoneRepository extends JpaRepository<Zone, UUID> {
    /** Looks a zone up inside one group, so an ID from another group is simply not found. */
    Optional<Zone> findByIdAndGroupId(UUID id, UUID groupId);
}
