package cz.courierledger.portal;

import java.time.Duration;
import java.time.ZonedDateTime;

/** Tomorrow at the same local time, including clock changes. WorkManager may run later. */
public final class PortalReminderTime {
    private PortalReminderTime() {}

    public static long delayMillis(ZonedDateTime savedAt) {
        return Duration.between(savedAt, savedAt.plusDays(1)).toMillis();
    }
}
