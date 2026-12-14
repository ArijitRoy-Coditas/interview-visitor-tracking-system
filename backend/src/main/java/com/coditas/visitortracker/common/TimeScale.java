package com.coditas.visitortracker.common;

import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * Converts configured durations to real durations. In production the factor is 1.
 * For automated tests it can be raised (e.g. 30 => "1 minute" lasts 2 seconds) so a full
 * overtime/alert/extension cycle can be verified in seconds instead of hours.
 */
@Component
public class TimeScale {
    private final double factor;

    public TimeScale(AppProperties props) {
        this.factor = props.timeScale() <= 0 ? 1 : props.timeScale();
    }

    public Duration minutes(int minutes) { return Duration.ofMillis(Math.round(minutes * 60_000.0 / factor)); }
    public Duration seconds(int seconds) { return Duration.ofMillis(Math.round(seconds * 1_000.0 / factor)); }
    public double factor() { return factor; }
}
