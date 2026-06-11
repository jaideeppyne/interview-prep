# Class 15 — Parking Lot (full runnable LLD)

Run:
```bash
cd 15_LLD_CaseStudies_I_ParkingLot_Elevator_VendingMachine/code
javac Main.java
java Main
```

A complete, thread-safe parking lot demonstrating the principal-level signals from the lecture:

- **Strategy** — `FeeStrategy` (hourly vs tiered-by-vehicle-type) and `SpotAllocationStrategy` (nearest-fit). The demo swaps the fee strategy at runtime to prove Open/Closed.
- **Information Expert** — `SpotType.fits(VehicleType)` keeps fit logic where the data is, not in a big `if`.
- **Thread-safe assignment** — per-spot `AtomicReference` CAS in `tryAssign`; no global lock on `park()`. Concurrent gates never double-assign. The final section races 6 threads for 4 car-fitting spots and asserts every issued ticket has a distinct spot.
- **Idempotent unpark** — calling `unpark()` twice on the same ticket is a no-op (second call returns $0).

What the output shows:
1. Parking 4 vehicles of different types into the smallest fitting spots.
2. Hourly fees (rounded up to the next hour).
3. Swapping to a tiered fee strategy with no change to the `ParkingLot`.
4. A concurrency test: 6 cars race for 4 car-fitting spots → exactly 4 park, 2 see FULL, no double-assignment.

The Elevator and Vending Machine designs (State + Strategy) are written up in the class `LECTURE.md`; the Vending Machine's State pattern is also runnable in Class 13's demo.
