package lab.modern.store;

import org.springframework.data.jpa.repository.JpaRepository;

interface QuoteRows extends JpaRepository<QuoteRow, Long> {
}
