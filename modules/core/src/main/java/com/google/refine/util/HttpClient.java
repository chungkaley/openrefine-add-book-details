/*******************************************************************************
 * Copyright (C) 2018, OpenRefine contributors
 * All rights reserved.
 * 
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 * 
 * 1. Redistributions of source code must retain the above copyright notice,
 *    this list of conditions and the following disclaimer.
 * 
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 * 
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 ******************************************************************************/

package com.google.refine.util;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

import org.apache.hc.client5.http.ClientProtocolException;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.entity.UrlEncodedFormEntity;
import org.apache.hc.client5.http.impl.DefaultHttpRequestRetryStrategy;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.routing.DefaultProxyRoutePlanner;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.EntityDetails;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpException;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.HttpRequest;
import org.apache.hc.core5.http.HttpRequestInterceptor;
import org.apache.hc.core5.http.HttpResponse;
import org.apache.hc.core5.http.HttpStatus;
import org.apache.hc.core5.http.NameValuePair;
import org.apache.hc.core5.http.ParseException;
import org.apache.hc.core5.http.io.HttpClientResponseHandler;
import org.apache.hc.core5.http.io.SocketConfig;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.http.message.BasicNameValuePair;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.util.TimeValue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.refine.RefineServlet;

public class HttpClient {

    final static Logger logger = LoggerFactory.getLogger("http-client");

    /**
     * Connect, connection-request and socket timeout used by the constructors that don't take an explicit timeout.
     */
    public static final int DEFAULT_TIMEOUT_SECONDS = 60;

    /**
     * Longest {@code Retry-After} wait (in seconds) that a 429 or 503 response is retried after. When a server asks for
     * a longer wait, the request is not retried and the error response is returned to the caller at once, instead of
     * blocking the calling thread for that long.
     */
    public static final int MAX_RETRY_AFTER_SECONDS = 60;

    final private RequestConfig defaultRequestConfig;
    private HttpClientBuilder httpClientBuilder;
    private CloseableHttpClient httpClient;
    private int _delay;
    private int _retryInterval; // delay between original request and first retry, in ms
    private HttpHost proxy;
    private int proxyPort;
    private String proxyHost;
    private Pattern nonProxyHosts;
    private DefaultProxyRoutePlanner routePlanner;

    public HttpClient() {
        this(0);
    }

    public HttpClient(int delay) {
        this(delay, Math.max(delay, 200));
    }

    public HttpClient(int delay, int retryInterval) {
        this(delay, retryInterval, DEFAULT_TIMEOUT_SECONDS);
    }

