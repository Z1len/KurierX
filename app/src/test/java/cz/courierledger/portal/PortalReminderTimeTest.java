package cz.courierledger.portal;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class PortalReminderTimeTest {
    private void check(int month, int day, int hours) {
        var saved = ZonedDateTime.of(2026, month, day, 12, 56, 0, 0, ZoneId.of("Europe/Prague"));
        assertEquals(TimeUnit.HOURS.toMillis(hours), PortalReminderTime.delayMillis(saved));
    }

    @Test public void sameLocalTimeTomorrow() {
        check(12, 26, 24);
        check(12, 31, 24);
    }

    @Test public void respectsPragueClockChanges() {
        check(3, 28, 23);
        check(10, 24, 25);
    }
}
