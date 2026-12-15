package de.danoeh.antennapod.net.download.service.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.app.Notification;
import android.content.Context;

import androidx.test.platform.app.InstrumentationRegistry;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Feedback #32: new-episode notifications name the episode, not only the show. */
@RunWith(RobolectricTestRunner.class)
public class NewEpisodesNotificationTest {

    private static Notification build(String feedTitle, int count, String... titles) {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        return NewEpisodesNotification.buildNotification(context, feedTitle, count, Arrays.asList(titles)).build();
    }

    private static String text(Notification n, String key) {
        CharSequence value = n.extras.getCharSequence(key);
        return value == null ? null : value.toString();
    }

    @Test
    public void oneEpisodeShowsItsTitleUnderTheShow() {
        Notification n = build("StarTalk", 1, "Cosmic Queries – Black Holes");
        assertEquals("StarTalk", text(n, Notification.EXTRA_TITLE));
        assertEquals("Cosmic Queries – Black Holes", text(n, Notification.EXTRA_TEXT));
    }

    @Test
    public void severalEpisodesListTheirTitles() {
        Notification n = build("The Daily", 2, "Tuesday", "Monday");
        assertEquals("The Daily", text(n, Notification.EXTRA_TITLE));
        assertEquals("2 new episodes", text(n, Notification.EXTRA_TEXT));
        CharSequence[] lines = n.extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        assertEquals(2, lines.length);
        assertEquals("Tuesday", lines[0].toString());
        assertEquals("Monday", lines[1].toString());
        // Every arrival is listed, so no "+N more" summary.
        assertNull(text(n, Notification.EXTRA_SUMMARY_TEXT));
    }

    @Test
    public void moreArrivalsThanListedLinesSaysHowManyInTotal() {
        Notification n = build("Feed", 7, "a", "b", "c", "d", "e");
        assertEquals(5, n.extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).length);
        assertEquals("7 new episodes", text(n, Notification.EXTRA_SUMMARY_TEXT));
    }

    @Test
    public void withoutTitlesFallsBackToTheCountWording() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Notification n = NewEpisodesNotification.buildNotification(context, "Feed", 3,
                Collections.emptyList()).build();
        assertEquals("New episodes", text(n, Notification.EXTRA_TITLE));
        assertEquals("Feed has 3 new episodes", text(n, Notification.EXTRA_TEXT));
    }
}
