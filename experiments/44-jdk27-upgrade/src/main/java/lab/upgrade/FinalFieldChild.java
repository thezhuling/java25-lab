package lab.upgrade;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.gson.Gson;
import com.google.gson.internal.GsonBuildConfig;
import tools.jackson.databind.json.JsonMapper;

/// - `own` changes a final field itself
/// - `json` lets three libraries read into the same class
/// - `json-apart` gives Gson a class of its own
class FinalFieldChild {
  static class Price {
    private final int cents;

    Price(int cents) {
      this.cents = cents;
    }
  }

  /** A class as Lombok users write it: final field, constructor without arguments, getter. */
  public static class Ticket {
    private final String seat;

    public Ticket() {
      this.seat = String.valueOf("none");
    }

    public String getSeat() {
      return seat;
    }
  }

  public static class GsonTicket {
    private final String seat;

    public GsonTicket() {
      this.seat = String.valueOf("none");
    }
  }

  interface Reader {
    String seat(String json) throws Exception;
  }

  public static void main(String[] args) throws Exception {
    if (args[0].equals("own")) own();
    else {
      var apart = args[0].equals("json-apart");
      var jackson2 = new ObjectMapper();
      var jackson3 = JsonMapper.builder().build();
      json("Jackson " + jackson2.version(), j -> jackson2.readValue(j, Ticket.class).getSeat());
      var gson = new Gson();
      json(
          "Gson " + GsonBuildConfig.VERSION,
          j ->
              apart
                  ? gson.fromJson(j, GsonTicket.class).seat
                  : gson.fromJson(j, Ticket.class).getSeat());
      json("Jackson " + jackson3.version(), j -> jackson3.readValue(j, Ticket.class).getSeat());
    }
  }

  private static void own() throws Exception {
    var price = new Price(100);
    var field = Price.class.getDeclaredField("cents");
    field.setAccessible(true);
    try {
      field.set(price, 200);
      System.out.println("R no exception, cents is " + price.cents);
    } catch (IllegalAccessException e) {
      System.out.println("R " + e.getClass().getSimpleName() + ", cents is " + price.cents);
    }
  }

  private static void json(String library, Reader reader) {
    try {
      System.out.println("R " + library + ": seat " + reader.seat("{\"seat\":\"12A\"}"));
    } catch (Exception e) {
      Throwable root = e;
      while (root.getCause() != null) root = root.getCause();
      System.out.println(
          "R "
              + library
              + ": "
              + e.getClass().getSimpleName()
              + (root == e ? "" : ", cause " + root.getClass().getSimpleName()));
    }
  }
}
