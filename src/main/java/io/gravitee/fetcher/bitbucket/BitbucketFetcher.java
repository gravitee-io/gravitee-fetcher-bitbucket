/*
 * Copyright © 2015 The Gravitee team (http://gravitee.io)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.gravitee.fetcher.bitbucket;

import io.gravitee.common.http.HttpStatusCode;
import io.gravitee.common.utils.UUID;
import io.gravitee.fetcher.api.Fetcher;
import io.gravitee.fetcher.api.FetcherConfiguration;
import io.gravitee.fetcher.api.FetcherException;
import io.gravitee.fetcher.api.Resource;
import io.gravitee.fetcher.api.ResourceNotFoundException;
import io.gravitee.node.api.Node;
import io.gravitee.node.api.utils.NodeUtils;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.*;
import io.vertx.core.net.ProxyOptions;
import io.vertx.core.net.ProxyType;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import lombok.CustomLog;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.support.CronExpression;

/**
 * @author Nicolas GERAUD (nicolas.geraud at graviteesource.com)
 * @author GraviteeSource Team
 */
@CustomLog
public class BitbucketFetcher implements Fetcher {

    private static final String HTTPS_SCHEME = "https";

    private static final Set<String> HTTP_SCHEMES = Set.of("http", HTTPS_SCHEME);

    private static final Set<Integer> REDIRECT_STATUSES = Set.of(301, 302, 303, 307, 308);

    private static final int MAX_REDIRECTS = 3;
    private static final String DEFAULT_ALLOWED_URLS = "https://api.bitbucket.org/2.0";

    /**
     * Vert.x holds on to every client it creates until the Vert.x instance itself is closed, so a client per call
     * would accumulate for as long as the node runs. A fetcher is instantiated per fetch, hence a static cache keyed
     * by everything that shapes the client options.
     */
    private static final Map<ClientKey, HttpClient> CLIENTS = new ConcurrentHashMap<>();

    // Shared by every fetch of the node: a single connection would serialise them.
    private static final int MAX_CONNECTIONS = 20;

    private BitbucketFetcherConfiguration bitbucketFetcherConfiguration;

    @Autowired
    private Vertx vertx;

    @Autowired
    private Node node;

    /**
     * The entries parsed per value of the setting, so that an ignored entry is reported once and not on every fetch: a
     * new fetcher is created for each fetch. The setting comes from the node configuration, so this holds a single value.
     */
    private static final Map<String, List<URI>> ALLOWED_ENTRIES = new ConcurrentHashMap<>();

    @Value("${fetchers.bitbucket.allowedUrls:" + DEFAULT_ALLOWED_URLS + "}")
    private String allowedUrls;

    @Value("${httpClient.timeout:10000}")
    private int httpClientTimeout;

    @Value("${httpClient.proxy.type:HTTP}")
    private String httpClientProxyType;

    @Value("${httpClient.proxy.http.host:#{systemProperties['http.proxyHost'] ?: 'localhost'}}")
    private String httpClientProxyHttpHost;

    @Value("${httpClient.proxy.http.port:#{systemProperties['http.proxyPort'] ?: 3128}}")
    private int httpClientProxyHttpPort;

    @Value("${httpClient.proxy.http.username:#{null}}")
    private String httpClientProxyHttpUsername;

    @Value("${httpClient.proxy.http.password:#{null}}")
    private String httpClientProxyHttpPassword;

    @Value("${httpClient.proxy.https.host:#{systemProperties['https.proxyHost'] ?: 'localhost'}}")
    private String httpClientProxyHttpsHost;

    @Value("${httpClient.proxy.https.port:#{systemProperties['https.proxyPort'] ?: 3128}}")
    private int httpClientProxyHttpsPort;

    @Value("${httpClient.proxy.https.username:#{null}}")
    private String httpClientProxyHttpsUsername;

    @Value("${httpClient.proxy.https.password:#{null}}")
    private String httpClientProxyHttpsPassword;

    public BitbucketFetcher(BitbucketFetcherConfiguration bitbucketFetcherConfiguration) {
        this.bitbucketFetcherConfiguration = bitbucketFetcherConfiguration;
    }

