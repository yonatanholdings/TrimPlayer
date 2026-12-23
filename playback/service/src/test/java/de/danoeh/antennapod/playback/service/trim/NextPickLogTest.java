package de.danoeh.antennapod.playback.service.trim;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class NextPickLogTest {

    @Test
    public void appendKeepsOnlyTheNewestLines() {
        String lines = "";
        for (long id = 1; id <= 5; id++) {
            lines = NextPickLog.append(lines, id, "{\"id\":" + id + "}", 3);
        }
        NextPickLog.Pending pending = NextPickLog.parse(lines);
        assertEquals(3, pending.json.size());
        assertEquals("{\"id\":3}", pending.json.get(0));
        assertEquals(5, pending.maxId);
    }

    @Test
    public void ackDropsOnlyWhatWasSent() {
        String lines = NextPickLog.append("", 1, "{\"id\":1}", 10);
        lines = NextPickLog.append(lines, 2, "{\"id\":2}", 10);
        long sentUpTo = NextPickLog.parse(lines).maxId;
        lines = NextPickLog.append(lines, 3, "{\"id\":3}", 10);   // recorded while uploading

        lines = NextPickLog.dropUpTo(lines, sentUpTo);

        NextPickLog.Pending left = NextPickLog.parse(lines);
        assertEquals(1, left.json.size());
        assertEquals("{\"id\":3}", left.json.get(0));
    }

    @Test
    public void emptyAndDamagedLinesAreIgnored() {
        NextPickLog.Pending pending = NextPickLog.parse("\nnot-a-line\n7\t{\"id\":7}\n");
        assertEquals(1, pending.json.size());
        assertEquals(7, pending.maxId);
        assertTrue(NextPickLog.parse("").json.isEmpty());
    }
}
