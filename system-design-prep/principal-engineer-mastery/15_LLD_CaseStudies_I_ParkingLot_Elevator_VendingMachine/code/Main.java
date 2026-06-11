import java.util.*;
import java.util.concurrent.atomic.*;

/**
 * Class 15 — Parking Lot (full runnable LLD).
 * Single-file, nested-class style like the chess_lld_java reference.
 *
 *   javac Main.java && java Main
 *
 * Highlights:
 *  - Strategy: FeeStrategy (hourly vs flat+hourly tiers) and SpotAllocationStrategy
 *  - Polymorphic Vehicle / SpotType fit logic (Information Expert)
 *  - Thread-safe assignment (AtomicReference CAS per spot) so concurrent gates never double-assign
 */
public class Main {

    enum VehicleType { BIKE, CAR, TRUCK, EV }
    enum SpotType {
        MOTORCYCLE, COMPACT, LARGE, EV;
        // Which spot types can hold which vehicle (smallest-fitting first handled by allocator).
        boolean fits(VehicleType v) {
            return switch (this) {
                case MOTORCYCLE -> v == VehicleType.BIKE;
                case COMPACT    -> v == VehicleType.BIKE || v == VehicleType.CAR || v == VehicleType.EV;
                case LARGE      -> true;                              // large fits anything
                case EV         -> v == VehicleType.EV;
            };
        }
    }

    static final class Vehicle {
        final String plate; final VehicleType type;
        Vehicle(String plate, VehicleType type){ this.plate = plate; this.type = type; }
    }

    static final class ParkingSpot {
        final String id; final SpotType type;
        private final AtomicReference<Vehicle> occupant = new AtomicReference<>(); // null = free
        ParkingSpot(String id, SpotType type){ this.id = id; this.type = type; }

        boolean isFree(){ return occupant.get() == null; }
        boolean isOccupiedBy(Vehicle v){ return occupant.get() == v; }

        /** Atomically take this spot iff free and it fits. Returns true on success. */
        boolean tryAssign(Vehicle v){
            if (!type.fits(v.type)) return false;
            return occupant.compareAndSet(null, v);
        }
        void release(){ occupant.set(null); }
    }

    static final class Level {
        final int floor; final List<ParkingSpot> spots = new ArrayList<>();
        Level(int floor){ this.floor = floor; }
        Level add(ParkingSpot s){ spots.add(s); return this; }
    }

    static final class Ticket {
        final String id; final Vehicle vehicle; final ParkingSpot spot; final long entryMillis;
        Ticket(String id, Vehicle v, ParkingSpot s, long t){ this.id=id; vehicle=v; spot=s; entryMillis=t; }
    }

    // ---- Strategy: spot allocation ----
    interface SpotAllocationStrategy { ParkingSpot allocate(List<Level> levels, Vehicle v); }
    /** Nearest-fit: scan floors in order, take the first fitting free spot (atomically). */
    static final class NearestFit implements SpotAllocationStrategy {
        public ParkingSpot allocate(List<Level> levels, Vehicle v){
            for (Level lvl : levels)
                for (ParkingSpot s : lvl.spots)
                    if (s.type.fits(v.type) && s.tryAssign(v)) return s;
            return null;                                              // lot full for this type
        }
    }

    // ---- Strategy: fee ----
    interface FeeStrategy { double compute(Ticket t, long exitMillis); String name(); }
    /** Flat hourly rate, rounded up to the next hour. */
    static final class HourlyFee implements FeeStrategy {
        private final double perHour; HourlyFee(double r){ perHour = r; }
        public double compute(Ticket t, long exit){
            long hours = Math.max(1, (long)Math.ceil((exit - t.entryMillis) / 3_600_000.0));
            return hours * perHour;
        }
        public String name(){ return "hourly@" + perHour; }
    }
    /** Tiered by vehicle type: bigger vehicles cost more per hour. */
    static final class TieredFee implements FeeStrategy {
        public double compute(Ticket t, long exit){
            long hours = Math.max(1, (long)Math.ceil((exit - t.entryMillis) / 3_600_000.0));
            double rate = switch (t.vehicle.type) { case BIKE -> 1.0; case CAR, EV -> 2.0; case TRUCK -> 4.0; };
            return hours * rate;
        }
        public String name(){ return "tiered-by-type"; }
    }

    static final class ParkingLot {
        private final List<Level> levels; private final SpotAllocationStrategy allocator;
        private FeeStrategy feeStrategy; private final AtomicInteger ticketSeq = new AtomicInteger(0);
        ParkingLot(List<Level> levels, SpotAllocationStrategy a, FeeStrategy f){
            this.levels = levels; this.allocator = a; this.feeStrategy = f;
        }
        void setFeeStrategy(FeeStrategy f){ this.feeStrategy = f; }

        Ticket park(Vehicle v, long now){
            ParkingSpot s = allocator.allocate(levels, v);
            if (s == null) { System.out.println("    FULL: no spot for " + v.plate + " (" + v.type + ")"); return null; }
            Ticket t = new Ticket("T" + ticketSeq.incrementAndGet(), v, s, now);
            System.out.println("    parked " + v.plate + " (" + v.type + ") at " + s.id + " [" + s.type + "] ticket " + t.id);
            return t;
        }
        double unpark(Ticket t, long exit){
            if (!t.spot.isOccupiedBy(t.vehicle)) {
                System.out.println("    already unparked: " + t.vehicle.plate);
                return 0;
            }
            double fee = feeStrategy.compute(t, exit);
            t.spot.release();
            System.out.printf("    unparked %s from %s -> fee $%.2f (%s)%n", t.vehicle.plate, t.spot.id, fee, feeStrategy.name());
            return fee;
        }
        int freeSpots(){ int n=0; for (Level l: levels) for (ParkingSpot s: l.spots) if (s.isFree()) n++; return n; }
    }

