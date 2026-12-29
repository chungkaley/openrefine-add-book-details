
package com.google.refine.util;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import mockwebserver3.Dispatcher;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.RecordedRequest;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.message.BasicHttpResponse;
import org.apache.hc.core5.http.protocol.BasicHttpContext;
import org.apache.hc.core5.util.TimeValue;
import org.testng.Assert;
import org.testng.SkipException;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

public class HttpClientTests {

    /** Some calls pass an empty header array and others null: both mean "no extra headers". */
    private static final Header[] NO_HEADERS = new Header[0];

    @AfterMethod
    public void clearInterruptFlag() {
        // Never leak an interrupt flag into the next test
        Thread.interrupted();
    }

    private static long millisSince(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    /** Starts a thread that interrupts {@code target} after {@code delayMs}. */
    private static Thread interruptLater(Thread target, long delayMs) {
        Thread interrupter = new Thread(() -> {
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                return;
            }
            target.interrupt();
        }, "test-interrupter");
        interrupter.setDaemon(true);
        interrupter.start();
        return interrupter;
    }

    /**
     * Waits for the interrupter to finish, then clears the current thread's interrupt flag, even if the interrupt
     * arrived late (for example while joining).
     */
    private static void joinAndClearInterrupt(Thread interrupter) {
        boolean joined = false;
        while (!joined) {
            try {
                interrupter.join();
                joined = true;
            } catch (InterruptedException e) {
                // the interrupt landed while joining; the flag is now clear, try again
            }
        }
        Thread.interrupted();
    }

    @Test
    public void fromHostsToPattern() {
        String strPattern1 = "localhost|127.0.0.1";
        Pattern pattern1 = HttpClient.fromHostsToPattern(strPattern1);
        Assert.assertTrue(pattern1.matcher("localhost").matches());
        Assert.assertFalse(pattern1.matcher("host.domain.org").matches());

        String strPattern2 = "*.domain.org";
        Pattern pattern2 = HttpClient.fromHostsToPattern(strPattern2);
        Assert.assertFalse(pattern2.matcher("localhost").matches());
        Assert.assertTrue(pattern2.matcher("host.domain.org").matches());

        String strPattern3 = "*.domain.org|*.any.*|myhosts.*";
        Pattern pattern3 = HttpClient.fromHostsToPattern(strPattern3);
        Assert.assertFalse(pattern3.matcher("localhost").matches());
        Assert.assertTrue(pattern3.matcher("host.domain.org").matches());
        Assert.assertTrue(pattern3.matcher("random.domain.any.com").matches());
        Assert.assertTrue(pattern3.matcher("myhosts.mydomain.mine").matches());
        // a star at both ends keeps all the text between them: "*.any.*" needs ".any.", so ".anyhost." does not match
        Assert.assertFalse(pattern3.matcher("random.domain.anyhost.com").matches());
    }

    @Test
    public void timeoutAndRetryAfterLimitsAreSixtySeconds() {
        Assert.assertEquals(HttpClient.DEFAULT_TIMEOUT_SECONDS, 60, "DEFAULT_TIMEOUT_SECONDS");
        Assert.assertEquals(HttpClient.MAX_RETRY_AFTER_SECONDS, 60, "MAX_RETRY_AFTER_SECONDS");
    }

    // ---------------------------------------------------------------------------------------------
    // The timeout constructor (criterion 1)
    // ---------------------------------------------------------------------------------------------

    @DataProvider(name = "nonPositiveTimeouts")
    public Object[][] nonPositiveTimeouts() {
        // 0 is the edge of the refused range, Integer.MIN_VALUE the far end, -1 one value between
        return new Object[][] { { 0 }, { -1 }, { Integer.MIN_VALUE } };
    }

    @Test(dataProvider = "nonPositiveTimeouts")
    public void nonPositiveTimeoutIsRejected(int timeoutSeconds) {
        Assert.assertThrows(IllegalArgumentException.class, () -> new HttpClient(0, 10, timeoutSeconds));
    }

