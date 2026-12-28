package lab.jpa;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.util.ArrayList;
import java.util.List;

/** For the optional part: two mappings of the tables trip and leg, only orphanRemoval differs. */
class Trips {
    @Entity
    @Table(name = "trip")
    static class Trip {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
        @OneToMany(mappedBy = "trip", cascade = CascadeType.ALL) List<Leg> legs = new ArrayList<>();
    }

    @Entity
    @Table(name = "leg")
    static class Leg {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "trip_id") Trip trip;
    }

    @Entity
    @Table(name = "trip")
    static class OrphanTrip {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
        @OneToMany(mappedBy = "trip", cascade = CascadeType.ALL, orphanRemoval = true) List<OrphanLeg> legs = new ArrayList<>();
    }

    @Entity
    @Table(name = "leg")
    static class OrphanLeg {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "trip_id") OrphanTrip trip;
    }
}
