package org.chuma.homecontroller.extensions.external.utils;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import org.chuma.homecontroller.extensions.external.utils.IntervalScheduler.TimeRange;

public class IntervalSchedulerTest {
    private static final List<TimeRange> HOME = IntervalScheduler.parseTariffRanges("7:00-11:00;17:00-21:00");

    private static LocalDateTime t(String s) {
        return LocalDateTime.parse(s);
    }

    @Test
    public void testNextIntervalStart() {
        Assert.assertEquals(t("2026-12-09T07:00"), IntervalScheduler.nextIntervalStart(HOME, t("2026-12-08T22:10")));
        Assert.assertEquals(t("2026-12-08T17:00"), IntervalScheduler.nextIntervalStart(HOME, t("2026-12-08T12:00")));
        // inside a range: the next one
        Assert.assertEquals(t("2026-12-09T07:00"), IntervalScheduler.nextIntervalStart(HOME, t("2026-12-08T20:10")));
        // a start right now is not after now
        Assert.assertEquals(t("2026-12-08T17:00"), IntervalScheduler.nextIntervalStart(HOME, t("2026-12-08T07:00")));
    }

    @Test
    public void testNoIntervals() {
        Assert.assertNull(IntervalScheduler.nextIntervalStart(IntervalScheduler.parseTariffRanges(""), t("2026-12-08T22:10")));
        Assert.assertFalse(IntervalScheduler.overlaps(List.of(), t("2026-12-08T22:00"), t("2026-12-08T22:15")));
    }

    @Test
    public void testRangeOverMidnight() {
        List<TimeRange> night = IntervalScheduler.parseTariffRanges("22:00-6:00");
        Assert.assertEquals(t("2026-12-08T22:00"), IntervalScheduler.nextIntervalStart(night, t("2026-12-08T21:00")));
        // midnight inside the range is no start
        Assert.assertEquals(t("2026-12-09T22:00"), IntervalScheduler.nextIntervalStart(night, t("2026-12-08T23:00")));
        Assert.assertTrue(IntervalScheduler.overlaps(night, t("2026-12-09T05:45"), t("2026-12-09T06:00")));
        Assert.assertTrue(IntervalScheduler.overlaps(night, t("2026-12-09T00:00"), t("2026-12-09T00:15")));
        Assert.assertFalse(IntervalScheduler.overlaps(night, t("2026-12-09T06:00"), t("2026-12-09T06:15")));
        Assert.assertFalse(IntervalScheduler.overlaps(night, t("2026-12-08T21:45"), t("2026-12-08T22:00")));
    }

    @Test
    public void testRangeSplitAtMidnight() {
        List<TimeRange> split = IntervalScheduler.parseTariffRanges("22:00-0:00;0:00-6:00");
        Assert.assertEquals(t("2026-12-09T22:00"), IntervalScheduler.nextIntervalStart(split, t("2026-12-08T23:00")));
    }

    @Test
    public void testOverlaps() {
        Assert.assertTrue(IntervalScheduler.overlaps(HOME, t("2026-12-08T07:00"), t("2026-12-08T07:15")));
        Assert.assertTrue(IntervalScheduler.overlaps(HOME, t("2026-12-08T20:45"), t("2026-12-08T21:00")));
        Assert.assertFalse(IntervalScheduler.overlaps(HOME, t("2026-12-08T21:00"), t("2026-12-08T21:15")));
        Assert.assertFalse(IntervalScheduler.overlaps(HOME, t("2026-12-08T06:45"), t("2026-12-08T07:00")));
    }

    @Test
    public void testContainsCountsTheStartOnly() {
        IntervalScheduler scheduler = new IntervalScheduler(() -> {
        }, () -> {
        });
        scheduler.setIntervals("7:00-21:00");
        Assert.assertFalse(scheduler.contains(t("2026-12-08T06:59:59")));
        Assert.assertTrue(scheduler.contains(t("2026-12-08T07:00")));
        Assert.assertTrue(scheduler.contains(t("2026-12-08T20:59:59")));
        Assert.assertFalse(scheduler.contains(t("2026-12-08T21:00")));

        scheduler.setIntervals("22:00-6:00");
        Assert.assertTrue(scheduler.contains(t("2026-12-08T23:30")));
        Assert.assertTrue(scheduler.contains(t("2026-12-09T00:00")));
        Assert.assertFalse(scheduler.contains(t("2026-12-09T06:00")));

        scheduler.setIntervals("");
        Assert.assertFalse(scheduler.contains(t("2026-12-08T12:00")));
    }

    @Test
    public void testPartialSlotOverlaps() {
        List<TimeRange> odd = IntervalScheduler.parseTariffRanges("6:55-8:05;22:01-23:00");
        Assert.assertTrue(IntervalScheduler.overlaps(odd, t("2026-12-08T06:45"), t("2026-12-08T07:00")));
        Assert.assertTrue(IntervalScheduler.overlaps(odd, t("2026-12-08T08:00"), t("2026-12-08T08:15")));
        Assert.assertTrue(IntervalScheduler.overlaps(odd, t("2026-12-08T22:00"), t("2026-12-08T22:15")));
        Assert.assertFalse(IntervalScheduler.overlaps(odd, t("2026-12-08T21:45"), t("2026-12-08T22:00")));
    }
}
