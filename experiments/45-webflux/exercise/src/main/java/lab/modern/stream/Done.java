package lab.modern.stream;

import lab.modern.model.Offer;

/** Data of the event named "done", the last one. The cheapest offer is null if there is none. */
public record Done(Offer cheapest) {}
