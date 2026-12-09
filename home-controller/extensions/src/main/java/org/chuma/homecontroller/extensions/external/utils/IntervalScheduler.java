package org.chuma.homecontroller.extensions.external.utils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import org.apache.commons.lang3.Validate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.chuma.homecontroller.extensions.external.inverter.Scheduler;

public class IntervalScheduler {
    static Logger log = LoggerFactory.getLogger(IntervalScheduler.class.getName());
    List<String> scheduledIds = new ArrayList<>();
    private volatile List<TimeRange> tariffRanges = List.of();
    private final Runnable onIntervalStart;
    private final Runnable onIntervalEnd;

    public IntervalScheduler(Runnable onIntervalStart, Runnable onIntervalEnd) {
        this.onIntervalStart = onIntervalStart;
        this.onIntervalEnd = onIntervalEnd;
    }

    record TimeRange(LocalTime from, LocalTime to) {
    }

    public void setIntervals(String intervals) {
        tariffRanges = parseTariffRanges(intervals);
        Scheduler scheduler = Scheduler.getInstance();
        scheduler.removeScheduledTasks(scheduledIds);
        scheduledIds.clear();
        for (TimeRange range : tariffRanges) {
            scheduledIds.add(scheduler.scheduleTask(range.from, onIntervalStart));
            scheduledIds.add(scheduler.scheduleTask(range.to, onIntervalEnd));
        }
    }

    /**
     * Runs onIntervalStart() if the current time is in one of the defined intervals, onIntervalEnd() otherwise
     */
    public void applyCallback() {
        boolean inInterval = isInInterval();
        new Thread(() -> {
            try {
                log.info("Running applyCallback thread");
                if (inInterval) {
                    onIntervalStart.run();
                } else {
                    onIntervalEnd.run();
                }
                log.info("applyCallback thread finished");
            } catch (Exception e) {
                log.error("applyCallback thread failed", e);
            }
        }, this.getClass().getSimpleName()).start();
    }

    public boolean isInInterval() {
        LocalTime now = LocalTime.from(LocalDateTime.now());
        for (TimeRange range : tariffRanges) {
            if (range.from.isBefore(range.to)) {
                if (range.from.isBefore(now) && range.to.isAfter(now)) {
                    return true;
                }
            } else {
                // during midnight
                if (range.from.isBefore(now) || range.to.isAfter(now)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The first start of an interval after {@code now}; null without intervals. The midnight inside an interval
     * over midnight is no start, nor is a start inside another interval.
     */
    public LocalDateTime nextIntervalStart(LocalDateTime now) {
        return nextIntervalStart(tariffRanges, now);
    }

    /**
     * Whether the time is inside an interval; the start counts, the end does not.
     */
    public boolean contains(LocalDateTime time) {
        return overlaps(tariffRanges, time, time.plusNanos(1));
    }

    /**
     * Whether the time span [from, to) overlaps any interval on any day.
     */
    public boolean overlaps(LocalDateTime from, LocalDateTime to) {
        return overlaps(tariffRanges, from, to);
    }

    static LocalDateTime nextIntervalStart(List<TimeRange> ranges, LocalDateTime now) {
        LocalDateTime result = null;
        for (int day = 0; day <= 1; day++) {
            LocalDate date = now.toLocalDate().plusDays(day);
            for (TimeRange range : ranges) {
                LocalDateTime start = date.atTime(range.from);
                if (start.isAfter(now) && (result == null || start.isBefore(result))
                        && !overlaps(ranges, start.minusMinutes(1), start)) {
                    result = start;
                }
            }
        }
        return result;
    }

    static boolean overlaps(List<TimeRange> ranges, LocalDateTime from, LocalDateTime to) {
        for (TimeRange range : ranges) {
            if (range.from.equals(range.to)) {
                continue;
            }
            for (LocalDate date = from.toLocalDate().minusDays(1); !date.isAfter(to.toLocalDate()); date = date.plusDays(1)) {
                LocalDateTime start = date.atTime(range.from);
                LocalDateTime end = range.to.isAfter(range.from) ? date.atTime(range.to) : date.plusDays(1).atTime(range.to);
                if (start.isBefore(to) && end.isAfter(from)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Parses range string like "6:55-8:05;17:55-19:05" to pairs of times.
     */
    static List<TimeRange> parseTariffRanges(String str) {
        List<TimeRange> result = new ArrayList<>();
        final DateTimeFormatter formatter = DateTimeFormatter.ofPattern("H:mm");
        if (str != null && !str.isEmpty()) {
            for (String interval : str.split(";")) {
                String[] times = interval.split("-");
                Validate.isTrue(times.length == 2, "Invalid time interval '%s' of string %s", interval, str);
                result.add(new TimeRange(
                        LocalTime.parse(times[0], formatter),
                        LocalTime.parse(times[1], formatter)
                ));
            }
        }
        return result;
    }
}
