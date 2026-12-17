package org.chuma.homecontroller.controller.controller;

public interface LouversController {
    String getId();

    String getLabel();

    Activity getActivity();

    boolean isUp();

    boolean isDown();

    /**
     * @return 0 - open, 1 - closed
     */
    double getPosition();

    /**
     * @return 0 - horizontal (open), 1 - closed
     */
    double getOffset();

    /**
     * @return time in ms the louvers need to reach the down position; the whole way down if the position is unknown
     */
    int getRemainingDownMs();

    void up();

    void blind();

    /**
     * @param startDelayMs time to stay stopped before the movement starts; any later command cancels it
     */
    void blind(int startDelayMs);

    /**
     * @param offset 0 - horizontal (open), 1 - closed
     */
    void outshine(double offset);

    /**
     * @param offset       0 - horizontal (open), 1 - closed
     * @param startDelayMs time to stay stopped before the movement starts; any later command cancels it
     */
    void outshine(double offset, int startDelayMs);

    /**
     * Down and closed as {@link #blind()}, for the tuning mode of a wall switch. Louvers that are down and closed by
     * the estimate move down anyway, at most for the time the slats take to close, and the estimate stays at the
     * bottom: it counts the relay time only and the louvers can be above it. {@link #stop()} ends the movement.
     */
    void tuneDown();

    void stop();
}