    @DataProvider(name = "clientsWhoseTimeoutOutlastsTheResponse")
    public Object[][] clientsWhoseTimeoutOutlastsTheResponse() {
        final int max = Integer.MAX_VALUE;
        return new Object[][] {
                // The smallest timeout, 1 s, is accepted, and the client serves a response that is not delayed
                { "HttpClient(0, 10, 1)", (Supplier<HttpClient>) () -> new HttpClient(0, 10, 1), 0 },
                // The largest value of every argument is accepted: the timeout still works, and neither the delay
                // between requests nor the retry interval breaks or holds up the first request
                { "HttpClient(MAX, MAX, MAX)", (Supplier<HttpClient>) () -> new HttpClient(max, max, max), 0 },
                // The existing constructors keep the 60 s default, so a response delayed by 2 s still succeeds
                { "HttpClient(0, 10)", (Supplier<HttpClient>) () -> new HttpClient(0, 10), 2000 },
                { "HttpClient(0)", (Supplier<HttpClient>) () -> new HttpClient(0), 2000 },
                { "HttpClient()", (Supplier<HttpClient>) () -> new HttpClient(), 2000 },
                // The timeout is the one passed in, not a fixed 1 s: a little longer than the delay, and well longer
                // than a 2 s delay
                { "HttpClient(0, 10, 3)", (Supplier<HttpClient>) () -> new HttpClient(0, 10, 3), 1000 },
                { "HttpClient(0, 10, 10)", (Supplier<HttpClient>) () -> new HttpClient(0, 10, 10), 2000 },
        };
    }

