package lab.orm.datajdbc;

import lab.orm.model.Quote;
import org.springframework.data.repository.CrudRepository;

interface QuoteRepository extends CrudRepository<Quote, Long> {
}
