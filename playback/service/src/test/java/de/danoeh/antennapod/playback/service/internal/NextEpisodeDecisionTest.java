package de.danoeh.antennapod.playback.service.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;

public class NextEpisodeDecisionTest {

    private static NextEpisodePicker.Pick pickOf(long id) {
        FeedItem item = new FeedItem();
        item.setId(id);
        item.setMedia(new FeedMedia(item, "https://example.com/" + id + ".mp3", 0, "audio/mpeg"));
        return new NextEpisodePicker.Pick(item, NextEpisodePicker.Source.QUEUE, false);
    }

    private static final NextEpisodePicker.Pick NOTHING =
            new NextEpisodePicker.Pick(null, NextEpisodePicker.Source.QUEUE, false);

    @Test
    public void playsOnWhenNothingStopsIt() {
        NextEpisodeDecision d = NextEpisodeDecision.decide(pickOf(2), true, true, false, false);
        assertEquals(NextEpisodeDecision.Stop.NONE, d.stop);
        assertFalse(d.loadsNextPaused());
    }

    @Test
    public void nothingNextWinsOverEveryOtherRule() {
        NextEpisodeDecision d = NextEpisodeDecision.decide(NOTHING, false, false, true, true);
        assertEquals(NextEpisodeDecision.Stop.NOTHING_NEXT, d.stop);
    }

    @Test
    public void stopAfterThisLoadsTheNextEpisodePaused() {
        NextEpisodeDecision d = NextEpisodeDecision.decide(pickOf(2), true, true, true, false);
        assertEquals(NextEpisodeDecision.Stop.STOP_AFTER_THIS, d.stop);
        assertTrue(d.loadsNextPaused());
    }

    @Test
    public void continuousOffComesBeforeStopAfterThis() {
        NextEpisodeDecision d = NextEpisodeDecision.decide(pickOf(2), false, true, true, false);
        assertEquals(NextEpisodeDecision.Stop.CONTINUOUS_OFF, d.stop);
    }

    @Test
    public void sleepTimerStopsPlayback() {
        NextEpisodeDecision d = NextEpisodeDecision.decide(pickOf(2), true, false, false, false);
        assertEquals(NextEpisodeDecision.Stop.SLEEP_TIMER, d.stop);
        assertTrue(d.loadsNextPaused());
    }

    @Test
    public void blockedStreamStopsWithoutLoadingTheNextEpisode() {
        NextEpisodeDecision d = NextEpisodeDecision.decide(pickOf(2), true, true, false, true);
        assertEquals(NextEpisodeDecision.Stop.STREAMING_NOT_ALLOWED, d.stop);
        assertFalse(d.loadsNextPaused());
    }
}
