package lab.compare;

import org.springframework.data.repository.Repository;

/** Spring Data derives the queries from the method names. */
interface Derived extends Queries, Repository<Flight, Long> {
}