    @Override
    public Resource fetch() throws FetcherException {
        checkRequiredFields();
        try {
            Buffer buffer = fetchContent().join();
            final Resource resource = new Resource();
            if (buffer == null || buffer.length() == 0) {
                log.warn("Bitbucket responded with a status 200 but the content is empty.");
            } else {
                resource.setContent(new ByteArrayInputStream(buffer.getBytes()));
                final HashMap<String, Object> metadata = new HashMap<>(1);
                metadata.put(EDIT_URL_PROPERTY_KEY, buildEditUrl());
                metadata.put(PROVIDER_NAME_PROPERTY_KEY, "Bitbucket");
                resource.setMetadata(metadata);
            }
            return resource;
        } catch (Exception ex) {
            Throwable cause = ex instanceof CompletionException && ex.getCause() != null ? ex.getCause() : ex;
            if (cause instanceof ResourceNotFoundException resourceNotFoundException) {
                throw resourceNotFoundException;
            }
            // Only our own messages are passed to the caller; network errors stay in the log.
            final String detail;
            if (cause instanceof FetcherException) {
                log.debug(cause.getMessage(), cause);
                detail = " (" + cause.getMessage() + ")";
            } else {
                log.error(cause.getMessage(), cause);
                detail = "";
            }
            throw new FetcherException("Unable to fetch Bitbucket content" + detail, cause);
        }
    }

    @Override
    public FetcherConfiguration getConfiguration() {
        return bitbucketFetcherConfiguration;
    }

    private void checkRequiredFields() throws FetcherException {
        if (
            bitbucketFetcherConfiguration.getBranchOrTag() == null ||
            bitbucketFetcherConfiguration.getBitbucketUrl() == null ||
            bitbucketFetcherConfiguration.getRepository() == null ||
            bitbucketFetcherConfiguration.getUsername() == null ||
            bitbucketFetcherConfiguration.getFilepath() == null ||
            bitbucketFetcherConfiguration.getFilepath().isBlank() ||
            (bitbucketFetcherConfiguration.isAutoFetch() &&
                (bitbucketFetcherConfiguration.getFetchCron() == null || bitbucketFetcherConfiguration.getFetchCron().isEmpty()))
        ) {
            throw new FetcherException("Some required configuration attributes are missing.", null);
        }

        if (bitbucketFetcherConfiguration.isAutoFetch()) {
            try {
                CronExpression.parse(bitbucketFetcherConfiguration.getFetchCron());
            } catch (IllegalArgumentException e) {
                throw new FetcherException("Cron expression is invalid", e);
            }
        }
    }

    private String buildEditUrl() throws FetcherException {
        checkRequiredFields();
        final String bitbucketUrl = bitbucketFetcherConfiguration.getBitbucketUrl().replace("api.", "");
        return (
            bitbucketUrl.substring(0, bitbucketUrl.lastIndexOf('/')) +
            '/' +
            bitbucketFetcherConfiguration.getUsername() +
            '/' +
            bitbucketFetcherConfiguration.getRepository() +
            "/src/" +
            (bitbucketFetcherConfiguration.getBranchOrTag() == null ? "master" : bitbucketFetcherConfiguration.getBranchOrTag()) +
            '/' +
            bitbucketFetcherConfiguration.getFilepath() +
            "?spa=0&mode=edit"
        );
    }

    private URI buildRequestUri() throws FetcherException {
        URI base = parseBaseUrl(bitbucketFetcherConfiguration.getBitbucketUrl());
        checkAllowed(base);
        String ref = ((bitbucketFetcherConfiguration.getBranchOrTag() == null ||
                    bitbucketFetcherConfiguration.getBranchOrTag().trim().isEmpty())
                ? "master"
                : bitbucketFetcherConfiguration.getBranchOrTag().trim());

        String path =
            withoutTrailingSlashes(base.getRawPath()) +
            "/repositories/" +
            encodeSegment(bitbucketFetcherConfiguration.getUsername()) +
            "/" +
            encodeSegment(bitbucketFetcherConfiguration.getRepository()) +
            "/src/" +
            encodeSegments(ref) +
            "/" +
            encodeSegments(bitbucketFetcherConfiguration.getFilepath());
        return URI.create(base.getScheme().toLowerCase(Locale.ROOT) + "://" + base.getRawAuthority() + path);
    }

    /**
     * The base URL must fall under an entry of the node's allowed URLs: same scheme, host and port, and a path at or
     * below the entry's. Without the setting, only the Bitbucket Cloud API is allowed.
     */
    private void checkAllowed(URI base) throws FetcherException {
        List<URI> entries = ALLOWED_ENTRIES.computeIfAbsent(
            allowedUrls == null ? DEFAULT_ALLOWED_URLS : allowedUrls,
            BitbucketFetcher::parseAllowedEntries
        );
        for (URI allowed : entries) {
            if (isUnder(base, allowed)) {
                return;
            }
        }
        throw new FetcherException("The Bitbucket URL is not allowed by this installation (see fetchers.bitbucket.allowedUrls)", null);
    }

