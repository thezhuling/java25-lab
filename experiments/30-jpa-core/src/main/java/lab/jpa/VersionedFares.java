package lab.jpa;

import org.springframework.data.jpa.repository.JpaRepository;

interface VersionedFares extends JpaRepository<VersionedFare, Long> {
}