    // ---- Elevator (minimal SCAN demo) ----
    enum Direction { UP, DOWN, IDLE }
    static final class ElevatorCar {
        int floor = 0; Direction dir = Direction.IDLE;
        final TreeSet<Integer> upStops = new TreeSet<>(), downStops = new TreeSet<>(Comparator.reverseOrder());

        void request(int target){
            if (target > floor) upStops.add(target); else if (target < floor) downStops.add(target);
            if (dir == Direction.IDLE) dir = target >= floor ? Direction.UP : Direction.DOWN;
        }
        void step(){
            if (dir == Direction.UP) {
                if (!upStops.isEmpty()) { floor = upStops.pollFirst(); if (upStops.isEmpty()) dir = Direction.DOWN; }
                else if (!downStops.isEmpty()) dir = Direction.DOWN; else dir = Direction.IDLE;
            } else if (dir == Direction.DOWN) {
                if (!downStops.isEmpty()) { floor = downStops.pollFirst(); if (downStops.isEmpty()) dir = Direction.UP; }
                else if (!upStops.isEmpty()) dir = Direction.UP; else dir = Direction.IDLE;
            }
        }
    }

    static List<Level> sampleLot(){
        Level g = new Level(0)
            .add(new ParkingSpot("G-M1", SpotType.MOTORCYCLE))
            .add(new ParkingSpot("G-C1", SpotType.COMPACT))
            .add(new ParkingSpot("G-C2", SpotType.COMPACT))
            .add(new ParkingSpot("G-EV1", SpotType.EV));
        Level one = new Level(1)
            .add(new ParkingSpot("1-L1", SpotType.LARGE))
            .add(new ParkingSpot("1-C3", SpotType.COMPACT));
        return List.of(g, one);
    }

    public static void main(String[] args) {
        long HOUR = 3_600_000L, t0 = 0;
        ParkingLot lot = new ParkingLot(sampleLot(), new NearestFit(), new HourlyFee(3.0));
        System.out.println("== Park vehicles (free spots=" + lot.freeSpots() + ") ==");
        Ticket car  = lot.park(new Vehicle("KA-01-CAR", VehicleType.CAR),  t0);
        Ticket bike = lot.park(new Vehicle("KA-02-BIK", VehicleType.BIKE), t0);
        Ticket ev   = lot.park(new Vehicle("KA-03-EV",  VehicleType.EV),   t0);
        Ticket trk  = lot.park(new Vehicle("KA-04-TRK", VehicleType.TRUCK),t0);
        System.out.println("  free spots now = " + lot.freeSpots());

        System.out.println("== Unpark with HOURLY fee ==");
        lot.unpark(car, t0 + 2*HOUR + 5*60_000);     // 2h5m -> rounds up to 3h -> $9
        lot.unpark(bike, t0 + 1*HOUR);               // 1h -> $3

        System.out.println("== Swap to TIERED fee strategy (Open/Closed) ==");
        lot.setFeeStrategy(new TieredFee());
        lot.unpark(ev,  t0 + 3*HOUR);                // EV 3h @ $2 = $6
        lot.unpark(trk, t0 + 1*HOUR);                // truck 1h @ $4 = $4
        System.out.println("  free spots now = " + lot.freeSpots());

        System.out.println("== Concurrency: 6 cars race for 4 fitting spots ==");
        ParkingLot lot2 = new ParkingLot(sampleLot(), new NearestFit(), new HourlyFee(2.0));
        // COMPACT/LARGE fit a CAR -> G-C1,G-C2,1-L1,1-C3 = 4 spots fit a car (EV is EV-only).
        int N = 6;
        List<Thread> threads = new ArrayList<>();
        List<Ticket> issued = Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < N; i++) {
            final int id = i;
            Thread th = new Thread(() -> {
                Ticket t = lot2.park(new Vehicle("RACE-" + id, VehicleType.CAR), 0);
                if (t != null) issued.add(t);
            });
            threads.add(th);
        }
        threads.forEach(Thread::start);
        threads.forEach(t -> { try { t.join(); } catch (InterruptedException e){ Thread.currentThread().interrupt(); } });
        // Assert no spot was double-assigned: all issued tickets have distinct spots.
        Set<String> usedSpots = new HashSet<>();
        boolean ok = true;
        for (Ticket t : issued) if (!usedSpots.add(t.spot.id)) ok = false;
        System.out.println("  cars parked = " + issued.size() + ", distinct spots = " + usedSpots.size()
                + " -> no double-assignment: " + ok);

        System.out.println("== Elevator SCAN (minimal) ==");
        ElevatorCar lift = new ElevatorCar();
        lift.request(5); lift.request(3); lift.request(7);
        for (int i = 0; i < 8; i++) { lift.step(); System.out.println("    floor=" + lift.floor + " dir=" + lift.dir); }
    }
}