    /** An entry is held to the same rules as the base URL, so that the path comparison below means what it says. */
    private static List<URI> parseAllowedEntries(String allowedUrls) {
        String[] entries = allowedUrls.split(",");
        List<URI> parsed = new ArrayList<>();
        for (int i = 0; i < entries.length; i++) {
            if (entries[i].isBlank()) {
                continue;
            }
            try {
                parsed.add(parseBaseUrl(entries[i]));
            } catch (FetcherException e) {
                // The entry itself is not logged: it may carry user info.
                log.warn("Ignoring entry {} of fetchers.bitbucket.allowedUrls: {}", i + 1, e.getMessage());
            }
        }
        return List.copyOf(parsed);
    }

    private static boolean isUnder(URI base, URI allowed) {
        String allowedPath = withoutTrailingSlashes(allowed.getRawPath());
        String path = withoutTrailingSlashes(base.getRawPath());
        return origin(base).equals(origin(allowed)) && (path.equals(allowedPath) || path.startsWith(allowedPath + "/"));
    }

    private static String withoutTrailingSlashes(String path) {
        return path == null ? "" : path.replaceAll("/+$", "");
    }

    /** The base URL carries the scheme, host, port and base path only: the fetcher appends the rest of the path. */
    private static URI parseBaseUrl(String bitbucketUrl) throws FetcherException {
        final URI base;
        try {
            base = new URI(bitbucketUrl.trim());
        } catch (URISyntaxException e) {
            throw new FetcherException("The Bitbucket URL is invalid", null);
        }
        if (base.getScheme() == null || !HTTP_SCHEMES.contains(base.getScheme().toLowerCase(Locale.ROOT)) || base.getHost() == null) {
            throw new FetcherException("The Bitbucket URL must be an http or https URL with a host", null);
        }
        if (base.getRawQuery() != null || base.getRawFragment() != null || base.getRawUserInfo() != null) {
            throw new FetcherException("The Bitbucket URL must not contain user info, a query or a fragment", null);
        }
        if (hasDotOrSeparatorSegment(base.getRawPath())) {
            throw new FetcherException(
                "The Bitbucket URL path must not contain '.' or '..' segments, a ';', or an encoded '/' or '\\'",
                null
            );
        }
        return base;
    }

    /**
     * Servers resolve dot segments, often after decoding them or dropping ';' path parameters, so a path that passes a
     * prefix check could still land outside the allowed one: such a path is refused rather than normalized.
     */
    private static boolean hasDotOrSeparatorSegment(String rawPath) {
        if (rawPath == null) {
            return false;
        }
        for (String rawSegment : rawPath.split("/")) {
            String segment = percentDecode(rawSegment);
            if (
                segment.equals(".") ||
                segment.equals("..") ||
                segment.indexOf('/') >= 0 ||
                segment.indexOf('\\') >= 0 ||
                segment.indexOf(';') >= 0
            ) {
                return true;
            }
        }
        return false;
    }

    /** A '/' in the value stays a path separator, as in a branch named release/1.0 or a file path. */
    private static String encodeSegments(String value) throws FetcherException {
        StringJoiner path = new StringJoiner("/");
        for (String segment : value.trim().split("/")) {
            if (!segment.isEmpty()) {
                path.add(encodeSegment(segment));
            }
        }
        if (path.length() == 0) {
            throw invalidSegment();
        }
        return path.toString();
    }

