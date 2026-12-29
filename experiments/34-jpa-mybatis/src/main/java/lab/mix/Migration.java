package lab.mix;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Date;
import java.util.List;
import java.util.function.Supplier;
import lab.mix.legacy.BeanQuoteMapper;
import lab.mix.legacy.Extra;
import lab.mix.legacy.ExtraHandler;
import lab.mix.legacy.ExtraMapper;
import lab.mix.legacy.Offer;
import lab.mix.legacy.OfferBean;
import lab.mix.legacy.Quote;
import lab.mix.legacy.QuoteBean;
import lab.mix.legacy.RecordQuoteMapper;
import org.apache.ibatis.session.SqlSessionFactory;
import tools.jackson.databind.json.JsonMapper;

/** Old mapper code, moved without touching the SQL. */
class Migration {
  final Main main;

  Migration(Main main) {
    this.main = main;
  }

  void run() {
    var config = main.context.getBean(SqlSessionFactory.class).getConfiguration();
    var beans = main.context.getBean(BeanQuoteMapper.class);
    var records = main.context.getBean(RecordQuoteMapper.class);
    for (boolean underscore : new boolean[] {true, false}) {
      config.setMapUnderscoreToCamelCase(underscore);
      System.out.println("\nP9 # legacy QuoteMapper, map-underscore-to-camel-case=" + underscore);
      main.s.db.resetQuotes();
      show("old classes: findQuote", () -> beans.findQuote(1));
      show("old classes: findOffers", () -> beans.findOffers(1).getFirst());
      show("records: findQuote", () -> records.findQuote(1));
      show("records: findOffers", () -> records.findOffers(1).getFirst());
    }
    config.setMapUnderscoreToCamelCase(true);
    System.out.println("\nP9 # legacy QuoteMapper, writing");
    var time = LocalDateTime.of(2031, 7, 1, 8, 0);
    show(
        "old classes: insertQuote, then its id",
        () -> {
          var q = new QuoteBean();
          q.setFrom("HKG");
          q.setTo("BKK");
          q.setDepartDate(LocalDate.of(2031, 7, 1));
          q.setAdults(1);
          beans.insertQuote(q);
          return q.getId();
        });
    show(
        "old classes: insertOffers",
        () -> {
          var o = beans.findOffers(1).getFirst();
          beans.insertOffers(2, List.<OfferBean>of(o, o));
          return beans.findOffers(2).size() + " rows";
        });
    var offer =
        new Offer("a", "X1", "X", "ECONOMY", BigDecimal.TEN, "CNY", null, time, new Date(0));
    show(
        "records: insertQuote",
        () -> {
          records.insertQuote(
              new Quote(null, "HKG", "KUL", LocalDate.of(2031, 7, 1), 1, null, List.of()));
          return "no exception";
        });
    System.out.println(
        "P9   is the row there, although it threw? "
            + main.s.db.rows("select count(*) from lesson_34.quote where destination = 'KUL'"));
    show(
        "records: insertOffers",
        () -> {
          records.insertOffers(3, List.of(offer));
          return records.findOffers(3).size() + " rows";
        });

    System.out.println("\nP9 # JSON type handler, Jackson 3");
    var extras = main.context.getBean(ExtraMapper.class);
    var db = main.s.db;
    show(
        "write and read",
        () -> {
          extras.insert(1, new Extra(2, new Date(0)));
          return db.rows("select extra from lesson_34.extra where id = 1") + " " + extras.find(1);
        });
    db.run(
        "insert into lesson_34.extra values (2, '{\"pieces\":2,\"until\":0}')",
        "insert into lesson_34.extra values (3, '{\"pieces\":null,\"until\":0}')");
    show("a row of Jackson 2, the date is a number", () -> extras.find(2));
    show("a row of Jackson 2, null for an int", () -> extras.find(3));
    ExtraHandler.json = JsonMapper.builderWithJackson2Defaults().build();
    show("   the same with builderWithJackson2Defaults()", () -> extras.find(3));
    ExtraHandler.json = JsonMapper.shared();
  }

  static void show(String what, Supplier<?> code) {
    String result;
    try {
      result = String.valueOf(code.get());
    } catch (Throwable t) {
      result = "throws " + Steps.root(t);
    }
    System.out.printf("P9   %-48s %s%n", what, result);
  }
}
