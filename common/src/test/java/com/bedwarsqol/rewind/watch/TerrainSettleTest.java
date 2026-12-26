package com.bedwarsqol.rewind.watch;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** The renderer's terrain steps of several frames, run in the one frame after a seek. */
public class TerrainSettleTest {

    private static final long MS = 1_000_000L;

    /** Sections that show the next ones only once they are built, as both renderers look for them. */
    private static final class Fake implements TerrainSettle.Renderer {
        int waves;
        long buildNs = 3 * MS;
        boolean says = true;
        boolean never;
        long now;
        int passes;
        int rests;
        private long doneAt = -1;

        @Override
        public void step() {
            passes++;
            now += 20_000L;
            if (waves > 0 && doneAt < 0) {
                doneAt = now + buildNs;
            } else if (doneAt >= 0 && now >= doneAt) {
                waves--;
                doneAt = -1;
            }
        }

        @Override
        public Boolean idle() {
            return !says ? null : !never && doneAt < 0;
        }

        @Override
        public void rest() {
            rests++;
            now += MS / 10;
        }

        @Override
        public long nanoTime() {
            return now;
        }
    }

    @Test
    public void aViewThatIsBuiltTakesAFewStepsAndNoWait() {
        Fake r = new Fake();
        assertEquals(TerrainSettle.IDLE_STEPS, TerrainSettle.run(r, 100 * MS));
        assertEquals(0, r.rests);
    }

    /** Between two waves nothing is built for a step: it must not stop there. */
    @Test
    public void everyWaveOfSectionsIsWaitedFor() {
        Fake r = new Fake();
        r.waves = 5;
        TerrainSettle.run(r, 100 * MS);
        assertEquals(0, r.waves);
        assertEquals("15 ms of building", true, r.now < 20 * MS);
    }

    @Test
    public void itNeverTakesLongerThanItsCap() {
        Fake r = new Fake();
        r.never = true;
        TerrainSettle.run(r, 100 * MS);
        assertEquals("" + r.now, true, r.now >= 100 * MS && r.now < 101 * MS);
    }

    /** A renderer that does not say what it still builds: the steps that make it look again, no waiting. */
    @Test
    public void aRendererThatDoesNotSayTakesTheSameFewSteps() {
        Fake r = new Fake();
        r.says = false;
        r.waves = 5;
        assertEquals(TerrainSettle.IDLE_STEPS, TerrainSettle.run(r, 100 * MS));
        assertEquals(0, r.rests);
    }

    @Test
    public void withNoTimeItLooksAgainOnce() {
        Fake r = new Fake();
        r.never = true;
        assertEquals(1, TerrainSettle.run(r, 0));
    }
}
