package lab.orm.jpa;

import java.util.function.Function;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

interface SearchRepository
    extends Repository<QuoteOfferEntity, Long>, JpaSpecificationExecutor<QuoteOfferEntity> {
  @Override
  @Transactional(propagation = Propagation.SUPPORTS)
  <S extends QuoteOfferEntity, R> R findBy(
      Specification<QuoteOfferEntity> spec, Function<? super SpecificationFluentQuery<S>, R> query);
}
