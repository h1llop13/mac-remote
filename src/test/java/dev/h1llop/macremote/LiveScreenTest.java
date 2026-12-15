package dev.h1llop.macremote;

import java.io.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class LiveScreenTest {
    static class Feed implements LiveScreen.Source {
        final PipedInputStream pipe = new PipedInputStream();
        final DataOutputStream out;
        final CountDownLatch closed = new CountDownLatch(1);
        Feed() throws IOException { out = new DataOutputStream(new PipedOutputStream(pipe)); }
        void frame(int id) throws IOException {
            out.writeInt(5);
            out.write(new byte[]{-1,(byte)0xd8,(byte)id,-1,(byte)0xd9});
            out.flush();
        }
        public InputStream input() { return pipe; }
        public String ended() { return "end"; }
        public void close() {
            try { out.close(); } catch (IOException ignored) { }
            closed.countDown();
        }
    }

    Feed feed;
    LiveScreen live;
    @BeforeEach void setup() throws IOException {
        feed = new Feed();
        live = new LiveScreen((fast,guest) -> feed);
    }
    @AfterEach void close() { live.close(); }

    @Test void dropsOldFramesAndWaitsForChanges() throws Exception {
        String id = live.start("owner",true,()->true);
        feed.frame(1);
        feed.frame(2);
        feed.frame(3);
        assertEquals(3,live.next("owner",id,2).number());
        assertEquals(3,live.next("owner",id,0).jpeg()[2]);
        assertNull(live.next("owner",id,3));
    }

    @Test void onlyCurrentViewerCanReadOrStop() throws Exception {
        String id = live.start("owner",true,()->true);
        assertEquals(409,assertThrows(LiveScreen.Failure.class,()->live.start("owner",false,()->true)).status);
        assertThrows(LiveScreen.Failure.class,()->live.stop("other",id));
        assertThrows(LiveScreen.Failure.class,()->live.next("other",id,0));
        assertThrows(LiveScreen.Failure.class,()->live.stop("owner","wrong"));
        feed.frame(1);
        assertNotNull(live.next("owner",id,0));
        live.stop("owner",id);
        assertEquals(0,feed.closed.getCount());
        assertThrows(LiveScreen.Failure.class,()->live.next("owner",id,0));
    }

    @Test void revocationStopsCaptureWithoutAnotherRequest() throws Exception {
        var valid = new AtomicBoolean(true);
        var id = live.start("tg.test",false,valid::get);
        valid.set(false);
        assertTrue(feed.closed.await(2,TimeUnit.SECONDS));
        assertThrows(LiveScreen.Failure.class,()->live.next("tg.test",id,0));
    }

    @Test void oversizedFrameFailsClosed() throws Exception {
        String id = live.start("owner",true,()->true);
        feed.out.writeInt(Integer.MAX_VALUE);
        feed.out.flush();
        assertTrue(feed.closed.await(2,TimeUnit.SECONDS));
        assertEquals(410,assertThrows(LiveScreen.Failure.class,()->live.next("owner",id,0)).status);
    }

    @Test void lostConnectionStopsHelper() throws Exception {
        live.start("owner",true,()->true);
        assertTrue(feed.closed.await(7,TimeUnit.SECONDS));
    }
}