    @Test(dataProvider = "clientsWhoseTimeoutOutlastsTheResponse")
    public void responseWithinTheTimeoutIsReturned(String constructor, Supplier<HttpClient> newClient, int delayMs)
            throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse.Builder()
                    .headersDelay(delayMs, TimeUnit.MILLISECONDS)
                    .body("in time")
                    .build());

            HttpClient client = newClient.get();
            Assert.assertEquals(client.getAsString(server.url("/slow").toString(), null), "in time", constructor);
        }
    }

    @Test
    public void timeoutSecondsIsTheReadTimeout() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse.Builder()
                    .headersDelay(3, TimeUnit.SECONDS)
                    .body("too late")
                    .build());

            HttpClient client = new HttpClient(0, 10, 1);
            long start = System.nanoTime();
            // SocketTimeoutException is an InterruptedIOException; timeouts are not retried
            Assert.assertThrows(InterruptedIOException.class,
                    () -> client.getAsString(server.url("/slow").toString(), NO_HEADERS));
            long elapsedMs = millisSince(start);

            // "after about 1 s": not instantly (the timeout is seconds, not milliseconds) ...
            Assert.assertTrue(elapsedMs >= 800, "timed out too early, after " + elapsedMs + " ms");
            // ... and well before the 3 s the server waits
            Assert.assertTrue(elapsedMs < 2500, "timed out too late, after " + elapsedMs + " ms");
            Assert.assertFalse(Thread.currentThread().isInterrupted(),
                    "a plain timeout must not set the interrupt flag");
        }
    }

    // A connection that never completes fails after about timeoutSeconds
    @Test
    public void connectTimeoutFiresWhenConnectionNeverCompletes() throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        List<Socket> fillers = new ArrayList<>();
        try (ServerSocket listener = new ServerSocket(0, 1, loopback)) {
            // never accept(); fill the accept queue until a connect attempt hangs. Only a timeout counts as hanging:
            // some systems (e.g. Windows) refuse the connection at once when the queue is full, and then the test
            // cannot run here.
            boolean hangs = false;
            for (int i = 0; i < 20 && !hangs; i++) {
                Socket filler = new Socket();
                fillers.add(filler);
                try {
                    filler.connect(new InetSocketAddress(loopback, listener.getLocalPort()), 300);
                } catch (SocketTimeoutException e) {
                    hangs = true;
                } catch (IOException e) {
                    break;
                }
            }
            if (!hangs) {
                throw new SkipException("could not make a TCP connect hang on this machine");
            }

            HttpClient client = new HttpClient(0, 10, 1);
            long start = System.nanoTime();
            Assert.assertThrows(InterruptedIOException.class,
                    () -> client.getAsString("http://127.0.0.1:" + listener.getLocalPort() + "/", null));
            long elapsedMs = millisSince(start);

            Assert.assertTrue(elapsedMs >= 800, "connect timed out too early: " + elapsedMs);
            Assert.assertTrue(elapsedMs < 5000, "connect timeout did not fire: " + elapsedMs);
        } finally {
            for (Socket s : fillers) {
                try {
                    s.close();
                } catch (IOException e) {
                    // ignore
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // An interrupt while HttpClient waits out its minimum delay between two requests (criterion 1b)
    // ---------------------------------------------------------------------------------------------

    // The thread is interrupted about 500 ms into the 3 s wait before the second request
    @Test(timeOut = 10_000)
    public void interruptDuringTheWaitBetweenRequestsStopsTheNextRequest() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse.Builder().body("first").build());
            server.enqueue(new MockResponse.Builder().body("second").build());
            HttpClient client = new HttpClient(3000, 10, 30);
            String url = server.url("/throttled").toString();

            Assert.assertEquals(client.getAsString(url, NO_HEADERS), "first");
            Assert.assertEquals(server.getRequestCount(), 1);

            Thread interrupter = interruptLater(Thread.currentThread(), 500);
            try {
                long start = System.nanoTime();
                Assert.assertThrows(InterruptedIOException.class, () -> client.getAsString(url, NO_HEADERS));
                long elapsedMs = millisSince(start);
                // read the flag before anything else can clear it
                Assert.assertTrue(Thread.currentThread().isInterrupted(), "the interrupt flag should still be set");
                Assert.assertTrue(elapsedMs < 2000, "the interrupt was only noticed after " + elapsedMs + " ms");
                Assert.assertEquals(server.getRequestCount(), 1, "the second request should not have been sent");
            } finally {
                joinAndClearInterrupt(interrupter);
            }
        }
    }

    // The thread is already interrupted when the wait before the second request begins
    @Test
    public void interruptBeforeTheWaitBetweenRequestsStopsTheNextRequest() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse.Builder().body("one").build());
            server.enqueue(new MockResponse.Builder().body("two").build());
            HttpClient client = new HttpClient(3000, 10, 30);
            client.getAsString(server.url("/a").toString(), null);

            Thread.currentThread().interrupt();
            try {
                long start = System.nanoTime();
                Assert.assertThrows(InterruptedIOException.class,
                        () -> client.getAsString(server.url("/b").toString(), null));
                long elapsedMs = millisSince(start);
                Assert.assertTrue(Thread.currentThread().isInterrupted(), "the interrupt flag should still be set");
                Assert.assertTrue(elapsedMs < 2500, "took " + elapsedMs + " ms");
            } finally {
                Thread.interrupted();
            }
            Assert.assertEquals(server.getRequestCount(), 1, "the second request should not have been sent");
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Several threads sharing one client
    // ---------------------------------------------------------------------------------------------

    /** What a GET on another thread gave: the body, or the I/O failure with the interrupt flag right after it. */
    private record Outcome(String body, IOException failure, boolean flagAfter, long elapsedMs) {
    }

    /** Starts a thread that GETs the URL with the client and puts what happened in {@code outcome}. */
    private static Thread startGet(HttpClient client, String url, AtomicReference<Outcome> outcome) {
        Thread caller = new Thread(() -> {
            long start = System.nanoTime();
            try {
                String body = client.getAsString(url, NO_HEADERS);
                outcome.set(new Outcome(body, null, Thread.currentThread().isInterrupted(), millisSince(start)));
            } catch (IOException e) {
                outcome.set(new Outcome(null, e, Thread.currentThread().isInterrupted(), millisSince(start)));
            }
        }, "test-caller");
        caller.setDaemon(true);
        caller.start();
        return caller;
    }

    /** A server that answers every request with "ok" and records when each one arrives (System.nanoTime()). */
    private static List<Long> recordArrivals(MockWebServer server) {
        List<Long> arrivals = Collections.synchronizedList(new ArrayList<>());
        server.setDispatcher(new Dispatcher() {

            @Override
            public MockResponse dispatch(RecordedRequest request) {
                arrivals.add(System.nanoTime());
                return new MockResponse.Builder().body("ok").build();
            }
        });
        return arrivals;
    }

    /**
     * Three threads start at the same moment and send two requests each through one client with a 400 ms delay. Every
     * request reaches the server at least about 400 ms after the one before it, whichever thread sent it. (Before the
     * throttle was made thread-safe, threads that started together all sent at once.)
     */
    @Test(timeOut = 20_000)
    public void threadsSharingOneClientKeepTheDelayBetweenAllTheirRequests() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            List<Long> arrivals = recordArrivals(server);
            server.start();
            HttpClient client = new HttpClient(400, 10, 30);
            String url = server.url("/shared").toString();
            // one request first, so that the measured ones don't include loading the HTTP classes
            Assert.assertEquals(client.getAsString(url, NO_HEADERS), "ok");

            int threads = 3;
            int requestsEach = 2;
            CountDownLatch go = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            try {
                List<Future<Object>> done = new ArrayList<>();
                for (int t = 0; t < threads; t++) {
                    done.add(pool.submit(() -> {
                        go.await();
                        for (int i = 0; i < requestsEach; i++) {
                            client.getAsString(url, NO_HEADERS);
                        }
                        return null;
                    }));
                }
                go.countDown();
                for (Future<Object> f : done) {
                    f.get(15, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }

            Assert.assertEquals(arrivals.size(), 1 + threads * requestsEach);
            List<Long> sorted = new ArrayList<>(arrivals);
            Collections.sort(sorted);
            for (int i = 1; i < sorted.size(); i++) {
                long gapMs = TimeUnit.NANOSECONDS.toMillis(sorted.get(i) - sorted.get(i - 1));
                Assert.assertTrue(gapMs >= 360, "request " + (i + 1) + " came " + gapMs + " ms after the one before");
            }
        }
    }

    /**
     * One thread sleeps out a 3 s delay; a second thread waits for that turn to end and is cancelled 500 ms later. It
     * stops at once with the interrupt flag kept and sends nothing; the first thread's request still goes out.
     */
    @Test(timeOut = 20_000)
    public void interruptWhileWaitingForAnotherThreadsTurnIsPromptAndSendsNothing() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            recordArrivals(server);
            server.start();
            HttpClient client = new HttpClient(3000, 10, 30);
            String url = server.url("/turns").toString();
            client.getAsString(url, NO_HEADERS); // the next request may only go 3 s after this one

            AtomicReference<Outcome> first = new AtomicReference<>();
            Thread firstCaller = startGet(client, url, first);
            Thread.sleep(300); // the first thread now has its turn and sleeps
            AtomicReference<Outcome> second = new AtomicReference<>();
            Thread secondCaller = startGet(client, url, second);
            Thread interrupter = interruptLater(secondCaller, 500);

            secondCaller.join(10_000);
            joinAndClearInterrupt(interrupter);
            Outcome cancelled = second.get();
            Assert.assertNotNull(cancelled, "the cancelled thread did not return");
            Assert.assertTrue(cancelled.failure() instanceof InterruptedIOException, String.valueOf(cancelled));
            Assert.assertTrue(cancelled.flagAfter(), "the interrupt flag should still be set");
            // it was cancelled about 500 ms in; the first thread's turn lasts until about 2.7 s in
            Assert.assertTrue(cancelled.elapsedMs() < 2000, "stopped only after " + cancelled.elapsedMs() + " ms");

            firstCaller.join(10_000);
            Assert.assertNotNull(first.get(), "the first thread did not return");
            Assert.assertEquals(first.get().body(), "ok");
            Assert.assertEquals(server.getRequestCount(), 2, "the cancelled thread's request should not be sent");
        }
    }

    /**
     * A thread is cancelled while it sleeps out its turn, with a second thread waiting behind it. The turn is freed, so
     * the second thread is not stuck, and it still keeps the 1.5 s delay after the last request that was sent.
     */
    @Test(timeOut = 20_000)
    public void aCancelledTurnLetsTheNextThreadGoWhichStillKeepsTheDelay() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            List<Long> arrivals = recordArrivals(server);
            server.start();
            HttpClient client = new HttpClient(1500, 10, 30);
            String url = server.url("/turns").toString();
            client.getAsString(url, NO_HEADERS);

            AtomicReference<Outcome> first = new AtomicReference<>();
            Thread firstCaller = startGet(client, url, first);
            Thread.sleep(200);
            AtomicReference<Outcome> second = new AtomicReference<>();
            Thread secondCaller = startGet(client, url, second);
            Thread interrupter = interruptLater(firstCaller, 200);

            firstCaller.join(10_000);
            secondCaller.join(10_000);
            joinAndClearInterrupt(interrupter);

            Assert.assertNotNull(first.get(), "the cancelled thread did not return");
            Assert.assertTrue(first.get().failure() instanceof InterruptedIOException, String.valueOf(first.get()));
            Assert.assertNotNull(second.get(), "the waiting thread is stuck");
            Assert.assertEquals(second.get().body(), "ok");
            Assert.assertEquals(arrivals.size(), 2, "the first request and the second thread's");
            long gapMs = TimeUnit.NANOSECONDS.toMillis(arrivals.get(1) - arrivals.get(0));
            Assert.assertTrue(gapMs >= 1400, "the second thread sent only " + gapMs + " ms after the last request");
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Retry-After
    // ---------------------------------------------------------------------------------------------

    @Test(timeOut = 20000)
    public void interruptDuringALongRetryAfterThrowsInterruptedIOExceptionAndKeepsFlag() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse.Builder().code(503).setHeader("Retry-After", "30").build());
            server.enqueue(new MockResponse.Builder().body("ok").build());
            HttpClient client = new HttpClient(0, 1, 30);

            Thread interrupter = interruptLater(Thread.currentThread(), 700);
            try {
                long start = System.nanoTime();
                Assert.assertThrows(InterruptedIOException.class,
                        () -> client.getAsString(server.url("/").toString(), null));
                Assert.assertTrue(Thread.currentThread().isInterrupted());
                Assert.assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5));
                Assert.assertEquals(server.getRequestCount(), 1);
            } finally {
                joinAndClearInterrupt(interrupter);
            }
        }
    }

    @Test
    public void retryAfterLongerThanTheLimitIsNotWaitedFor() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse.Builder().code(429)
                    .setHeader("Retry-After", HttpClient.MAX_RETRY_AFTER_SECONDS + 1).body("later").build());
            server.enqueue(new MockResponse.Builder().body("should not be fetched").build());

            long start = System.nanoTime();
            Assert.assertThrows(IOException.class,
                    () -> new HttpClient(0, 10, 30).getAsString(server.url("/").toString(), null));

            Assert.assertEquals(server.getRequestCount(), 1, "a Retry-After over the limit must not be retried");
            Assert.assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) < 5);
        }
    }

    @Test
    public void shortRetryAfterIsStillHonoured() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse.Builder().code(503).setHeader("Retry-After", 1).body("busy").build());
            server.enqueue(new MockResponse.Builder().body("ok").build());

            long start = System.nanoTime();
            Assert.assertEquals(new HttpClient(0, 10, 30).getAsString(server.url("/").toString(), null), "ok");

            Assert.assertEquals(server.getRequestCount(), 2);
            Assert.assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) >= 900,
                    "the 1 s Retry-After should have been waited for");
        }
    }

    @DataProvider(name = "retryAfterAroundTheLimit")
    public Object[][] retryAfterAroundTheLimit() {
        int limit = HttpClient.MAX_RETRY_AFTER_SECONDS;
        return new Object[][] {
                // status, Retry-After in seconds, whether the request is retried
                // a wait of exactly the limit is still honoured, for both statuses that are retried
                { 429, limit, true },
                { 503, limit, true },
                // one second more is not
                { 429, limit + 1, false },
                { 503, limit + 1, false },
        };
    }

    // Asks the retry strategy directly, so that no test has to wait a minute
    @Test(dataProvider = "retryAfterAroundTheLimit")
    public void retryAfterUpToTheLimitIsRetriedAndLongerIsNot(int status, int retryAfterSeconds, boolean retried) {
        HttpClient client = new HttpClient(0, 10, 30);
        HttpClient.ExponentialBackoffRetryStrategy strategy = client.new ExponentialBackoffRetryStrategy(3,
                TimeValue.ofMilliseconds(10));
        BasicHttpResponse response = new BasicHttpResponse(status);
        response.setHeader(HttpHeaders.RETRY_AFTER, Integer.toString(retryAfterSeconds));

        Assert.assertEquals(strategy.retryRequest(response, 1, new BasicHttpContext()), retried,
                "HTTP " + status + " with Retry-After: " + retryAfterSeconds);
    }

    // ---------------------------------------------------------------------------------------------
    // Response size
    // ---------------------------------------------------------------------------------------------

    @Test
    public void twentyMegabyteBodyIsReturnedWhole() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            String body = "z".repeat(20_000_000);
            server.enqueue(new MockResponse.Builder().body(body).build());
            // compared by length, so that a failure does not print 20 MB
            Assert.assertEquals(new HttpClient(0, 1, 30).getAsString(server.url("/").toString(), null).length(),
                    body.length());
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Blank or invalid proxy settings mean "no proxy"
    // ---------------------------------------------------------------------------------------------

    @Test
    public void blankOrInvalidProxySettingsMeanNoProxy() {
        Assert.assertNull(HttpClient.proxyHostFromProperty(null));
        Assert.assertNull(HttpClient.proxyHostFromProperty(""));
        Assert.assertNull(HttpClient.proxyHostFromProperty("  "));
        Assert.assertEquals(HttpClient.proxyHostFromProperty(" proxy.example.test "), "proxy.example.test");

        for (String bad : new String[] { null, "", " ", "abc", "0", "-1", "65536", "8080x" }) {
            Assert.assertEquals(HttpClient.proxyPortFromProperty(bad), 0, "port setting '" + bad + "'");
        }
        // the lowest and highest ports are kept
        Assert.assertEquals(HttpClient.proxyPortFromProperty("1"), 1);
        Assert.assertEquals(HttpClient.proxyPortFromProperty("8080"), 8080);
        Assert.assertEquals(HttpClient.proxyPortFromProperty(" 3128 "), 3128);
        Assert.assertEquals(HttpClient.proxyPortFromProperty("65535"), 65535);
    }

    @DataProvider(name = "blankProxySettings")
    public Object[][] blankProxySettings() {
        // One blank setting per row: a blank port would stop a blank host from mattering, and the other way round.
        // A null host is left unset.
        return new Object[][] {
                // blank port, no host
                { null, "" },
                // a host, but a port of only spaces
                { "proxy.example.test", " " },
                // blank host with a valid port
                { "", "8080" },
        };
    }

    // As they come from a -D option left empty in refine.ini
    @Test(dataProvider = "blankProxySettings")
    public void blankProxySettingsStillGiveAClient(String proxyHost, String proxyPort) {
        String hostBefore = System.getProperty("http.proxyHost");
        String portBefore = System.getProperty("http.proxyPort");
        try {
            if (proxyHost != null) {
                System.setProperty("http.proxyHost", proxyHost);
            } else {
                System.clearProperty("http.proxyHost");
            }
            System.setProperty("http.proxyPort", proxyPort);
            Assert.assertNotNull(new HttpClient(0, 1, 30));
        } finally {
            restoreProperty("http.proxyHost", hostBefore);
            restoreProperty("http.proxyPort", portBefore);
        }
    }

    /** Sets a system property back to the value it had, or clears it if it had none. */
    private static void restoreProperty(String name, String value) {
        if (value == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, value);
        }
    }
}
