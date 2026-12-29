package lab.data;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.support.TransactionTemplate;

/** P7: ten pieces of code. The table has 5 fares of ZZ and 3 of YY. */
class Snippets {
  record Snippet(String code, boolean transaction, Runnable work) {}

  final Map<String, Snippet> all = new LinkedHashMap<>();

  Snippets(Fares fares, Remarks remarks) {
    add(
        false,
        "findById(1); findById(1)",
        () -> {
          fares.findById(1L);
          fares.findById(1L);
        });
    add(
        true,
        "findById(1); findById(1)",
        () -> {
          fares.findById(1L);
          fares.findById(1L);
        });
    add(
        true,
        "findById(1); findByCode(the code of 1)",
        () -> {
          fares.findById(1L);
          fares.findByCode("F1");
        });
    add(
        true,
        "findAllById(1, 2, 3); findById(2)",
        () -> {
          fares.findAllById(List.of(1L, 2L, 3L));
          fares.findById(2L);
        });
    add(
        false,
        "Page findByCarrier(ZZ), page 0 of size 2",
        () -> fares.findByCarrier("ZZ", PageRequest.of(0, 2)));
    add(
        false,
        "Page findByCarrier(ZZ), page 0 of size 10",
        () -> fares.findByCarrier("ZZ", PageRequest.of(0, 10)));
    add(
        false,
        "Slice findSliceByCarrier(ZZ), page 0 of size 2",
        () -> fares.findSliceByCarrier("ZZ", PageRequest.of(0, 2)));
    add(true, "deleteByCarrier(YY), derived", () -> fares.deleteByCarrier("YY"));
    add(true, "remove(YY), @Modifying JPQL", () -> fares.remove("YY"));
    add(
        true,
        "setFare(getReferenceById(1)); remarks.save(remark)",
        () -> {
          var remark = new Remark();
          remark.setText("x");
          remark.setFare(fares.getReferenceById(1L));
          remarks.save(remark);
        });
  }

  private void add(boolean transaction, String code, Runnable work) {
    all.put("" + (all.size() + 1), new Snippet(code, transaction, work));
  }

  void run(String number, TransactionTemplate tx) {
    var s = all.get(number);
    if (s.transaction()) tx.executeWithoutResult(_ -> s.work().run());
    else s.work().run();
  }
}