    /**
     * @param delay
     *            minimum delay between two requests, in milliseconds, also when several threads share this client
     * @param retryInterval
     *            delay between the original request and the first retry, in milliseconds
     * @param timeoutSeconds
     *            connect, connection-request and socket timeout, in seconds. Must be positive.
     */
    public HttpClient(int delay, int retryInterval, int timeoutSeconds) {
        if (timeoutSeconds <= 0) {
            throw new IllegalArgumentException("timeoutSeconds must be positive, got " + timeoutSeconds);
        }
        _delay = delay;
        _retryInterval = retryInterval;
        // Create a connection manager with a custom socket timeout
        PoolingHttpClientConnectionManager connManager = new PoolingHttpClientConnectionManager();
        final SocketConfig socketConfig = SocketConfig.custom()
                .setSoTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .build();
        connManager.setDefaultSocketConfig(socketConfig);

        defaultRequestConfig = RequestConfig.custom()
                .setConnectTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .setConnectionRequestTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .build();

        httpClientBuilder = HttpClients.custom()
                .setUserAgent(RefineServlet.getUserAgent())
                .setDefaultRequestConfig(defaultRequestConfig)
                .setConnectionManager(connManager)
                // Default Apache HC retry is 1x @1 sec (or the value in Retry-Header)
                .setRetryStrategy(new ExponentialBackoffRetryStrategy(3, TimeValue.ofMilliseconds(_retryInterval)))
//                .setRedirectStrategy(new LaxRedirectStrategy()) // TODO: No longer needed since default doesn't exclude POST?
//               .setConnectionBackoffStrategy(ConnectionBackoffStrategy)
                .addRequestInterceptorFirst(new HttpRequestInterceptor() {

                    /**
                     * Held while a request waits out the delay, so that threads sharing this client take turns and
                     * every request still keeps the delay after the one before it. Fair: waiting threads go in order.
                     */
                    private final ReentrantLock turn = new ReentrantLock(true);
                    /** Guarded by {@link #turn}. */
                    private long nextRequestTime = System.currentTimeMillis();

                    @Override
                    public void process(
                            final HttpRequest request,
                            final EntityDetails entity,
                            final HttpContext context) throws HttpException, IOException {

                        // A thread that finds the lock free takes it at once, as before. Only a thread that has to
                        // wait for another one's turn waits interruptibly, so a cancel still stops it at once.
                        if (!turn.tryLock()) {
                            try {
                                turn.lockInterruptibly();
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                throw new InterruptedIOException("Interrupted while waiting to send the request");
                            }
                        }
                        try {
                            long delay = nextRequestTime - System.currentTimeMillis();
                            if (delay > 0) {
                                try {
                                    Thread.sleep(delay);
                                } catch (InterruptedException e) {
                                    // Don't send a request the caller no longer wants (e.g. a cancelled operation),
                                    // and keep the interrupt visible to the caller.
                                    Thread.currentThread().interrupt();
                                    throw new InterruptedIOException("Interrupted while waiting to send the request");
                                }
                            }
                            nextRequestTime = System.currentTimeMillis() + _delay;
                        } finally {
                            turn.unlock();
                        }
                    }
                });

        // Should we use the system defined proxy
        if ("true".equals(System.getProperty("java.net.useSystemProxies"))) {
            logger.info("Use system defined proxy for http connections");
            httpClient = httpClientBuilder.useSystemProperties().build();
            return;
        }

        // Is a proxy defined
        proxyHost = proxyHostFromProperty(System.getProperty("http.proxyHost"));
        proxyPort = proxyPortFromProperty(System.getProperty("http.proxyPort"));
        if (proxyHost != null && proxyPort != 0) {
            proxy = new HttpHost("http", proxyHost, proxyPort);
            logger.info("Use provided proxy " + proxy.toString() + " for http connections");
            String strNonProxyHosts = System.getProperty("http.nonProxyHosts");
            nonProxyHosts = fromHostsToPattern(strNonProxyHosts);
            if (nonProxyHosts != null) {
                logger.info("except for hosts matching " + strNonProxyHosts);
            }
            if (proxy != null) {
                // Manage nonProxyHosts
                routePlanner = new DefaultProxyRoutePlanner(proxy) {

                    @Override
                    protected HttpHost determineProxy(HttpHost target, HttpContext context) throws HttpException {
                        String host = target.getHostName();
                        if (nonProxyHosts != null && nonProxyHosts.matcher(host).matches()) {
                            return null;
                        }
                        return proxy;
                    }
                };
                httpClientBuilder.setRoutePlanner(routePlanner);
            }
        }

        // TODO: Placeholder for future Basic Auth implementation
//        String userinfo = url.getUserInfo();
//        // HTTPS only - no sending password in the clear over HTTP
//        if ("https".equals(url.getProtocol()) && userinfo != null) {
//            int s = userinfo.indexOf(':');
//            if (s > 0) {
//                String user = userinfo.substring(0, s);
//                String pw = userinfo.substring(s + 1, userinfo.length());
//                CredentialsProvider credsProvider = new BasicCredentialsProvider();
//                credsProvider.setCredentials(new AuthScope(url.getHost(), 443),
//                        new UsernamePasswordCredentials(user, pw.toCharArray()));
//                httpClientBuilder = httpClientBuilder.setDefaultCredentialsProvider(credsProvider);
//            }
//        }

        httpClient = httpClientBuilder.build();
    }