    /**
     * A value may be saved already encoded, such as my%20file.md: it is decoded first so that it is not encoded twice,
     * and the checks run on the decoded value. A '/' or '\\' left in a segment, encoded or not, would be a separator
     * that the split on '/' never saw.
     */
    private static String encodeSegment(String rawSegment) throws FetcherException {
        String segment = percentDecode(rawSegment);
        if (segment.isBlank() || segment.equals(".") || segment.equals("..") || segment.indexOf('/') >= 0 || segment.indexOf('\\') >= 0) {
            throw invalidSegment();
        }
        StringBuilder encoded = new StringBuilder();
        for (byte b : segment.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xFF);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || "-._~".indexOf(c) >= 0) {
                encoded.append(c);
            } else {
                encoded.append('%').append(String.format("%02X", b & 0xFF));
            }
        }
        return encoded.toString();
    }

    /** A '%' that starts no escape is kept as a literal character. */
    private static String percentDecode(String segment) {
        ByteArrayOutputStream decoded = new ByteArrayOutputStream();
        byte[] bytes = segment.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] == '%' && i + 2 < bytes.length && isHexDigit(bytes[i + 1]) && isHexDigit(bytes[i + 2])) {
                decoded.write(Character.digit(bytes[i + 1], 16) * 16 + Character.digit(bytes[i + 2], 16));
                i += 2;
            } else {
                decoded.write(bytes[i]);
            }
        }
        return decoded.toString(StandardCharsets.UTF_8);
    }

    private static boolean isHexDigit(byte b) {
        return Character.digit(b, 16) != -1;
    }

    private static FetcherException invalidSegment() {
        return new FetcherException(
            "The workspace, repository, branch and file path must not contain empty, '.' or '..' segments, and only the branch and file path may contain '/'",
            null
        );
    }

    private String buildNotFoundMessage(String url) {
        String ref = bitbucketFetcherConfiguration.getBranchOrTag() == null ||
            bitbucketFetcherConfiguration.getBranchOrTag().trim().isEmpty()
            ? "master"
            : bitbucketFetcherConfiguration.getBranchOrTag().trim();
        return (
            "Unable to fetch file '" +
            bitbucketFetcherConfiguration.getFilepath() +
            "' from Bitbucket repository '" +
            bitbucketFetcherConfiguration.getUsername() +
            "/" +
            bitbucketFetcherConfiguration.getRepository() +
            "' (ref: " +
            ref +
            "): resource not found. Requested URL: " +
            url
        );
    }

    private CompletableFuture<Buffer> fetchContent() throws Exception {
        URI requestUri = buildRequestUri();
        boolean ssl = HTTPS_SCHEME.equals(requestUri.getScheme());

        Proxy proxy = null;
        if (bitbucketFetcherConfiguration.isUseSystemProxy()) {
            proxy = ssl
                ? new Proxy(
                    httpClientProxyType,
                    httpClientProxyHttpsHost,
                    httpClientProxyHttpsPort,
                    httpClientProxyHttpsUsername,
                    httpClientProxyHttpsPassword
                )
                : new Proxy(
                    httpClientProxyType,
                    httpClientProxyHttpHost,
                    httpClientProxyHttpPort,
                    httpClientProxyHttpUsername,
                    httpClientProxyHttpPassword
                );
        }

        final HttpClient httpClient = CLIENTS.computeIfAbsent(
            new ClientKey(vertx, ssl, httpClientTimeout, proxy),
            BitbucketFetcher::buildHttpClient
        );

        return get(httpClient, requestUri, origin(requestUri), 0).toCompletionStage().toCompletableFuture();
    }

    /** Redirects are followed here, within the origin of the configured URL only. */
    private Future<Buffer> get(HttpClient httpClient, URI uri, Origin origin, int redirects) {
        final RequestOptions reqOptions;
        try {
            reqOptions = requestOptions(uri);
        } catch (Exception ex) {
            return Future.failedFuture(ex);
        }
        return httpClient
            .request(reqOptions)
            .compose(HttpClientRequest::send)
            .compose(response -> {
                if (!REDIRECT_STATUSES.contains(response.statusCode())) {
                    return handleResponse(uri, response);
                }
                response.request().reset();
                return redirectTarget(uri, response, origin, redirects).compose(target -> get(httpClient, target, origin, redirects + 1));
            });
    }

    private RequestOptions requestOptions(URI uri) {
        final RequestOptions reqOptions = new RequestOptions()
            .setMethod(HttpMethod.GET)
            .setPort(origin(uri).port())
            .setHost(uri.getHost())
            .setURI(
                (uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath()) +
                    (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery())
            )
            .putHeader(io.gravitee.common.http.HttpHeaders.USER_AGENT, NodeUtils.userAgent(node))
            .putHeader("X-Gravitee-Request-Id", UUID.toString(UUID.random()))
            .setTimeout(httpClientTimeout)
            .setFollowRedirects(false);

        if (bitbucketFetcherConfiguration.getLogin() != null && bitbucketFetcherConfiguration.getPassword() != null) {
            String encoding = Base64.getEncoder().encodeToString(
                (bitbucketFetcherConfiguration.getLogin() + ":" + bitbucketFetcherConfiguration.getPassword()).getBytes(
                    StandardCharsets.UTF_8
                )
            );
            reqOptions.putHeader("Authorization", "Basic " + encoding);
        }
        return reqOptions;
    }

    private static Future<URI> redirectTarget(URI uri, HttpClientResponse response, Origin origin, int redirects) {
        String location = response.getHeader(HttpHeaders.LOCATION);
        if (location == null) {
            log.warn("Bitbucket fetch of {} answered {} without a Location header", uri, response.statusCode());
            return Future.failedFuture(new FetcherException("Bitbucket answered with a redirect that cannot be followed", null));
        }
        if (redirects >= MAX_REDIRECTS) {
            log.warn("Bitbucket fetch of {} stopped after {} redirects", uri, redirects);
            return Future.failedFuture(new FetcherException("Bitbucket answered with too many redirects", null));
        }
        final URI target;
        try {
            target = uri.resolve(new URI(location));
        } catch (URISyntaxException | IllegalArgumentException e) {
            log.warn("Bitbucket fetch of {} answered a redirect to an invalid location", uri);
            return Future.failedFuture(new FetcherException("Bitbucket answered with a redirect that cannot be followed", null));
        }
        if (target.getRawUserInfo() != null || !origin.equals(origin(target))) {
            // Only the origin: a redirect elsewhere usually carries a signed URL.
            log.warn("Bitbucket fetch of {} refused a redirect to another origin: {}", uri, origin(target));
            return Future.failedFuture(
                new FetcherException("Bitbucket answered with a redirect to another origin, which is not followed", null)
            );
        }
        return Future.succeededFuture(target);
    }

    private static Origin origin(URI uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        int port = uri.getPort() != -1 ? uri.getPort() : (HTTPS_SCHEME.equals(scheme) ? 443 : 80);
        return new Origin(scheme, uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT), port);
    }

    private record Origin(String scheme, String host, int port) {
        @Override
        public String toString() {
            return scheme + "://" + host + ":" + port;
        }
    }

    private static HttpClient buildHttpClient(ClientKey key) {
        final HttpClientOptions options = new HttpClientOptions()
            .setSsl(key.ssl())
            .setKeepAlive(false)
            .setTcpKeepAlive(false)
            .setConnectTimeout(key.timeout())
            .setIdleTimeout(key.timeout())
            .setIdleTimeoutUnit(TimeUnit.MILLISECONDS);

        final PoolOptions poolOptions = new PoolOptions().setHttp1MaxSize(MAX_CONNECTIONS);

        if (key.proxy() != null) {
            options.setProxyOptions(
                new ProxyOptions()
                    .setType(ProxyType.valueOf(key.proxy().type()))
                    .setHost(key.proxy().host())
                    .setPort(key.proxy().port())
                    .setUsername(key.proxy().username())
                    .setPassword(key.proxy().password())
            );
        }

        return key.vertx().createHttpClient(options, poolOptions);
    }

    private record Proxy(String type, String host, int port, String username, String password) {
        // Part of the cache key: never print the password.
        @Override
        public String toString() {
            return "Proxy[type=" + type + ", host=" + host + ", port=" + port + ", username=" + username + ", password=***]";
        }
    }

    private record ClientKey(Vertx vertx, boolean ssl, int timeout, Proxy proxy) {}

    private Future<Buffer> handleResponse(URI uri, HttpClientResponse response) {
        if (response.statusCode() == HttpStatusCode.OK_200) {
            return response.body();
        }
        // The body is not read: reset the request so a slowly streamed error page does not keep the connection,
        // which the shared pool needs back.
        response.request().reset();
        if (response.statusCode() == HttpStatusCode.NOT_FOUND_404) {
            return Future.failedFuture(new ResourceNotFoundException(buildNotFoundMessage(uri.toString()), null));
        }
        // The status line stays in the server log; the caller gets a generic message.
        log.warn("Bitbucket fetch of {} failed with status {} {}", uri, response.statusCode(), response.statusMessage());
        return Future.failedFuture(
            new FetcherException("Bitbucket answered with an unexpected status" + statusHint(response.statusCode()), null)
        );
    }

    private static String statusHint(int statusCode) {
        if (statusCode == HttpStatusCode.UNAUTHORIZED_401) {
            return (
                ". Authentication failed: check that the login is your Atlassian account email and the password is a valid" +
                " Atlassian API token (Bitbucket Cloud app passwords are no longer supported)."
            );
        }
        if (statusCode == HttpStatusCode.FORBIDDEN_403) {
            return (
                ". Access denied: the API token may be missing the 'read:repository:bitbucket' scope," +
                " or the account has no access to this repository."
            );
        }
        if (statusCode == HttpStatusCode.TOO_MANY_REQUESTS_429) {
            return ". Bitbucket rate limit reached: retry later, or reduce how often pages are fetched from this account.";
        }
        return "";
    }
}
