package lab.image;

import org.springframework.data.jpa.repository.JpaRepository;

interface Quotes extends JpaRepository<App.QuoteRow, Long> {}