    /** The {@code http.proxyHost} setting, or {@code null} if it is unset or blank (meaning: no proxy). */
    static String proxyHostFromProperty(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    /**
     * The {@code http.proxyPort} setting, or 0 (meaning: no proxy) if it is unset, blank, not a number or out of range.
     * A setting like {@code -Dhttp.proxyPort=} in refine.ini used to make every HTTP feature fail.
     */
    static int proxyPortFromProperty(String value) {
        if (value == null || value.isBlank()) {
            return 0;
        }
        try {
            int port = Integer.parseInt(value.trim());
            if (port >= 1 && port <= 65535) {
                return port;
            }
        } catch (NumberFormatException e) {
            // fall through
        }
        logger.warn("Ignoring invalid http.proxyPort '" + value + "': not using a proxy");
        return 0;
    }

    protected static Pattern fromHostsToPattern(final String hostsList) {
        if (hostsList == null) {
            return null;
        }
        String[] hosts = hostsList.split("\\|");
        String[] rHosts = new String[hosts.length];
        // Transform glob to regex using Pattern.quote() to avoid regex injections
        for (int i = 0; i < hosts.length; i++) {
            String p = hosts[i];
            if (p.startsWith("*") && p.endsWith("*")) {
                // strip only the two stars (this used to drop the character before the last star as well)
                rHosts[i] = ".*" + Pattern.quote(p.substring(1, p.length() - 1)) + ".*";
            } else if (p.startsWith("*")) {
                rHosts[i] = ".*" + Pattern.quote(p.substring(1));
            } else if (p.endsWith("*")) {
                rHosts[i] = Pattern.quote(p.substring(0, p.length() - 1)) + ".*";
            } else {
                rHosts[i] = Pattern.quote(p);
            }
        }
        return Pattern.compile(String.join("|", rHosts));
    }

    public String getAsString(String urlString, Header[] headers) throws IOException {

        final HttpClientResponseHandler<String> responseHandler = new HttpClientResponseHandler<String>() {

            @Override
            public String handleResponse(final ClassicHttpResponse response) throws IOException {
                final int status = response.getCode();
                if (status >= HttpStatus.SC_SUCCESS && status < HttpStatus.SC_REDIRECTION) {
                    final HttpEntity entity = response.getEntity();
                    if (entity == null) {
                        throw new IOException("No content found in " + urlString);
                    }
                    try {
                        return EntityUtils.toString(entity);
                    } catch (final ParseException ex) {
                        throw new ClientProtocolException(ex);
                    }
                } else {
                    // String errorBody = EntityUtils.toString(response.getEntity());
                    throw new ClientProtocolException(String.format("HTTP error %d : %s for URL %s", status,
                            response.getReasonPhrase(), urlString));
                }
            }
        };

        return getResponse(urlString, headers, responseHandler);
    }

    public String getResponse(String urlString, Header[] headers, HttpClientResponseHandler<String> responseHandler) throws IOException {

        HttpGet httpGet = new HttpGet(urlString);

        if (headers != null && headers.length > 0) {
            httpGet.setHeaders(headers);
        }
        httpGet.setConfig(defaultRequestConfig); // FIXME: Redundant? already included in client builder
        try {
            return httpClient.execute(httpGet, responseHandler);
        } catch (CancellationException e) {
            // Leasing a connection from the pool is cancelled, with an unchecked exception, when the calling thread
            // is interrupted. Report it like any other interrupted I/O and keep the interrupt visible to the caller.
            Thread.currentThread().interrupt();
            InterruptedIOException interrupted = new InterruptedIOException("Interrupted while waiting for a connection");
            interrupted.initCause(e);
            throw interrupted;
        }
    }

    public String postNameValue(String serviceUrl, String name, String value) throws IOException {
        HttpPost request = new HttpPost(serviceUrl);
        List<NameValuePair> body = Collections.singletonList(
                new BasicNameValuePair(name, value));
        request.setEntity(new UrlEncodedFormEntity(body, StandardCharsets.UTF_8));

        try (CloseableHttpResponse response = httpClient.execute(request)) {
            String reasonPhrase = response.getReasonPhrase();
            int statusCode = response.getCode();
            if (statusCode >= 400) { // We should never see 3xx since they get handled automatically
                throw new IOException(String.format("HTTP error %d : %s for URL %s", statusCode, reasonPhrase,
                        request.getRequestUri()));
            }

            return ParsingUtilities.inputStreamToString(response.getEntity().getContent());
        }
    }

    /**
     * Use binary exponential backoff strategy, instead of the default fixed retry interval, if the server doesn't
     * provide a Retry-After time.
     */
    class ExponentialBackoffRetryStrategy extends DefaultHttpRequestRetryStrategy {

        private final TimeValue defaultInterval;

        public ExponentialBackoffRetryStrategy(final int maxRetries, final TimeValue defaultRetryInterval) {
            super(maxRetries, defaultRetryInterval);
            this.defaultInterval = defaultRetryInterval;
        }

        @Override
        public TimeValue getRetryInterval(HttpResponse response, int execCount, HttpContext context) {
            // Get the default implementation's interval
            TimeValue interval = super.getRetryInterval(response, execCount, context);
            // If it's the same as the default, there was no Retry-After, so use binary
            // exponential backoff. (A Retry-After exactly equal to the default interval, e.g. "1" with a 1000 ms
            // interval, can't be told apart from none and gets the backoff too; that never waits less than asked.)
            if (interval.compareTo(defaultInterval) == 0) {
                interval = TimeValue.of(((Double) (Math.pow(2, execCount - 1) * defaultInterval.getDuration())).longValue(),
                        defaultInterval.getTimeUnit());
                logger.warn("Retrying HTTP request after " + interval.toString());
                return interval;
            }
            logger.warn("Retrying HTTP request after " + interval.toString());
            return interval;
        }

        /**
         * Even our POST requests should be retried, they are deemed idempotent
         */
        @Override
        public boolean handleAsIdempotent(final HttpRequest request) {
            return true;
        }

        /**
         * Don't retry when the server's {@code Retry-After} asks for a wait longer than
         * {@link HttpClient#MAX_RETRY_AFTER_SECONDS}: the error response goes back to the caller at once.
         */
        @Override
        public boolean retryRequest(HttpResponse response, int execCount, HttpContext context) {
            if (!super.retryRequest(response, execCount, context)) {
                return false;
            }
            // The parent class returns the server's Retry-After, or the default interval if there is none
            TimeValue requested = super.getRetryInterval(response, execCount, context);
            if (requested.compareTo(defaultInterval) != 0 && requested.toSeconds() > MAX_RETRY_AFTER_SECONDS) {
                logger.warn("Not retrying HTTP request: the server asked to wait " + requested + ", more than "
                        + MAX_RETRY_AFTER_SECONDS + " s");
                return false;
            }
            return true;
        }
    }
}
