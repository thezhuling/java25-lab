package lab.gatherers;

record Offer(String flightNo, String supplier, int price) {
  /** For big inputs: 100 different flights, the price is the position in the stream. */
  static Offer nth(int i) {
    return new Offer("XA" + i % 100, "alpha", i);
  }
}
