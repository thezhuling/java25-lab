package lab.tx;

import org.springframework.data.jpa.repository.JpaRepository;

interface Fares extends JpaRepository<App.Fare, Long> { }
