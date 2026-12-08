package org.chuma.homecontroller.extensions.external.inverter;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import org.junit.Assert;
import org.junit.Test;

import org.chuma.homecontroller.extensions.external.inverter.ElectricitySpotPriceMonitor.IntervalPrice;
import org.chuma.homecontroller.extensions.external.inverter.ForceChargePlanner.Plan;
import org.chuma.homecontroller.extensions.external.inverter.ForceChargePlanner.Slot;
import org.chuma.homecontroller.extensions.external.utils.IntervalScheduler;

public class ForceChargePlannerTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 8);
    private static final LocalDate TOMORROW = TODAY.plusDays(1);
    private static final int CAPACITY_WH = 10_000;
    private static final int CHARGE_W = 4800;

    private static LocalDateTime t(String s) {
        return LocalDateTime.parse(s);
    }

    /**
     * 15-minute prices of the given days, the price of a slot given by its local time.
     */
    static IntervalPrice[] prices(Function<LocalDateTime, Double> price, LocalDate... days) {
        List<IntervalPrice> result = new ArrayList<>();
        for (LocalDate day : days) {
            for (LocalDateTime t = day.atStartOfDay(); t.toLocalDate().equals(day); t = t.plusMinutes(15)) {
                long millis = t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
                result.add(new IntervalPrice(millis, price.apply(t), 1.71, 0.54));
            }
        }
        return result.toArray(new IntervalPrice[0]);
    }

    /**
     * Cheapest at 3:00, more expensive the farther from it.
     */
    private static double night(LocalDateTime t) {
        double hours = t.getHour() + t.getMinute() / 60.0;
        double fromThree = Math.min(Math.abs(hours - 3), 24 - Math.abs(hours - 3));
        return 2 + fromThree / 2;
    }

    private static IntervalScheduler ranges(String ranges) {
        IntervalScheduler scheduler = new IntervalScheduler(() -> {
        }, () -> {
        });
        scheduler.setIntervals(ranges);
        return scheduler;
    }

    private static final IntervalScheduler HOME = ranges("7:00-11:00;17:00-21:00");

    private static Plan plan(IntervalPrice[] prices, String firstStart, String deadline, double soc, int target,
                             IntervalScheduler highTariff) {
        return ForceChargePlanner.plan(prices, t(firstStart), t(deadline), soc, target, highTariff::overlaps,
                CAPACITY_WH, CHARGE_W);
    }

    private static List<LocalDateTime> starts(Plan plan) {
        return plan.slots().stream().map(Slot::from).toList();
    }

    @Test
    public void testPricesEnd() {
        IntervalPrice[] both = prices(ForceChargePlannerTest::night, TODAY, TOMORROW);
        Assert.assertEquals(t("2026-12-10T00:00"), ForceChargePlanner.pricesEnd(both, t("2026-12-08T20:10")));
        IntervalPrice[] today = prices(ForceChargePlannerTest::night, TODAY);
        Assert.assertEquals(t("2026-12-09T00:00"), ForceChargePlanner.pricesEnd(today, t("2026-12-08T20:10")));
        // no price for the slot of now
        Assert.assertNull(ForceChargePlanner.pricesEnd(today, t("2026-12-09T00:10")));
        Assert.assertNull(ForceChargePlanner.pricesEnd(null, t("2026-12-08T20:10")));
    }

    @Test
    public void testPricesEndAtAGap() {
        IntervalPrice[] all = prices(ForceChargePlannerTest::night, TODAY);
        List<IntervalPrice> gap = new ArrayList<>(List.of(all));
        gap.remove(90);
        Assert.assertEquals(t("2026-12-08T22:30"), ForceChargePlanner.pricesEnd(gap.toArray(new IntervalPrice[0]), t("2026-12-08T20:10")));
    }

    @Test
    public void testCheapestSlots() {
        IntervalPrice[] prices = prices(ForceChargePlannerTest::night, TODAY, TOMORROW);
        // 35 -> 100 %: 6.5 kWh at 1.2 kWh a slot -> 6 slots, the cheapest around 3:00
        Plan plan = plan(prices, "2026-12-08T20:16", "2026-12-09T07:00", 35, 100, HOME);

        Assert.assertEquals(6, plan.slots().size());
        Assert.assertEquals(t("2026-12-09T02:30"), plan.slots().get(0).from());
        Assert.assertEquals(t("2026-12-09T04:00"), plan.slots().get(5).to());
        Assert.assertEquals(6.5, plan.kwh(), 1e-9);
        Assert.assertEquals(0.5, plan.slots().get(5).kwh(), 1e-9);
        Assert.assertEquals(100, plan.finalSoc(), 1e-9);
        double cost = plan.slots().stream().mapToDouble(s -> s.kwh() * s.price()).sum();
        Assert.assertEquals(cost, plan.cost(), 1e-9);
    }

    @Test
    public void testSlotCountRoundsUp() {
        IntervalPrice[] prices = prices(ForceChargePlannerTest::night, TODAY, TOMORROW);
        // 12 % is 1.2 kWh, exactly one slot
        Assert.assertEquals(1, plan(prices, "2026-12-08T22:00", "2026-12-09T07:00", 88, 100, HOME).slots().size());
        Assert.assertEquals(2, plan(prices, "2026-12-08T22:00", "2026-12-09T07:00", 87, 100, HOME).slots().size());
        Assert.assertEquals(1, plan(prices, "2026-12-08T22:00", "2026-12-09T07:00", 99, 100, HOME).slots().size());
    }

    @Test
    public void testNothingToChargeAtTheTarget() {
        IntervalPrice[] prices = prices(ForceChargePlannerTest::night, TODAY, TOMORROW);
        Plan plan = plan(prices, "2026-12-08T22:00", "2026-12-09T07:00", 100, 100, HOME);

        Assert.assertTrue(plan.slots().isEmpty());
        Assert.assertEquals(0, plan.kwh(), 0);
        Assert.assertEquals(100, plan.finalSoc(), 0);
        Assert.assertTrue(plan(prices, "2026-12-08T22:00", "2026-12-09T07:00", 90, 80, HOME).slots().isEmpty());
    }

    @Test
    public void testHighTariffSlotsAreNoCandidates() {
        // the cheapest slots are inside the high tariff
        IntervalPrice[] prices = prices(t -> t.getHour() >= 17 && t.getHour() < 21 ? 1.0 : 5.0, TODAY, TOMORROW);
        Plan plan = plan(prices, "2026-12-08T12:00", "2026-12-09T07:00", 76, 100, HOME);

        Assert.assertEquals(2, plan.slots().size());
        plan.slots().forEach(s -> Assert.assertFalse(s.toString(), HOME.overlaps(s.from(), s.to())));
    }

    @Test
    public void testPartlyOverlappingSlotIsNoCandidate() {
        IntervalScheduler odd = ranges("6:55-8:05;22:01-23:00");
        IntervalPrice[] prices = prices(t -> t.equals(t("2026-12-08T22:00")) || t.equals(t("2026-12-09T06:45")) ? 0.5 : 3.0,
                TODAY, TOMORROW);
        Plan plan = plan(prices, "2026-12-08T21:00", "2026-12-09T06:55", 88, 100, odd);

        Assert.assertEquals(List.of(t("2026-12-09T06:30")), starts(plan));
    }

    @Test
    public void testFirstStartLimitsTheCandidates() {
        // the cheapest slot starts before the first one that can still be decided
        IntervalPrice[] prices = prices(t -> t.equals(t("2026-12-08T22:00")) ? 0.5 : 3.0, TODAY, TOMORROW);

        Assert.assertEquals(List.of(t("2026-12-08T22:00")), starts(plan(prices, "2026-12-08T22:00", "2026-12-09T07:00", 88, 100, HOME)));
        Assert.assertNotEquals(List.of(t("2026-12-08T22:00")), starts(plan(prices, "2026-12-08T22:01", "2026-12-09T07:00", 88, 100, HOME)));
    }

    @Test
    public void testSlotPastTheDeadlineIsNoCandidate() {
        IntervalPrice[] prices = prices(t -> t.equals(t("2026-12-09T06:45")) ? 0.5 : 3.0, TODAY, TOMORROW);
        // a deadline at 6:50 cuts the 6:45 slot
        Plan plan = ForceChargePlanner.plan(prices, t("2026-12-09T05:00"), t("2026-12-09T06:50"), 88, 100,
                (a, b) -> false, CAPACITY_WH, CHARGE_W);

        Assert.assertEquals(1, plan.slots().size());
        Assert.assertNotEquals(t("2026-12-09T06:45"), plan.slots().get(0).from());
    }

    @Test
    public void testTiesGoToTheLaterSlot() {
        IntervalPrice[] prices = prices(t -> 3.0, TODAY, TOMORROW);
        Plan plan = plan(prices, "2026-12-08T22:00", "2026-12-09T07:00", 76, 100, HOME);

        Assert.assertEquals(List.of(t("2026-12-09T06:30"), t("2026-12-09T06:45")), starts(plan));
    }

    @Test
    public void testNegativePricesAreCandidates() {
        IntervalPrice[] prices = prices(t -> t.equals(t("2026-12-09T01:00")) ? -0.5 : 3.0, TODAY, TOMORROW);
        Plan plan = plan(prices, "2026-12-08T22:00", "2026-12-09T07:00", 88, 100, HOME);

        Assert.assertEquals(List.of(t("2026-12-09T01:00")), starts(plan));
        Assert.assertEquals(-0.6, plan.cost(), 1e-9);
    }

    @Test
    public void testNoSlotLeft() {
        IntervalPrice[] prices = prices(ForceChargePlannerTest::night, TODAY, TOMORROW);
        Plan plan = plan(prices, "2026-12-09T06:50", "2026-12-09T07:00", 50, 100, HOME);

        Assert.assertTrue(plan.slots().isEmpty());
        Assert.assertEquals(50, plan.finalSoc(), 0);
    }

    @Test
    public void testFewerCandidatesThanNeeded() {
        IntervalPrice[] prices = prices(ForceChargePlannerTest::night, TODAY, TOMORROW);
        Plan plan = plan(prices, "2026-12-09T06:00", "2026-12-09T07:00", 20, 100, HOME);

        Assert.assertEquals(4, plan.slots().size());
        Assert.assertEquals(4.8, plan.kwh(), 1e-9);
        Assert.assertEquals(68, plan.finalSoc(), 1e-9);
    }

    @Test
    public void testRangeOverMidnight() {
        IntervalScheduler night = ranges("22:00-6:00");
        IntervalPrice[] prices = prices(ForceChargePlannerTest::night, TODAY, TOMORROW);
        // switched on at 23:00: the window runs to 22:00 tomorrow, the cheap night slots are high tariff
        Plan plan = plan(prices, "2026-12-08T23:06", "2026-12-09T22:00", 88, 100, night);

        Assert.assertEquals(List.of(t("2026-12-09T06:00")), starts(plan));
    }

    @Test
    public void testSwitchedOnInsideTheHighTariff() {
        IntervalPrice[] prices = prices(t -> t.toLocalDate().equals(TODAY) && t.getHour() < 22 ? 1.0 : 3.0, TODAY, TOMORROW);
        // 20:10 inside 17:00-21:00: the first candidate is the 21:00 slot
        Plan plan = plan(prices, "2026-12-08T20:16", "2026-12-09T07:00", 76, 100, HOME);

        Assert.assertEquals(List.of(t("2026-12-08T21:30"), t("2026-12-08T21:45")), starts(plan));
    }

    @Test
    public void testSlotStart() {
        Assert.assertEquals(t("2026-12-08T20:00"), ForceChargePlanner.slotStart(t("2026-12-08T20:14:59")));
        Assert.assertEquals(t("2026-12-08T20:15"), ForceChargePlanner.slotStart(t("2026-12-08T20:15")));
    }
}
