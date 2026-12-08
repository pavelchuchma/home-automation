package org.chuma.homecontroller.extensions.external.inverter;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

import org.chuma.homecontroller.extensions.external.inverter.ElectricitySpotPriceMonitor.IntervalPrice;

/**
 * Chooses the cheapest 15-minute slots for charging the battery from the grid before a deadline. Pure
 * functions, no I/O. See doc/inverter.md, "Force charge".
 */
public final class ForceChargePlanner {
    public static final int SLOT_MINUTES = 15;
    private static final long SLOT_MILLIS = SLOT_MINUTES * 60_000L;

    private ForceChargePlanner() {
    }

    /**
     * A slot that charges.
     *
     * @param kwh energy it is expected to put into the battery
     */
    public record Slot(LocalDateTime from, double price, double kwh) {
        public LocalDateTime to() {
            return from.plusMinutes(SLOT_MINUTES);
        }
    }

    /**
     * @param slots the charging slots by time
     * @param finalSoc SoC expected at the end of the last slot
     */
    public record Plan(List<Slot> slots, double kwh, double cost, double finalSoc) {
    }

    /**
     * End of the prices published without a gap from the slot containing now; null without a price for now.
     */
    public static LocalDateTime pricesEnd(IntervalPrice[] prices, LocalDateTime now) {
        Map<Long, Double> byTime = priceMap(prices);
        ZoneId zone = ZoneId.systemDefault();
        long t = toMillis(slotStart(now), zone);
        if (!byTime.containsKey(t)) {
            return null;
        }
        while (byTime.containsKey(t)) {
            t += SLOT_MILLIS;
        }
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(t), zone);
    }

    /**
     * Picks the cheapest slots that charge the battery from {@code soc} to {@code targetSoc}. Candidates are the
     * whole slots from {@code firstStart} that end by the deadline, have a price and are not excluded; ties go to
     * the later slot.
     *
     * @param excluded tells whether a slot [from, to) may not charge, i.e. overlaps the high tariff
     */
    public static Plan plan(IntervalPrice[] prices, LocalDateTime firstStart, LocalDateTime deadline, double soc,
                            int targetSoc, BiPredicate<LocalDateTime, LocalDateTime> excluded, int capacityWh,
                            int chargePowerW) {
        double slotKwh = chargePowerW / 1000.0 * SLOT_MINUTES / 60;
        double needKwh = Math.max(0, (targetSoc - soc) / 100 * capacityWh / 1000);
        int count = (int)Math.ceil(needKwh / slotKwh - 1e-9);

        Map<Long, Double> byTime = priceMap(prices);
        ZoneId zone = ZoneId.systemDefault();
        List<Slot> candidates = new ArrayList<>();
        for (LocalDateTime t = slotStart(firstStart.plusMinutes(SLOT_MINUTES).minusNanos(1));
             !t.plusMinutes(SLOT_MINUTES).isAfter(deadline); t = t.plusMinutes(SLOT_MINUTES)) {
            Double price = byTime.get(toMillis(t, zone));
            if (price != null && !excluded.test(t, t.plusMinutes(SLOT_MINUTES))) {
                candidates.add(new Slot(t, price, 0));
            }
        }
        candidates.sort(Comparator.comparingDouble(Slot::price).thenComparing(Slot::from, Comparator.reverseOrder()));
        List<Slot> chosen = new ArrayList<>(candidates.subList(0, Math.min(count, candidates.size())));
        chosen.sort(Comparator.comparing(Slot::from));

        List<Slot> slots = new ArrayList<>();
        double kwh = 0;
        double cost = 0;
        for (Slot s : chosen) {
            double slotCharge = Math.min(slotKwh, needKwh - kwh);
            slots.add(new Slot(s.from(), s.price(), slotCharge));
            kwh += slotCharge;
            cost += slotCharge * s.price();
        }
        return new Plan(slots, kwh, cost, soc + kwh * 1000 / capacityWh * 100);
    }

    /**
     * Price of the slot starting at the time; null when it is not known.
     */
    public static Double priceAt(IntervalPrice[] prices, LocalDateTime slotStart) {
        return priceMap(prices).get(toMillis(slotStart, ZoneId.systemDefault()));
    }

    /**
     * Start of the slot containing the time.
     */
    public static LocalDateTime slotStart(LocalDateTime time) {
        LocalDateTime minute = time.withSecond(0).withNano(0);
        return minute.minusMinutes(minute.getMinute() % SLOT_MINUTES);
    }

    private static Map<Long, Double> priceMap(IntervalPrice[] prices) {
        Map<Long, Double> result = new HashMap<>();
        if (prices != null) {
            for (IntervalPrice p : prices) {
                result.put(p.time(), p.price());
            }
        }
        return result;
    }

    private static long toMillis(LocalDateTime time, ZoneId zone) {
        return time.atZone(zone).toInstant().toEpochMilli();
    }
}
